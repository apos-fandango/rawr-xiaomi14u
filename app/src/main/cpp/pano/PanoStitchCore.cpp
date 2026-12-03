// X14U Pano (Dec 3): see PanoStitchCore.h.
//
// Steps:
//  1. Match SIFT features (about 1 MP per frame) and solve the cameras. With the phone's orientation for every frame
//     the cameras start from the gyro (real focal length from the lens's field of view), the bundle adjustment refines
//     them and the result is turned back onto the gyro's level (gravity: verticals stand straight, the horizon is
//     level); frames that matched nothing keep their gyro place. Without orientation: OpenCV's homography estimate,
//     bundle adjustment and wave correction, as before.
//  2. Exposure and vignetting from the overlaps: one gain per frame and a shared radial fall-off
//     (log L = log L_true + g_i + a r^2 + b r^4), fitted in linear light and applied to the frames when it clearly
//     helps.
//  3. Seams (graph cut, colour + gradient) on small copies, with each frame's outer 10% given to a neighbour where one
//     covers it: lens edges are softer than the centre.
//  4. Full-size warp with Lanczos, then a two-band blend: the fine detail (image minus a ~6 px blur) is taken whole
//     from the frame that owns the pixel (the seam), the rest is blended across a wide band (~3% of the frame), which
//     hides exposure and tone differences without softening detail.

#include "pano/PanoStitchCore.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <functional>
#include <numeric>

#include <opencv2/features2d.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/stitching/detail/autocalib.hpp>
#include <opencv2/stitching/detail/camera.hpp>
#include <opencv2/stitching/detail/matchers.hpp>
#include <opencv2/stitching/detail/motion_estimators.hpp>
#include <opencv2/stitching/detail/seam_finders.hpp>
#include <opencv2/stitching/detail/util.hpp>
#include <opencv2/stitching/warpers.hpp>

#ifdef __ANDROID__
#include <android/log.h>
#define PANO_LOG(...) __android_log_print(ANDROID_LOG_INFO, "RawrPano", __VA_ARGS__)
#else
#define PANO_LOG(...)                 \
    do {                              \
        std::fprintf(stderr, __VA_ARGS__); \
        std::fprintf(stderr, "\n");   \
    } while (0)
#endif

namespace rawrpano {
namespace {

using cv::detail::CameraParams;

constexpr double kPi = 3.14159265358979323846;
// Composing: low band 3 floats + weight 1 float + fine detail 3 int16 + output 3 bytes per canvas pixel.
constexpr double kBytesPerCanvasPixel = 25.0;
// Per frame being composed: warped 8-bit + mask + full-size weight + a strip of floats.
constexpr double kBytesPerWarpedPixel = 12.0;
constexpr double kMaxCanvasPixels = 150e6;
// Seams and the photometric fit run on copies of about this many pixels per frame.
constexpr double kSeamMegapixels = 0.25;
constexpr double kWorkMegapixels = 1.0;

cv::Matx33d toMatx(const cv::Mat& m) {
    cv::Mat d;
    m.convertTo(d, CV_64F);
    return cv::Matx33d(d.ptr<double>());
}

cv::Mat toMat32(const cv::Matx33d& m) {
    cv::Mat out;
    cv::Mat(m).convertTo(out, CV_32F);
    return out;
}

double angleBetween(const cv::Matx33d& a, const cv::Matx33d& b) {
    const cv::Matx33d d = a.t() * b;
    const double c = std::clamp((cv::trace(d) - 1.0) * 0.5, -1.0, 1.0);
    return std::acos(c) * 180.0 / kPi;
}

cv::Matx33d rotY(double rad) {
    const double c = std::cos(rad), s = std::sin(rad);
    return {c, 0, s, 0, 1, 0, -s, 0, c};
}

cv::Matx33d rotX(double rad) {
    const double c = std::cos(rad), s = std::sin(rad);
    return {1, 0, 0, 0, c, -s, 0, s, c};
}

// The rotation closest to sum(target_i * source_i^T) (orthogonal Procrustes): turns the solved cameras onto the
// gyro's level and heading.
cv::Matx33d procrustes(const std::vector<cv::Matx33d>& target, const std::vector<cv::Matx33d>& source) {
    cv::Matx33d s = cv::Matx33d::zeros();
    for (size_t i = 0; i < target.size(); ++i) s += target[i] * source[i].t();
    cv::Mat w, u, vt;
    cv::SVD::compute(cv::Mat(s), w, u, vt);
    cv::Mat r = u * vt;
    if (cv::determinant(r) < 0) {
        cv::Mat d = cv::Mat::eye(3, 3, CV_64F);
        d.at<double>(2, 2) = -1.0;
        r = u * d * vt;
    }
    return toMatx(r);
}

// The camera (OpenCV axes: x right, y down, z forward, as the upright frame is seen) to the panorama's world (x east-ish,
// y down = -gravity, z north-ish), from Android's device-to-world matrix and the frame's turn on the phone.
cv::Matx33d gyroCamera(const std::vector<float>& m, int quarter) {
    const cv::Matx33d dev(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8]);
    // World (Android: x east, y north, z up) to the panorama's axes.
    const cv::Matx33d world(1, 0, 0, 0, 0, -1, 0, 1, 0);
    const double t = quarter * kPi / 2.0;
    const double c = std::cos(t), s = std::sin(t);
    // Columns: the frame's x, y and z axes in device coordinates (z = x × y = -device Z, the lens looks along -Z).
    const cv::Matx33d axes(c, s, 0, s, -c, 0, 0, 0, -1);
    return world * dev * axes;
}

// How the frame is turned on the phone (0..3 quarter turns): its "up" is gravity's up on the screen, and a portrait
// frame (taller than wide) goes with an upright or upside-down phone.
int frameQuarter(const std::vector<float>& m, const cv::Size& size) {
    // World up (Android z) in device coordinates: the third row of the device-to-world matrix.
    const double ux = m[6], uy = m[7];
    const bool tall = size.height > size.width;
    int best = 0;
    double bestScore = -1e9;
    for (int q = 0; q < 4; ++q) {
        const bool portraitTurn = q % 2 == 0;
        if (portraitTurn != tall) continue;
        const double t = q * kPi / 2.0;
        // The frame's up (-y) in device coordinates.
        const double score = -std::sin(t) * ux + std::cos(t) * uy;
        if (score > bestScore) {
            bestScore = score;
            best = q;
        }
    }
    return best;
}

std::vector<float> srgbToLinearLut() {
    std::vector<float> lut(256);
    for (int i = 0; i < 256; ++i) {
        const double v = i / 255.0;
        lut[i] = float(v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4));
    }
    return lut;
}

