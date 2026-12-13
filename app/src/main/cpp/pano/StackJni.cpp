// X14U Stack (Nov 17): a burst's or timed run's JPEGs into one photo.
//   Average  every frame's mean: a long exposure (smooth water, blurred clouds), and less noise.
//   Lighten  the brightest value per pixel: star trails, light trails.
//   Clean    the mean of each pixel without the frames where it strays (> 2.5 sigma in luma from its own mean):
//            people and cars that pass go, the empty scene stays. Two passes, memory independent of frame count.
// Align (handheld runs): each frame is matched to the middle one (ORB features, RANSAC homography on a ~1.5 MP
// copy) and warped onto it; a frame that can't be matched is left out. Built into librawrcam_pano (OpenCV).
// Align tripod (Dec 13, user's timed runs: OIS jitter and a tripod head's settle of 1-4 px left the average soft,
// and the handheld warp softened it more): each frame is only shifted, by a sub-pixel amount measured on 256 px
// patches of the scene that stay put (patches whose content still matches between the first, middle and last
// frames: land, not clouds or water), the patches' agreeing median; Lanczos resampling. The same measurement
// steadies the video export (shifts()).
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <functional>
#include <string>
#include <vector>

#include <opencv2/calib3d.hpp>
#include <opencv2/core.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>

#define STACK_LOG(...) __android_log_print(ANDROID_LOG_INFO, "RawrStack", __VA_ARGS__)

namespace {

struct Aligner {
    cv::Ptr<cv::ORB> orb = cv::ORB::create(3000);
    cv::BFMatcher matcher{cv::NORM_HAMMING};
    double scale = 1.0;
    std::vector<cv::KeyPoint> refPoints;
    cv::Mat refDescriptors;
    cv::Size size;

    static cv::Mat small(const cv::Mat& bgr, double scale) {
        cv::Mat gray;
        cv::cvtColor(bgr, gray, cv::COLOR_BGR2GRAY);
        if (scale < 1.0) cv::resize(gray, gray, cv::Size(), scale, scale, cv::INTER_AREA);
        return gray;
    }

    void reference(const cv::Mat& bgr) {
        size = bgr.size();
        scale = std::min(1.0, std::sqrt(1.5e6 / double(bgr.total())));
        orb->detectAndCompute(small(bgr, scale), cv::noArray(), refPoints, refDescriptors);
    }

    // [bgr] warped onto the reference; false when it can't be matched well.
    bool align(cv::Mat& bgr) const {
        if (refDescriptors.empty() || bgr.size() != size) return false;
        std::vector<cv::KeyPoint> points;
        cv::Mat descriptors;
        orb->detectAndCompute(small(bgr, scale), cv::noArray(), points, descriptors);
        if (descriptors.empty()) return false;
        std::vector<std::vector<cv::DMatch>> knn;
        matcher.knnMatch(descriptors, refDescriptors, knn, 2);
        std::vector<cv::Point2f> from, to;
        for (const auto& m : knn) {
            if (m.size() == 2 && m[0].distance < 0.75f * m[1].distance) {
                from.push_back(points[m[0].queryIdx].pt);
                to.push_back(refPoints[m[0].trainIdx].pt);
            }
        }
        if (from.size() < 30) return false;
        std::vector<unsigned char> inliers;
        cv::Mat h = cv::findHomography(from, to, cv::RANSAC, 3.0, inliers);
        if (h.empty() || cv::countNonZero(inliers) < 25) return false;
        // To full size: S^-1 H S.
        cv::Mat s = (cv::Mat_<double>(3, 3) << scale, 0, 0, 0, scale, 0, 0, 0, 1);
        cv::Mat full = s.inv() * h * s;
        cv::Mat warped;
        cv::warpPerspective(bgr, warped, full, size, cv::INTER_LINEAR, cv::BORDER_REPLICATE);
        bgr = warped;
        return true;
    }
};

// Tripod alignment: shift only (see the top).
struct ShiftAligner {
    static constexpr int kPatch = 256;
    static constexpr int kMargin = 96;
    cv::Mat ref;  // CV_32F gray of the reference
    std::vector<cv::Point> anchors;
    cv::Mat window;

    static cv::Mat gray32(const cv::Mat& img) {
        cv::Mat g;
        if (img.channels() == 3) cv::cvtColor(img, g, cv::COLOR_BGR2GRAY); else g = img;
        cv::Mat f;
        g.convertTo(f, CV_32F);
        return f;
    }