uchar linearToSrgb(float v) {
    v = std::clamp(v, 0.0f, 1.0f);
    const double s = v <= 0.0031308 ? v * 12.92 : 1.055 * std::pow(double(v), 1.0 / 2.4) - 0.055;
    return cv::saturate_cast<uchar>(s * 255.0 + 0.5);
}

// Radius from the frame centre (0 centre .. 1 corner) for every pixel of a frame of [size].
cv::Mat radiusMap(const cv::Size& size) {
    cv::Mat r(size, CV_32F);
    const double cx = size.width * 0.5, cy = size.height * 0.5, half = std::hypot(cx, cy);
    for (int y = 0; y < size.height; ++y) {
        float* row = r.ptr<float>(y);
        for (int x = 0; x < size.width; ++x) row[x] = float(std::hypot(x + 0.5 - cx, y + 0.5 - cy) / half);
    }
    return r;
}

struct Photometric {
    std::vector<double> gain;  // log gain per frame
    double a = 0.0, b = 0.0;   // log fall-off a r^2 + b r^4
    bool vignette = false;
    double cornerStops = 0.0;
    int samples = 0;
};

// One gain per frame and a shared radial fall-off from the overlaps of the warped small copies.
Photometric fitPhotometric(const std::vector<cv::Mat>& images, const std::vector<cv::Mat>& masks,
                           const std::vector<cv::Mat>& radii, const std::vector<cv::Point>& corners) {
    const int n = int(images.size());
    Photometric out;
    out.gain.assign(size_t(n), 0.0);
    if (n < 2) return out;
    const auto lut = srgbToLinearLut();
    struct Sample {
        int i, j;
        float y, ri, rj;
    };
    std::vector<Sample> samples;
    for (int i = 0; i < n; ++i) {
        for (int j = i + 1; j < n; ++j) {
            const cv::Rect ri(corners[size_t(i)], images[size_t(i)].size());
            const cv::Rect rj(corners[size_t(j)], images[size_t(j)].size());
            const cv::Rect both = ri & rj;
            if (both.area() <= 0) continue;
            const int step = std::max(1, int(std::sqrt(double(both.area()) / 20000.0)));
            for (int y = both.y; y < both.y + both.height; y += step) {
                for (int x = both.x; x < both.x + both.width; x += step) {
                    const cv::Point pi(x - ri.x, y - ri.y), pj(x - rj.x, y - rj.y);
                    if (!masks[size_t(i)].at<uchar>(pi) || !masks[size_t(j)].at<uchar>(pj)) continue;
                    const cv::Vec3b a = images[size_t(i)].at<cv::Vec3b>(pi), b = images[size_t(j)].at<cv::Vec3b>(pj);
                    const double la = 0.0722 * lut[a[0]] + 0.7152 * lut[a[1]] + 0.2126 * lut[a[2]];
                    const double lb = 0.0722 * lut[b[0]] + 0.7152 * lut[b[1]] + 0.2126 * lut[b[2]];
                    if (la < 0.004 || lb < 0.004 || la > 0.85 || lb > 0.85) continue;
                    samples.push_back({i, j, float(std::log(la / lb)), radii[size_t(i)].at<float>(pi),
                                       radii[size_t(j)].at<float>(pj)});
                }
            }
        }
    }
    out.samples = int(samples.size());
    if (samples.size() < 2000) return out;
    // Unknowns: gains 1..n-1 (frame 0 is the reference), a, b. A little ridge keeps an ill-posed set near zero.
    auto solve = [&](bool radial, std::vector<double>& x, double& residual) {
        const int k = (n - 1) + (radial ? 2 : 0);
        cv::Mat ata = cv::Mat::zeros(k, k, CV_64F), atb = cv::Mat::zeros(k, 1, CV_64F);
        std::vector<double> row(static_cast<size_t>(k));
        for (const auto& s : samples) {
            std::fill(row.begin(), row.end(), 0.0);
            if (s.i > 0) row[size_t(s.i - 1)] += 1.0;
            if (s.j > 0) row[size_t(s.j - 1)] -= 1.0;
            if (radial) {
                row[size_t(n - 1)] = double(s.ri) * s.ri - double(s.rj) * s.rj;
                row[size_t(n)] = std::pow(double(s.ri), 4) - std::pow(double(s.rj), 4);
            }
            for (int p = 0; p < k; ++p) {
                if (row[size_t(p)] == 0.0) continue;
                atb.at<double>(p) += row[size_t(p)] * s.y;
                for (int q = 0; q < k; ++q) ata.at<double>(p, q) += row[size_t(p)] * row[size_t(q)];
            }
        }
        for (int p = 0; p < k; ++p) ata.at<double>(p, p) += 1e-3 * double(samples.size()) * 1e-3;
        cv::Mat sol;
        cv::solve(ata, atb, sol, cv::DECOMP_SVD);
        x.assign(sol.begin<double>(), sol.end<double>());
        residual = 0.0;
        for (const auto& s : samples) {
            double pred = 0.0;
            if (s.i > 0) pred += x[size_t(s.i - 1)];
            if (s.j > 0) pred -= x[size_t(s.j - 1)];
            if (radial)
                pred += x[size_t(n - 1)] * (double(s.ri) * s.ri - double(s.rj) * s.rj) +
                        x[size_t(n)] * (std::pow(double(s.ri), 4) - std::pow(double(s.rj), 4));
            residual += (s.y - pred) * (s.y - pred);
        }
    };
    double total = 0.0, mean = 0.0;
    for (const auto& s : samples) mean += s.y;
    mean /= double(samples.size());
    for (const auto& s : samples) total += (s.y - mean) * (s.y - mean);
    std::vector<double> xg, xr;
    double resG = 0.0, resR = 0.0;
    solve(false, xg, resG);
    solve(true, xr, resR);
    const double gainR2 = total > 0.0 ? 1.0 - resG / total : 0.0;
    const double radialR2 = total > 0.0 ? 1.0 - resR / total : 0.0;
    const double a = xr[size_t(n - 1)], b = xr[size_t(n)];
    const double corner = (a + b) / std::log(2.0);
    // A believable fall-off: darker toward the corners all the way out, between 0.1 and 1.5 stops at the corner, and a
    // clear gain in fit over gains alone.
    bool monotone = true;
    for (double r = 0.1; r <= 1.0; r += 0.05)
        if (2.0 * a * r + 4.0 * b * r * r * r > 0.05) monotone = false;
    out.vignette = monotone && corner <= -0.1 && corner >= -1.5 && radialR2 - gainR2 >= 0.05;
    const auto& x = out.vignette ? xr : xg;
    out.gain[0] = 0.0;
    for (int i = 1; i < n; ++i) out.gain[size_t(i)] = x[size_t(i - 1)];
    if (out.vignette) {
        out.a = a;
        out.b = b;
        out.cornerStops = corner;
    }
    // Centre the gains (the panorama keeps the set's average brightness) and keep them sane (±1 stop).
    const double avg = std::accumulate(out.gain.begin(), out.gain.end(), 0.0) / n;
    for (auto& g : out.gain) g = std::clamp(g - avg, -std::log(2.0), std::log(2.0));
    PANO_LOG("PANO_PHOTOMETRIC samples=%d r2gain=%.3f r2radial=%.3f a=%.3f b=%.3f corner=%.2fEV vignette=%d",
             out.samples, gainR2, radialR2, a, b, corner, int(out.vignette));
    return out;
}