    cv::Point2d correlate(const cv::Mat& a, const cv::Mat& b, cv::Point p, double* response) const {
        const cv::Rect r(p.x, p.y, kPatch, kPatch);
        return cv::phaseCorrelate(a(r), b(r), window, response);
    }

    // [probes]: grays of a few frames (first, last) that tell still patches from moving ones. False: too few.
    bool reference(const cv::Mat& gray, const std::vector<cv::Mat>& probes) {
        ref = gray;
        window.release();
        cv::createHanningWindow(window, cv::Size(kPatch, kPatch), CV_32F);
        anchors.clear();
        if (gray.cols < kPatch + 2 * kMargin || gray.rows < kPatch + 2 * kMargin) return false;
        // Texture on an 1/8 copy (the grain averages out there): the patches' mean gradient energy.
        cv::Mat small, gx, gy, energy;
        cv::resize(gray, small, cv::Size(gray.cols / 8, gray.rows / 8), 0, 0, cv::INTER_AREA);
        cv::Sobel(small, gx, CV_32F, 1, 0);
        cv::Sobel(small, gy, CV_32F, 0, 1);
        energy = gx.mul(gx) + gy.mul(gy);
        std::vector<std::pair<double, cv::Point>> scored;
        for (int y = kMargin; y + kPatch + kMargin <= gray.rows; y += kPatch) {
            for (int x = kMargin; x + kPatch + kMargin <= gray.cols; x += kPatch) {
                const cv::Rect cell(x / 8, y / 8, kPatch / 8, kPatch / 8);
                const double e = cv::mean(energy(cell))[0];
                double still = 1.0;
                for (const auto& probe : probes) {
                    double r = 0.0;
                    correlate(ref, probe, {x, y}, &r);
                    still = std::min(still, r);
                }
                if (still > 0.3) scored.push_back({e * still, cv::Point(x, y)});
            }
        }
        std::sort(scored.begin(), scored.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
        for (size_t i = 0; i < scored.size() && i < 24; ++i) anchors.push_back(scored[i].second);
        STACK_LOG("STACK_SHIFT_ANCHORS %d of %d cells", int(anchors.size()), int(scored.size()));
        return anchors.size() >= 4;
    }

    // The shift that puts [gray] onto the reference (reference = frame shifted by it); false when the patches disagree.
    bool measure(const cv::Mat& gray, cv::Point2d& shift) const {
        if (anchors.size() < 4 || gray.size() != ref.size()) return false;
        std::vector<cv::Point2d> found;
        for (const auto& p : anchors) {
            double r = 0.0;
            const auto d = correlate(ref, gray, p, &r);
            if (r > 0.15) found.push_back(d);
        }
        if (found.size() < 4) return false;
        std::vector<double> xs, ys;
        for (const auto& d : found) { xs.push_back(d.x); ys.push_back(d.y); }
        auto median = [](std::vector<double> v) {
            std::nth_element(v.begin(), v.begin() + v.size() / 2, v.end());
            return v[v.size() / 2];
        };
        const cv::Point2d med(median(xs), median(ys));
        cv::Point2d sum(0, 0);
        int agree = 0;
        for (const auto& d : found) {
            if (std::abs(d.x - med.x) <= 0.75 && std::abs(d.y - med.y) <= 0.75) { sum += d; ++agree; }
        }
        if (agree < 3) return false;
        // phaseCorrelate gives how far the frame's content moved from the reference: undo it.
        shift = -sum / agree;
        return true;
    }
};

// Every frame's shift onto [mid] (full-size grays); frames that can't be measured take the shift between their
// measured neighbours (linear; the nearest at the ends): a tripod's drift is smooth. [tick] false = stop (empty).
std::vector<cv::Point2d> tripodShifts(const std::vector<std::string>& paths, size_t mid, const ShiftAligner& shifter,
                                      const std::function<bool(int, int)>& tick, int* measured, int* filled) {
    const size_t count = paths.size();
    std::vector<cv::Point2d> shift(count, {0, 0});
    std::vector<bool> ok(count, false);
    ok[mid] = true;
    *measured = 0;
    *filled = 0;
    for (size_t i = 0; i < count; ++i) {
        if (i != mid) {
            cv::Mat g = cv::imread(paths[i], cv::IMREAD_GRAYSCALE);
            cv::Point2d d;
            if (!g.empty() && g.size() == shifter.ref.size() && shifter.measure(ShiftAligner::gray32(g), d)) {
                shift[i] = d;
                ok[i] = true;
                ++*measured;
            }
        }
        if (tick && !tick(int(i + 1), int(count))) return {};
    }
    for (size_t i = 0; i < count; ++i) {
        if (ok[i]) continue;
        long before = long(i) - 1, after = long(i) + 1;
        while (before >= 0 && !ok[size_t(before)]) --before;
        while (after < long(count) && !ok[size_t(after)]) ++after;
        if (before >= 0 && after < long(count)) {
            const double t = double(long(i) - before) / double(after - before);
            shift[i] = shift[size_t(before)] * (1.0 - t) + shift[size_t(after)] * t;
        } else {
            shift[i] = shift[size_t(before >= 0 ? before : after)];
        }
        ++*filled;
        STACK_LOG("STACK_SHIFT_FILLED frame=%d dx=%.2f dy=%.2f", int(i), shift[i].x, shift[i].y);
    }
    return shift;
}

std::string jstr(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

}  // namespace

// paths: the frames (JPEG); mode 0 Average, 1 Lighten, 2 Clean; alignMode 0 off, 1 handheld, 2 tripod (shift only);
// progress.onProgress(done, total) false = stop. Returns "OK|<frames used> of <frames>[, <aligned> aligned]" or why not.
extern "C" JNIEXPORT jstring JNICALL Java_com_rawr_camera_burst_FrameStackNative_stack(
    JNIEnv* env, jobject, jobjectArray jpaths, jint mode, jint alignMode, jstring jout, jint quality, jobject progress) {
    std::vector<std::string> paths;
    const jsize n = env->GetArrayLength(jpaths);
    for (jsize i = 0; i < n; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(jpaths, i));
        paths.push_back(jstr(env, s));
        env->DeleteLocalRef(s);
    }
    const std::string out = jstr(env, jout);
    if (paths.size() < 2) return env->NewStringUTF("Needs at least 2 frames");
    jmethodID onProgress = nullptr;
    if (progress) {
        jclass cls = env->GetObjectClass(progress);
        onProgress = env->GetMethodID(cls, "onProgress", "(II)Z");
        env->DeleteLocalRef(cls);
    }
    const int passes = mode == 2 ? 2 : 1;
    const int total = int(paths.size()) * passes;
    int done = 0;
    auto tick = [&]() -> bool {
        ++done;
        return !onProgress || env->CallBooleanMethod(progress, onProgress, done, total) == JNI_TRUE;
    };
    try {
        // The middle frame is the reference (alignment and the size every frame must have).
        cv::Mat reference = cv::imread(paths[paths.size() / 2], cv::IMREAD_COLOR);
        if (reference.empty()) return env->NewStringUTF("Can't read the frames");
        const cv::Size size = reference.size();
        const bool align = alignMode != 0;
        const bool tripod = alignMode == 2;
        Aligner aligner;
        ShiftAligner shifter;
        bool shiftReady = false;
        if (align && !tripod) aligner.reference(reference);
        if (tripod) {
            std::vector<cv::Mat> probes;
            for (size_t i : {size_t(0), paths.size() - 1}) {
                cv::Mat g = cv::imread(paths[i], cv::IMREAD_GRAYSCALE);
                if (!g.empty() && g.size() == size) probes.push_back(ShiftAligner::gray32(g));
            }
            shiftReady = shifter.reference(ShiftAligner::gray32(reference), probes);
        }
        // Tripod: every frame measured first, gaps filled from the neighbours, then applied as the frames load.
        std::vector<cv::Point2d> tripodShift;
        if (tripod && shiftReady) {
            int measured = 0, filled = 0;
            tripodShift = tripodShifts(paths, paths.size() / 2, shifter, {}, &measured, &filled);
            STACK_LOG("STACK_SHIFTS %d of %d frames measured, %d filled", measured, int(paths.size()) - 1, filled);
        }
        int aligned = 0, skipped = 0;
        // Reads frame i (aligned when asked); empty when it can't be used.
        auto load = [&](size_t i, bool countAlign) -> cv::Mat {
            cv::Mat f = cv::imread(paths[i], cv::IMREAD_COLOR);
            if (f.empty() || f.size() != size) return {};
            if (align && i != paths.size() / 2) {
                if (tripod) {
                    // Too few still patches in the scene: the frames stay as they are (a tripod run is close).
                    if (i < tripodShift.size()) {
                        const cv::Point2d d = tripodShift[i];
                        if (std::abs(d.x) >= 0.02 || std::abs(d.y) >= 0.02) {
                            const cv::Mat m = (cv::Mat_<double>(2, 3) << 1, 0, d.x, 0, 1, d.y);
                            cv::Mat moved;
                            cv::warpAffine(f, moved, m, f.size(), cv::INTER_LANCZOS4, cv::BORDER_REPLICATE);
                            f = moved;
                        }
                        if (countAlign) {
                            ++aligned;
                            STACK_LOG("STACK_SHIFT frame=%d dx=%.2f dy=%.2f", int(i), d.x, d.y);
                        }
                    }
                } else {
                    if (!aligner.align(f)) return {};
                    if (countAlign) ++aligned;
                }
            }
            return f;
        };
        cv::Mat result;
        int used = 0;
        if (mode == 1) {
            // Lighten.
            result = cv::Mat::zeros(size, CV_8UC3);
            for (size_t i = 0; i < paths.size(); ++i) {
                cv::Mat f = load(i, true);
                if (f.empty()) ++skipped; else { cv::max(result, f, result); ++used; }
                if (!tick()) return env->NewStringUTF("Stopped");
            }
        } else {
            // Average (and Clean's first pass: the mean, and luma mean / variance per pixel).
            cv::Mat sum = cv::Mat::zeros(size, CV_32FC3);
            cv::Mat lumaSum, lumaSq;
            if (mode == 2) {
                lumaSum = cv::Mat::zeros(size, CV_32F);
                lumaSq = cv::Mat::zeros(size, CV_32F);
            }
            for (size_t i = 0; i < paths.size(); ++i) {
                cv::Mat f = load(i, true);
                if (f.empty()) {
                    ++skipped;
                } else {
                    cv::accumulate(f, sum);
                    if (mode == 2) {
                        cv::Mat gray;
                        cv::cvtColor(f, gray, cv::COLOR_BGR2GRAY);
                        cv::accumulate(gray, lumaSum);
                        cv::accumulateSquare(gray, lumaSq);
                    }
                    ++used;
                }
                if (!tick()) return env->NewStringUTF("Stopped");
            }
            if (used == 0) return env->NewStringUTF("No frame could be used");
            if (mode == 0) {
                sum.convertTo(result, CV_8UC3, 1.0 / used);
            } else {
                // Clean: per pixel, keep only the frames whose luma is within 2.5 sigma (at least 6 levels) of its mean.
                cv::Mat mean = lumaSum / used;
                cv::Mat var = lumaSq / used - mean.mul(mean);
                cv::Mat positive = cv::max(var, 0.0);
                cv::Mat sigma;
                cv::sqrt(positive, sigma);
                cv::Mat scaled = sigma * 2.5;
                cv::Mat limit = cv::max(scaled, 6.0);
                lumaSum.release();
                lumaSq.release();
                cv::Mat fallback;
                sum.convertTo(fallback, CV_8UC3, 1.0 / used);
                sum.setTo(cv::Scalar::all(0));
                cv::Mat count = cv::Mat::zeros(size, CV_32F);
                for (size_t i = 0; i < paths.size(); ++i) {
                    cv::Mat f = load(i, false);
                    if (!f.empty()) {
                        cv::Mat gray, diff, mask;
                        cv::cvtColor(f, gray, cv::COLOR_BGR2GRAY);
                        gray.convertTo(gray, CV_32F);
                        cv::absdiff(gray, mean, diff);
                        cv::compare(diff, limit, mask, cv::CMP_LE);
                        cv::accumulate(f, sum, mask);
                        cv::accumulate(cv::Mat::ones(size, CV_32F), count, mask);
                    }
                    if (!tick()) return env->NewStringUTF("Stopped");
                }
                cv::Mat counts3;
                cv::Mat channels[] = {count, count, count};
                cv::merge(channels, 3, counts3);
                cv::Mat safe = cv::max(counts3, 1.0);
                cv::Mat cleaned;
                cv::divide(sum, safe, cleaned);
                cleaned.convertTo(result, CV_8UC3);
                // A pixel no frame kept: the plain mean.
                cv::Mat none;
                cv::compare(count, 0.5, none, cv::CMP_LT);
                fallback.copyTo(result, none);
            }
        }
        if (used < 2) return env->NewStringUTF("Fewer than 2 frames could be used (they didn't line up)");
        std::vector<int> params = {cv::IMWRITE_JPEG_QUALITY, std::clamp(int(quality), 50, 100)};
        if (!cv::imwrite(out, result, params)) return env->NewStringUTF("Can't write the photo");
        std::string summary = "OK|" + std::to_string(used) + " of " + std::to_string(paths.size()) + " frames";
        if (align) summary += ", " + std::to_string(aligned) + (tripod ? " shifted" : " aligned");
        STACK_LOG("STACK mode=%d %s skipped=%d", int(mode), summary.c_str(), skipped);
        return env->NewStringUTF(summary.c_str());
    } catch (const cv::Exception& e) {
        STACK_LOG("STACK_FAIL %s", e.what());
        return env->NewStringUTF((std::string("Stack failed: ") + e.what()).c_str());
    } catch (const std::exception& e) {
        return env->NewStringUTF((std::string("Stack failed: ") + e.what()).c_str());
    }
}

// Video export (Dec 13): each frame's tripod shift onto the middle frame, measured at full size like the stack (the
// first version read half-size grays: on the user's 15:53 run a thin strip of land gave 5 usable patches and the
// drifting frames at the end failed, so nothing was steadied). A frame that still can't be measured takes the shift
// between its measured neighbours (a tripod's drift is smooth), not zero. Returns [width, height, dx0, dy0, ...] in
// full-size pixels, or an empty array when the scene has too few still patches. progress false = stop (empty).
extern "C" JNIEXPORT jfloatArray JNICALL Java_com_rawr_camera_burst_FrameStackNative_shifts(
    JNIEnv* env, jobject, jobjectArray jpaths, jobject progress) {
    std::vector<std::string> paths;
    const jsize n = env->GetArrayLength(jpaths);
    for (jsize i = 0; i < n; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(jpaths, i));
        paths.push_back(jstr(env, s));
        env->DeleteLocalRef(s);
    }
    jmethodID onProgress = nullptr;
    if (progress) {
        jclass cls = env->GetObjectClass(progress);
        onProgress = env->GetMethodID(cls, "onProgress", "(II)Z");
        env->DeleteLocalRef(cls);
    }
    auto empty = [&]() { return env->NewFloatArray(0); };
    if (paths.size() < 2) return empty();
    try {
        auto read = [&](size_t i) {
            cv::Mat g = cv::imread(paths[i], cv::IMREAD_GRAYSCALE);
            return g.empty() ? cv::Mat() : ShiftAligner::gray32(g);
        };
        const size_t mid = paths.size() / 2;
        const cv::Mat ref = read(mid);
        if (ref.empty()) return empty();
        std::vector<cv::Mat> probes;
        for (size_t i : {size_t(0), paths.size() - 1}) {
            cv::Mat g = read(i);
            if (!g.empty() && g.size() == ref.size()) probes.push_back(g);
        }
        ShiftAligner shifter;
        if (!shifter.reference(ref, probes)) {
            STACK_LOG("STACK_VIDEO_SHIFTS none: too few still patches");
            return empty();
        }
        const size_t count = paths.size();
        int measured = 0, filled = 0;
        const auto shift = tripodShifts(paths, mid, shifter, [&](int done, int total) {
            return !onProgress || env->CallBooleanMethod(progress, onProgress, done, total) == JNI_TRUE;
        }, &measured, &filled);
        if (shift.size() != count) return empty();
        std::vector<float> out = {float(ref.cols), float(ref.rows)};
        for (const auto& d : shift) {
            out.push_back(float(d.x));
            out.push_back(float(d.y));
        }
        STACK_LOG("STACK_VIDEO_SHIFTS %d of %d frames measured, %d filled", measured, int(count) - 1, filled);
        jfloatArray arr = env->NewFloatArray(jsize(out.size()));
        env->SetFloatArrayRegion(arr, 0, jsize(out.size()), out.data());
        return arr;
    } catch (const cv::Exception& e) {
        STACK_LOG("STACK_VIDEO_SHIFTS_FAIL %s", e.what());
        return empty();
    }
}