// Divides a frame by its gain and fall-off (in linear light): its pixels as frame 0 would have seen them at the centre.
void applyPhotometric(cv::Mat& frame, double logGain, double a, double b) {
    if (std::abs(logGain) < 1e-3 && a == 0.0 && b == 0.0) return;
    const auto lut = srgbToLinearLut();
    std::vector<uchar> inverse(4096);
    for (int i = 0; i < 4096; ++i) inverse[size_t(i)] = linearToSrgb(float(i) / 4095.0f);
    const double cx = frame.cols * 0.5, cy = frame.rows * 0.5, half = std::hypot(cx, cy);
    cv::parallel_for_(cv::Range(0, frame.rows), [&](const cv::Range& range) {
        for (int y = range.start; y < range.end; ++y) {
            auto* row = frame.ptr<cv::Vec3b>(y);
            const double dy = (y + 0.5 - cy) / half;
            for (int x = 0; x < frame.cols; ++x) {
                const double dx = (x + 0.5 - cx) / half;
                const double r2 = dx * dx + dy * dy;
                const float f = float(std::min(2.0, std::exp(-logGain - a * r2 - b * r2 * r2)));
                for (int c = 0; c < 3; ++c) {
                    const float v = lut[row[x][c]] * f;
                    row[x][c] = inverse[size_t(std::clamp(int(v * 4095.0f + 0.5f), 0, 4095))];
                }
            }
        }
    });
}

cv::Ptr<cv::detail::RotationWarper> makeWarper(int projection, float scale) {
    switch (projection) {
        case 1: return cv::makePtr<cv::PlaneWarper>()->create(scale);
        case 2: return cv::makePtr<cv::CylindricalWarper>()->create(scale);
        case 3: return cv::makePtr<cv::PaniniWarper>(1.5f, 1.0f)->create(scale);
        default: return cv::makePtr<cv::SphericalWarper>()->create(scale);
    }
}

// Groups of frames joined by good matches (confidence above [conf]), each as frame indices.
std::vector<std::vector<int>> matchGroups(const std::vector<cv::detail::MatchesInfo>& pairwise, int n, float conf) {
    std::vector<int> parent(static_cast<size_t>(n));
    std::iota(parent.begin(), parent.end(), 0);
    std::function<int(int)> root = [&](int i) { return parent[size_t(i)] == i ? i : parent[size_t(i)] = root(parent[size_t(i)]); };
    for (int i = 0; i < n; ++i)
        for (int j = i + 1; j < n; ++j)
            if (pairwise[size_t(i * n + j)].confidence > conf) parent[size_t(root(i))] = root(j);
    std::vector<std::vector<int>> groups;
    std::vector<int> slot(static_cast<size_t>(n), -1);
    for (int i = 0; i < n; ++i) {
        const int r = root(i);
        if (slot[size_t(r)] < 0) {
            slot[size_t(r)] = int(groups.size());
            groups.emplace_back();
        }
        groups[size_t(slot[size_t(r)])].push_back(i);
    }
    return groups;
}

// The features and matches of [group] alone, renumbered 0..k-1 (as cv::detail::leaveBiggestComponent does).
void subsetOf(const std::vector<int>& group, const std::vector<cv::detail::ImageFeatures>& features,
              const std::vector<cv::detail::MatchesInfo>& pairwise, int n,
              std::vector<cv::detail::ImageFeatures>& outFeatures, std::vector<cv::detail::MatchesInfo>& outPairwise) {
    outFeatures.clear();
    outPairwise.clear();
    const int k = int(group.size());
    for (int a = 0; a < k; ++a) {
        outFeatures.push_back(features[size_t(group[size_t(a)])]);
        outFeatures.back().img_idx = a;
    }
    for (int a = 0; a < k; ++a)
        for (int b = 0; b < k; ++b) {
            outPairwise.push_back(pairwise[size_t(group[size_t(a)] * n + group[size_t(b)])]);
            outPairwise.back().src_img_idx = a;
            outPairwise.back().dst_img_idx = b;
        }
}

}  // namespace

int resolveProjection(int asked, double span, bool vertical) {
    int p = asked;
    // Dec 3: Rectilinear (every straight line straight) up to 120° across (was 100°).
    if (p == 0) p = (span > 0.0 && span <= 120.0) ? 1 : (vertical ? 4 : 2);
    else if (vertical && (p == 2 || p == 3)) p = (span > 0.0 && span <= 120.0) ? 1 : 4;
    return p;
}

StitchResult stitchDetailed(StitchInput& in) {
    StitchResult result;
    const int n = int(in.frames.size());
    if (n < 2) {
        result.error = "fewer than two frames";
        return result;
    }
    const cv::Size full = in.frames[0].size();
    for (const auto& f : in.frames)
        if (f.size() != full) {
            result.error = "frames differ in size";
            return result;
        }
    const double area = double(full.area());
    int projection = resolveProjection(in.projection, in.spanDegrees, in.vertical);
    result.projection = projection;

    // 1. Features and matches.
    const double work = std::min(1.0, std::sqrt(kWorkMegapixels * 1e6 / area));
    std::vector<cv::detail::ImageFeatures> features(static_cast<size_t>(n));
    {
        // Dec 3: up to 10000 features, lower contrast threshold. With 4000, a frame full of texture (paving, branches)
        // spent them all away from its overlap with a plain sky / sea neighbour, so that pair didn't match (a 5-frame
        // outdoor set matched 3 of 5; with these, every neighbour pair matches with confidence 1.6-2.6).
        // Frames in parallel (9 frames took ~35 s one after another on the phone).
        cv::parallel_for_(cv::Range(0, n), [&](const cv::Range& range) {
            auto sift = cv::SIFT::create(10000, 3, 0.02);
            for (int i = range.start; i < range.end; ++i) {
                cv::Mat small;
                cv::resize(in.frames[size_t(i)], small, cv::Size(), work, work, cv::INTER_AREA);
                cv::detail::computeImageFeatures(sift, small, features[size_t(i)]);
                features[size_t(i)].img_idx = i;
            }
        }, std::min(n, 4));
    }
    const bool gyro = int(in.orientations.size()) == n &&
                      std::all_of(in.orientations.begin(), in.orientations.end(),
                                  [](const std::vector<float>& m) { return m.size() == 9; }) &&
                      in.fovShortDeg > 1.0;
    const double knownFocal =
        in.fovShortDeg > 1.0 ? (std::min(full.width, full.height) * 0.5) / std::tan(in.fovShortDeg * kPi / 360.0) : 0.0;
    const int quarter = gyro ? frameQuarter(in.orientations[0], full) : 0;
    std::vector<cv::Matx33d> gyroR(static_cast<size_t>(n));
    if (gyro)
        for (int i = 0; i < n; ++i) gyroR[size_t(i)] = gyroCamera(in.orientations[size_t(i)], quarter);
    std::vector<cv::detail::MatchesInfo> pairwise;
    {
        // With the gyro, only frames whose views can overlap are matched (big sets: far fewer pairs).
        cv::Mat mask(n, n, CV_8U, cv::Scalar(1));
        if (gyro) {
            const double longSide = std::max(full.width, full.height) * 0.5;
            const double reach = 2.0 * std::atan(longSide * std::sqrt(2.0) / knownFocal) * 180.0 / kPi;
            for (int i = 0; i < n; ++i)
                for (int j = 0; j < n; ++j)
                    if (i != j && angleBetween(gyroR[size_t(i)], gyroR[size_t(j)]) > reach) mask.at<uchar>(i, j) = 0;
        }
        cv::detail::BestOf2NearestMatcher matcher(false, 0.25f);
        matcher(features, pairwise, mask.getUMat(cv::ACCESS_READ));
        matcher.collectGarbage();
        std::string pairs;
        for (int i = 0; i < n; ++i)
            for (int j = i + 1; j < n; ++j) {
                const auto& m = pairwise[size_t(i * n + j)];
                if (m.confidence <= 0.0) continue;
                char text[48];
                std::snprintf(text, sizeof text, " %d-%d:%.2f/%d", i + 1, j + 1, m.confidence, m.num_inliers);
                pairs += text;
            }
        PANO_LOG("PANO_MATCHES%s", pairs.c_str());
    }

    // 2. Cameras.
    std::vector<CameraParams> cameras(static_cast<size_t>(n));
    std::string method;
    const float conf = 0.6f;
    if (gyro) {
        for (int i = 0; i < n; ++i) {
            auto& c = cameras[size_t(i)];
            c.focal = knownFocal * work;
            c.aspect = 1.0;
            c.ppx = full.width * work * 0.5;
            c.ppy = full.height * work * 0.5;
            c.R = toMat32(gyroR[size_t(i)]);
        }
        // Refine each group of frames that matched each other (Dec 3: every group, not only the biggest), each turned
        // onto the gyro's level and heading; frames that matched nothing keep their gyro place. A weak, wrong match
        // can make the bundle adjustment diverge (a 3x3 with a plain dark frame: 3 matches of 5-15 points), so a
        // failed or implausible group is tried again with only the stronger matches (confidence 1.0, then 1.5);
        // the try that refines the most frames wins.
        auto refineAt = [&](float threshold, std::vector<CameraParams>& cams) {
            int count = 0;
            for (const auto& group : matchGroups(pairwise, n, threshold)) {
                if (group.size() < 2) continue;
                std::vector<cv::detail::ImageFeatures> feats;
                std::vector<cv::detail::MatchesInfo> pw;
                subsetOf(group, features, pairwise, n, feats, pw);
                std::vector<CameraParams> sub;
                for (int idx : group) sub.push_back(cams[size_t(idx)]);
                cv::detail::BundleAdjusterRay adjuster;
                adjuster.setConfThresh(threshold);
                bool ok = false;
                try {
                    ok = adjuster(feats, pw, sub);
                } catch (const cv::Exception& e) {
                    PANO_LOG("PANO_BA threw %s", e.what());
                }
                if (!ok) {
                    PANO_LOG("PANO_BA failed frames=%zu first=%d conf=%.1f", group.size(), group[0] + 1, threshold);
                    continue;
                }
                std::vector<cv::Matx33d> solved, target;
                for (size_t k = 0; k < group.size(); ++k) {
                    solved.push_back(toMatx(sub[k].R));
                    target.push_back(gyroR[size_t(group[k])]);
                }
                const cv::Matx33d align = procrustes(target, solved);
                double worstAngle = 0.0, worstFocal = 0.0;
                for (size_t k = 0; k < group.size(); ++k) {
                    worstAngle = std::max(worstAngle, angleBetween(align * solved[k], target[k]));
                    worstFocal = std::max(worstFocal, std::abs(sub[k].focal / (knownFocal * work) - 1.0));
                }
                PANO_LOG("PANO_BA frames=%zu first=%d conf=%.1f worstAngle=%.2f worstFocal=%.3f", group.size(),
                         group[0] + 1, threshold, worstAngle, worstFocal);
                // The gyro drifts a little; more than this means the matches went wrong.
                if (worstAngle <= 6.0 && worstFocal <= 0.12) {
                    for (size_t k = 0; k < group.size(); ++k) {
                        auto& c = cams[size_t(group[k])];
                        c = sub[k];
                        c.R = toMat32(align * solved[k]);
                    }
                    count += int(group.size());
                }
            }
            return count;
        };
        int refined = 0;
        {
            const std::vector<CameraParams> start = cameras;
            for (float threshold : {0.6f, 1.0f, 1.5f}) {
                std::vector<CameraParams> tried = start;
                const int count = refineAt(threshold, tried);
                if (count > refined) {
                    refined = count;
                    cameras = tried;
                }
                if (refined == n) break;
            }
        }
        method = refined >= 2 ? (refined == n ? "gyro + SIFT features" : "gyro + SIFT features (" + std::to_string(refined) +
                                                                            " of " + std::to_string(n) + " matched)")
                              : "gyro placement (frames didn't match)";
        // Heading: the middle of the set faces forward. Up / down sweeps and sets aimed well up or down also tilt to
        // their middle (else the projection stretches without limit); the rest stay level (verticals upright).
        cv::Vec3d sum(0, 0, 0);
        for (const auto& c : cameras) {
            const cv::Matx33d r = toMatx(c.R);
            sum += cv::Vec3d(r(0, 2), r(1, 2), r(2, 2));
        }
        const double yaw = std::atan2(sum[0], sum[2]);
        cv::Matx33d turn = rotY(-yaw);
        const cv::Vec3d mid = turn * sum;
        const double pitch = std::atan2(-mid[1], std::hypot(mid[0], mid[2]));
        const bool tilt = in.vertical || std::abs(pitch) > 25.0 * kPi / 180.0;
        if (tilt) turn = rotX(-pitch) * turn;
        for (auto& c : cameras) c.R = toMat32(turn * toMatx(c.R));
        PANO_LOG("PANO_CAMERAS gyro=1 quarter=%d refined=%d pitch=%.1f tilted=%d focal=%.0f", quarter, refined,
                 pitch * 180.0 / kPi, int(tilt), knownFocal);
        method += tilt ? ", aimed at the set's middle" : ", levelled by gravity";
    } else {
        auto feats = features;
        auto pw = pairwise;
        const std::vector<int> component = cv::detail::leaveBiggestComponent(feats, pw, conf);
        if (int(component.size()) < n) {
            result.error = "frames didn't overlap enough to match";
            return result;
        }
        cv::detail::HomographyBasedEstimator estimator;
        if (!estimator(features, pairwise, cameras)) {
            result.error = "couldn't line the frames up";
            return result;
        }
        for (auto& c : cameras) {
            cv::Mat r;
            c.R.convertTo(r, CV_32F);
            c.R = r;
        }
        // As with the gyro: weak matches can make the adjustment diverge; try again with only the stronger ones.
        const std::vector<CameraParams> start = cameras;
        bool solvedOk = false;
        for (float threshold : {0.6f, 1.0f, 1.5f}) {
            cameras = start;
            cv::detail::BundleAdjusterRay adjuster;
            adjuster.setConfThresh(threshold);
            try {
                solvedOk = adjuster(features, pairwise, cameras);
            } catch (const cv::Exception&) {
                solvedOk = false;
            }
            PANO_LOG("PANO_BA all frames conf=%.1f ok=%d", threshold, int(solvedOk));
            if (solvedOk) break;
        }
        if (!solvedOk) {
            result.error = "couldn't solve the camera turns";
            return result;
        }
        if (!in.vertical) {
            std::vector<cv::Mat> rs;
            for (auto& c : cameras) rs.push_back(c.R.clone());
            cv::detail::waveCorrect(rs, cv::detail::WAVE_CORRECT_HORIZ);
            for (int i = 0; i < n; ++i) cameras[size_t(i)].R = rs[size_t(i)];
        }
        method = "SIFT features";
        PANO_LOG("PANO_CAMERAS gyro=0");
    }
    // Back to full size.
    for (auto& c : cameras) {
        c.focal /= work;
        c.ppx /= work;
        c.ppy /= work;
    }
    std::vector<double> focals;
    for (const auto& c : cameras) focals.push_back(c.focal);
    std::sort(focals.begin(), focals.end());
    const double warpScale = focals[focals.size() / 2];

    // Canvas and memory: the compose size shrinks (rarely) to fit.
    double compose = 1.0;
    std::vector<cv::Point> corners(static_cast<size_t>(n));
    std::vector<cv::Size> sizes(static_cast<size_t>(n));
    auto plan = [&](double s) {
        auto warper = makeWarper(projection, float(warpScale * s));
        for (int i = 0; i < n; ++i) {
            CameraParams c = cameras[size_t(i)];
            c.focal *= s;
            c.ppx *= s;
            c.ppy *= s;
            cv::Mat k;
            c.K().convertTo(k, CV_32F);
            const cv::Rect roi = warper->warpRoi(cv::Size(cvRound(full.width * s), cvRound(full.height * s)), k, c.R);
            corners[size_t(i)] = roi.tl();
            sizes[size_t(i)] = roi.size();
        }
        return cv::detail::resultRoi(corners, sizes);
    };
    const double framesArea = area * n;
    cv::Rect canvas;
    double largestWarped = 0.0;
    auto planOk = [&] {
        canvas = plan(1.0);
        largestWarped = 0.0;
        for (const auto& s : sizes) largestWarped = std::max(largestWarped, double(s.area()));
        PANO_LOG("PANO_CANVAS_NEW planned=%dx%d (%.1f MP) frames=%.1f MP largest=%.1f MP projection=%d", canvas.width,
                 canvas.height, double(canvas.width) * canvas.height / 1e6, framesArea / 1e6, largestWarped / 1e6,
                 projection);
        return canvas.width > 0 && canvas.height > 0 && canvas.width <= 32000 && canvas.height <= 32000 &&
               double(canvas.width) * canvas.height <= 3.0 * framesArea &&
               (largestWarped <= 6.0 * area || (projection == 4 && largestWarped <= 12.0 * area));
    };
    // Dec 3: a set too tall or wide for its projection (Rectilinear and Cylindrical stretch without limit toward
    // 90° from the middle; a 3x3 on the 1x reaches about ±88° up and down) is made Spherical instead of failing.
    // A set reaching nearly straight up or down (3x3 on the 1x: its top and bottom rows reach about ±89°, the corners
    // past the pole) covers a pole of the sphere too: such a frame would stretch across the whole canvas. Then the
    // sphere is laid on its side (the set's up / down runs along the sphere's equator) and the result turned upright
    // at the end.
    bool transverse = false;
    if (!planOk()) {
        if (projection != 4) {
            projection = 4;
            result.projection = 4;
        }
        if (!planOk()) {
            const cv::Matx33d side(0, -1, 0, 1, 0, 0, 0, 0, 1);  // up (-y) becomes +x
            for (auto& c : cameras) c.R = toMat32(side * toMatx(c.R));
            transverse = true;
            PANO_LOG("PANO_TRANSVERSE sphere on its side");
            if (!planOk()) {
                result.error = "the frames' places came out wrong";
                return result;
            }
        }
    }
    {
        const double need = double(canvas.area()) * kBytesPerCanvasPixel + largestWarped * kBytesPerWarpedPixel;
        const double budget =
            std::min(kMaxCanvasPixels * kBytesPerCanvasPixel, in.availableBytes > 0.0 ? 0.5 * in.availableBytes : 4e9);
        if (need > budget) {
            compose = std::sqrt(budget / need);
            if (compose < 0.3) {
                result.error = "not enough memory";
                return result;
            }
            canvas = plan(compose);
            largestWarped = 0.0;
            for (const auto& s : sizes) largestWarped = std::max(largestWarped, double(s.area()));
            PANO_LOG("PANO_CANVAS_REDUCED compose=%.2f canvas=%dx%d", compose, canvas.width, canvas.height);
        }
    }

    // 2b. Small warped copies: photometric fit and seams.
    const double seamScale = std::min(1.0, std::sqrt(kSeamMegapixels * 1e6 / area));
    auto smallWarper = makeWarper(projection, float(warpScale * seamScale));
    std::vector<cv::Mat> smallK(static_cast<size_t>(n));
    for (int i = 0; i < n; ++i) {
        CameraParams c = cameras[size_t(i)];
        c.focal *= seamScale;
        c.ppx *= seamScale;
        c.ppy *= seamScale;
        c.K().convertTo(smallK[size_t(i)], CV_32F);
    }
    const cv::Size smallSize(cvRound(full.width * seamScale), cvRound(full.height * seamScale));
    std::vector<cv::Point> smallCorners(static_cast<size_t>(n));
    std::vector<cv::Mat> smallImages(static_cast<size_t>(n)), smallMasks(static_cast<size_t>(n)), smallTrim(static_cast<size_t>(n));
    {
        const cv::Mat ones(smallSize, CV_8U, cv::Scalar(255));
        cv::Mat trim = cv::Mat::zeros(smallSize, CV_8U);
        const int tx = smallSize.width / 10, ty = smallSize.height / 10;
        trim(cv::Rect(tx, ty, smallSize.width - 2 * tx, smallSize.height - 2 * ty)).setTo(255);
        const cv::Mat radius = radiusMap(smallSize);
        std::vector<cv::Mat> radii(static_cast<size_t>(n));
        for (int i = 0; i < n; ++i) {
            cv::Mat small;
            cv::resize(in.frames[size_t(i)], small, smallSize, 0, 0, cv::INTER_AREA);
            smallCorners[size_t(i)] = smallWarper->warp(small, smallK[size_t(i)], cameras[size_t(i)].R, cv::INTER_LINEAR,
                                                         cv::BORDER_REFLECT, smallImages[size_t(i)]);
            smallWarper->warp(ones, smallK[size_t(i)], cameras[size_t(i)].R, cv::INTER_NEAREST, cv::BORDER_CONSTANT,
                              smallMasks[size_t(i)]);
            smallWarper->warp(trim, smallK[size_t(i)], cameras[size_t(i)].R, cv::INTER_NEAREST, cv::BORDER_CONSTANT,
                              smallTrim[size_t(i)]);
            smallWarper->warp(radius, smallK[size_t(i)], cameras[size_t(i)].R, cv::INTER_LINEAR, cv::BORDER_CONSTANT,
                              radii[size_t(i)]);
        }
        // Photometric fit on the inner part of the overlaps (masks eroded a little).
        std::vector<cv::Mat> eroded(static_cast<size_t>(n));
        for (int i = 0; i < n; ++i) cv::erode(smallMasks[size_t(i)], eroded[size_t(i)], cv::Mat(), cv::Point(-1, -1), 3);
        const Photometric fit = fitPhotometric(smallImages, eroded, radii, smallCorners);
        const bool correct = fit.vignette || std::any_of(fit.gain.begin(), fit.gain.end(),
                                                         [](double g) { return std::abs(g) > 0.01; });
        if (correct) {
            for (int i = 0; i < n; ++i) {
                applyPhotometric(in.frames[size_t(i)], fit.gain[size_t(i)], fit.a, fit.b);
                cv::Mat small;
                cv::resize(in.frames[size_t(i)], small, smallSize, 0, 0, cv::INTER_AREA);
                smallWarper->warp(small, smallK[size_t(i)], cameras[size_t(i)].R, cv::INTER_LINEAR, cv::BORDER_REFLECT,
                                  smallImages[size_t(i)]);
            }
        }
        if (fit.vignette) {
            char text[64];
            std::snprintf(text, sizeof text, ", vignetting %.1f EV corrected", fit.cornerStops);
            method += text;
        }
        if (fit.samples >= 2000) method += ", exposure matched";
    }

    // 3. Seams. Each frame's outer 10% goes to a neighbour wherever one's inner part covers it.
    std::vector<cv::UMat> seamMasks(static_cast<size_t>(n)), seamImages(static_cast<size_t>(n));
    {
        const cv::Rect smallCanvas = cv::detail::resultRoi(smallCorners, [&] {
            std::vector<cv::Size> s;
            for (const auto& m : smallImages) s.push_back(m.size());
            return s;
        }());
        cv::Mat innerCount = cv::Mat::zeros(smallCanvas.size(), CV_8U);
        auto at = [&](int i) {
            return cv::Rect(smallCorners[size_t(i)] - smallCanvas.tl(), smallImages[size_t(i)].size());
        };
        for (int i = 0; i < n; ++i) {
            cv::Mat inner = smallTrim[size_t(i)] & smallMasks[size_t(i)];
            cv::Mat roi = innerCount(at(i));
            cv::add(roi, cv::Scalar(1), roi, inner);
        }
        for (int i = 0; i < n; ++i) {
            cv::Mat inner = smallTrim[size_t(i)] & smallMasks[size_t(i)];
            // Covered by someone else's inner part: count minus this frame's own.
            cv::Mat others = innerCount(at(i)).clone();
            cv::subtract(others, cv::Scalar(1), others, inner);
            cv::Mat outerOnly = smallMasks[size_t(i)] & ~inner;
            cv::Mat give = outerOnly & (others > 0);
            cv::Mat mask = smallMasks[size_t(i)] & ~give;
            mask.copyTo(seamMasks[size_t(i)]);
            cv::Mat f;
            smallImages[size_t(i)].convertTo(f, CV_32F);
            f.copyTo(seamImages[size_t(i)]);
        }
        try {
            cv::detail::GraphCutSeamFinder finder(cv::detail::GraphCutSeamFinderBase::COST_COLOR_GRAD);
            finder.find(seamImages, smallCorners, seamMasks);
        } catch (const cv::Exception& e) {
            PANO_LOG("PANO_SEAMS graph cut threw %s; Voronoi instead", e.what());
            cv::detail::VoronoiSeamFinder voronoi;
            std::vector<cv::Size> s;
            for (const auto& m : smallImages) s.push_back(m.size());
            voronoi.find(s, smallCorners, seamMasks);
        }
        seamImages.clear();
    }

    // Wide low-band weights (small, normalised over all frames): each frame's seam area blurred by ~3% of a frame.
    std::vector<cv::Mat> wideWeights(static_cast<size_t>(n));
    {
        const double sigma = std::max(2.0, 0.035 * std::sqrt(double(smallSize.area())));
        std::vector<cv::Size> s;
        for (const auto& m : smallImages) s.push_back(m.size());
        const cv::Rect smallCanvas = cv::detail::resultRoi(smallCorners, s);
        cv::Mat sum = cv::Mat::zeros(smallCanvas.size(), CV_32F);
        for (int i = 0; i < n; ++i) {
            cv::Mat seam;
            seamMasks[size_t(i)].getMat(cv::ACCESS_READ).convertTo(seam, CV_32F, 1.0 / 255.0);
            // Blur on the whole small canvas, so the weight reaches past this frame's own seam into the overlap.
            cv::Mat placed = cv::Mat::zeros(smallCanvas.size(), CV_32F);
            const cv::Rect r(smallCorners[size_t(i)] - smallCanvas.tl(), seam.size());
            seam.copyTo(placed(r));
            cv::GaussianBlur(placed, placed, cv::Size(), sigma);
            cv::Mat valid;
            smallMasks[size_t(i)].convertTo(valid, CV_32F, 1.0 / 255.0);
            cv::Mat w = placed(r).mul(valid) + valid * 1e-4f;
            cv::Mat sumRoi = sum(r);
            sumRoi += w;
            wideWeights[size_t(i)] = w;
        }
        for (int i = 0; i < n; ++i) {
            const cv::Rect r(smallCorners[size_t(i)] - smallCanvas.tl(), wideWeights[size_t(i)].size());
            cv::Mat denom = cv::max(sum(r), 1e-6);
            cv::divide(wideWeights[size_t(i)], denom, wideWeights[size_t(i)]);
        }
    }
    smallImages.clear();
    smallTrim.clear();

    // 4. Compose at full size: Lanczos warp, fine detail from the seam owner, the rest blended wide.
    auto warper = makeWarper(projection, float(warpScale * compose));
    cv::Mat accLow(canvas.size(), CV_32FC3, cv::Scalar::all(0));
    cv::Mat accW(canvas.size(), CV_32F, cv::Scalar(0));
    cv::Mat accHigh(canvas.size(), CV_16SC3, cv::Scalar::all(0));
    const double lowSigma = std::max(1.5, 6.0 * std::sqrt(area / 12.6e6) * compose);
    const cv::Size composeSize(cvRound(full.width * compose), cvRound(full.height * compose));
    for (int i = 0; i < n; ++i) {
        CameraParams c = cameras[size_t(i)];
        c.focal *= compose;
        c.ppx *= compose;
        c.ppy *= compose;
        cv::Mat k;
        c.K().convertTo(k, CV_32F);
        cv::Mat src = in.frames[size_t(i)];
        if (compose < 1.0) cv::resize(src, src, composeSize, 0, 0, cv::INTER_AREA);
        cv::Mat warped, valid;
        const cv::Point corner = warper->warp(src, k, c.R, cv::INTER_LANCZOS4, cv::BORDER_REFLECT, warped);
        {
            const cv::Mat ones(src.size(), CV_8U, cv::Scalar(255));
            warper->warp(ones, k, c.R, cv::INTER_NEAREST, cv::BORDER_CONSTANT, valid);
        }
        src.release();
        in.frames[size_t(i)].release();
        // The seam (who owns the fine detail) and the wide weight, up to this size.
        cv::Mat owner, weight;
        cv::resize(seamMasks[size_t(i)].getMat(cv::ACCESS_READ), owner, warped.size(), 0, 0, cv::INTER_LINEAR);
        owner = (owner > 127) & valid;
        cv::dilate(owner, owner, cv::Mat());
        owner &= valid;
        cv::resize(wideWeights[size_t(i)], weight, warped.size(), 0, 0, cv::INTER_LINEAR);
        cv::Mat validF;
        valid.convertTo(validF, CV_32F, 1.0 / 255.0);
        weight = weight.mul(validF);
        validF.release();
        // Strips with a margin for the low-pass blur.
        const int margin = int(std::ceil(lowSigma * 3.0)) + 2;
        const int strip = 512;
        for (int y0 = 0; y0 < warped.rows; y0 += strip) {
            const int y1 = std::min(warped.rows, y0 + strip);
            const int a0 = std::max(0, y0 - margin), a1 = std::min(warped.rows, y1 + margin);
            cv::Mat f, low;
            warped.rowRange(a0, a1).convertTo(f, CV_32FC3);
            cv::GaussianBlur(f, low, cv::Size(), lowSigma, lowSigma, cv::BORDER_REFLECT);
            const cv::Rect inner(0, y0 - a0, warped.cols, y1 - y0);
            const cv::Mat fIn = f(inner), lowIn = low(inner);
            const cv::Mat w = weight.rowRange(y0, y1), own = owner.rowRange(y0, y1);
            const cv::Rect dst(corner.x - canvas.x, corner.y - canvas.y + y0, warped.cols, y1 - y0);
            cv::Mat accL = accLow(dst), accWW = accW(dst), accH = accHigh(dst);
            for (int y = 0; y < inner.height; ++y) {
                const auto* pf = fIn.ptr<cv::Vec3f>(y);
                const auto* pl = lowIn.ptr<cv::Vec3f>(y);
                const float* pw = w.ptr<float>(y);
                const uchar* po = own.ptr<uchar>(y);
                auto* al = accL.ptr<cv::Vec3f>(y);
                float* aw = accWW.ptr<float>(y);
                auto* ah = accH.ptr<cv::Vec3s>(y);
                for (int x = 0; x < inner.width; ++x) {
                    if (pw[x] > 0.0f) {
                        al[x] += pl[x] * pw[x];
                        aw[x] += pw[x];
                    }
                    if (po[x]) {
                        const cv::Vec3f h = pf[x] - pl[x];
                        ah[x] = cv::Vec3s(cv::saturate_cast<short>(h[0]), cv::saturate_cast<short>(h[1]),
                                          cv::saturate_cast<short>(h[2]));
                    }
                }
            }
        }
        PANO_LOG("PANO_COMPOSED frame=%d size=%dx%d", i + 1, warped.cols, warped.rows);
    }
    seamMasks.clear();
    wideWeights.clear();

    cv::Mat pano(canvas.size(), CV_8UC3, cv::Scalar::all(0));
    cv::parallel_for_(cv::Range(0, canvas.height), [&](const cv::Range& range) {
        for (int y = range.start; y < range.end; ++y) {
            const auto* al = accLow.ptr<cv::Vec3f>(y);
            const float* aw = accW.ptr<float>(y);
            const auto* ah = accHigh.ptr<cv::Vec3s>(y);
            auto* out = pano.ptr<cv::Vec3b>(y);
            for (int x = 0; x < canvas.width; ++x) {
                if (aw[x] <= 1e-6f) continue;
                const float inv = 1.0f / aw[x];
                for (int ch = 0; ch < 3; ++ch) out[x][ch] = cv::saturate_cast<uchar>(al[x][ch] * inv + ah[x][ch]);
            }
        }
    });
    // The sphere on its side: the set's up is on the right; turn it upright.
    if (transverse) cv::rotate(pano, pano, cv::ROTATE_90_COUNTERCLOCKWISE);
    result.pano = pano;
    result.framesUsed = n;
    result.how = method + ", Lanczos warp, two-band blend" +
                 (compose < 1.0 ? ", composed at " + std::to_string(int(compose * 100.0 + 0.5)) + "%" : std::string());
    return result;
}

}  // namespace rawrpano
