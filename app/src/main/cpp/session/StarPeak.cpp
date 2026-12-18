#include "session/StarPeak.h"

#include <algorithm>
#include <cmath>

namespace rawrcam::starpeak {
namespace {

float medianOf(std::vector<float>& v) {
    if (v.empty()) return 0.0f;
    const auto mid = v.begin() + std::ptrdiff_t(v.size() / 2);
    std::nth_element(v.begin(), mid, v.end());
    return *mid;
}

struct Detection {
    float x = 0, y = 0;  // box-plane coordinates (box (i, j) covers crop pixels i..i+1, j..j+1)
    float hfr = 0, s = 0, flux = 0, snr = 0;
    bool saturated = false;
};

}  // namespace

void StarPeakTracker::reset() {
    tracks_.clear();
    stars_.clear();
    nextId_ = 1;
    measurements_ = 0;
    detected_ = 0;
    fit_ = {};
}

void StarPeakTracker::lensMoved() {
    for (auto& t : tracks_) t.fresh = true;
}

void StarPeakTracker::measure(const float* cfa, int w, int h, float clip, float focusD) {
    stars_.clear();
    detected_ = 0;
    const int R = p_.aperture;
    const int edge = R + 6;  // room for the aperture and the background ring
    if (!cfa || w < 2 * edge + 8 || h < 2 * edge + 8) return;
    ++measurements_;
    // 2x2 box sum: every box holds one of each CFA colour, so there is no colour pattern and no half-size sampling.
    const int bw = w - 1, bh = h - 1;
    box_.resize(std::size_t(bw) * std::size_t(bh));
    for (int y = 0; y < bh; ++y) {
        const float* r0 = cfa + std::size_t(y) * std::size_t(w);
        const float* r1 = r0 + w;
        float* out = box_.data() + std::size_t(y) * std::size_t(bw);
        for (int x = 0; x < bw; ++x) out[x] = r0[x] + r0[x + 1] + r1[x] + r1[x + 1];
    }
    auto at = [&](int x, int y) { return box_[std::size_t(y) * std::size_t(bw) + std::size_t(x)]; };

    // Background and noise of the crop (sky): median and MAD, sampled on a grid (stars are few).
    {
        std::vector<float> s;
        s.reserve(std::size_t(bw / 3 + 1) * std::size_t(bh / 3 + 1));
        for (int y = 0; y < bh; y += 3)
            for (int x = 0; x < bw; x += 3) s.push_back(at(x, y));
        background_ = medianOf(s);
        for (auto& v : s) v = std::fabs(v - background_);
        noise_ = std::max(1.4826f * medianOf(s), 1e-3f);
    }

    // Candidates: local maxima (5x5) well over the background, brightest first.
    std::vector<std::pair<float, int>> peaks;
    const float threshold = background_ + p_.detectSigma * noise_;
    for (int y = edge; y < bh - edge; ++y) {
        for (int x = edge; x < bw - edge; ++x) {
            const float v = at(x, y);
            if (v <= threshold) continue;
            bool isMax = true;
            for (int dy = -2; dy <= 2 && isMax; ++dy)
                for (int dx = -2; dx <= 2; ++dx) {
                    if (!dx && !dy) continue;
                    const float n = at(x + dx, y + dy);
                    // Ties go to the first (upper-left) pixel, so a flat top gives one peak.
                    if (n > v || (n == v && (dy < 0 || (dy == 0 && dx < 0)))) {
                        isMax = false;
                        break;
                    }
                }
            if (isMax) peaks.emplace_back(v, y * bw + x);
        }
    }
    std::sort(peaks.begin(), peaks.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
    if (peaks.size() > 96) peaks.resize(96);

    std::vector<Detection> found;
    std::vector<float> ring;
    for (const auto& [value, index] : peaks) {
        if (int(found.size()) >= p_.maxStars) break;
        const int px = index % bw, py = index / bw;
        // A brighter star close by: its light would mix into this one's aperture.
        bool crowded = false;
        for (const auto& f : found) {
            const float dx = f.x - float(px), dy = f.y - float(py);
            if (dx * dx + dy * dy < float((R + 2) * (R + 2))) {
                crowded = true;
                break;
            }
        }
        if (crowded) continue;
        // Local background: median of the ring R+2 .. R+5.
        ring.clear();
        const int r0 = R + 2, r1 = R + 5;
        for (int dy = -r1; dy <= r1; ++dy)
            for (int dx = -r1; dx <= r1; ++dx) {
                const int d2 = dx * dx + dy * dy;
                if (d2 >= r0 * r0 && d2 <= r1 * r1) ring.push_back(at(px + dx, py + dy));
            }
        const float bg = medianOf(ring);
        // Centre: flux-weighted over radius 4, twice (the second around the first).
        float cx = float(px), cy = float(py);
        for (int it = 0; it < 2; ++it) {
            double sx = 0, sy = 0, s = 0;
            const int ix = int(std::lround(cx)), iy = int(std::lround(cy));
            for (int dy = -4; dy <= 4; ++dy)
                for (int dx = -4; dx <= 4; ++dx) {
                    if (dx * dx + dy * dy > 16) continue;
                    const float f = at(ix + dx, iy + dy) - bg;
                    if (f <= 0) continue;
                    sx += double(f) * (ix + dx);
                    sy += double(f) * (iy + dy);
                    s += f;
                }
            if (s <= 0) break;
            cx = float(sx / s);
            cy = float(sy / s);
        }
        if (std::fabs(cx - float(px)) > 3.0f || std::fabs(cy - float(py)) > 3.0f) continue;
        // Over the aperture: flux, sum of squares (S), and the half-flux radius of the light above the background.
        const int ix = int(std::lround(cx)), iy = int(std::lround(cy));
        double flux = 0, squares = 0, fr = 0, fp = 0;
        int n = 0;
        for (int dy = -R; dy <= R; ++dy)
            for (int dx = -R; dx <= R; ++dx) {
                const float ex = float(ix + dx) - cx, ey = float(iy + dy) - cy;
                const float r = std::sqrt(ex * ex + ey * ey);
                if (r > float(R)) continue;
                const double f = double(at(ix + dx, iy + dy)) - double(bg);
                flux += f;
                squares += f * f;
                ++n;
                if (f > 0) {
                    fr += f * r;
                    fp += f;
                }
            }
        // The noise's share of the squares: n x the box plane's noise squared.
        const double signal = squares - double(n) * double(noise_) * double(noise_);
        if (flux <= 0 || fp <= 0 || signal <= 0) continue;
        Detection d;
        d.x = cx;
        d.y = cy;
        d.hfr = float(fr / fp);
        d.s = float(signal / (flux * flux));
        d.flux = float(flux);
        // The box sum counts each raw pixel four times: the aperture sum's noise is 2 x the box noise x sqrt(n).
        d.snr = float(flux / (2.0 * double(noise_) * std::sqrt(double(n))));
        // Saturated: a raw pixel of the core at the clip.
        if (clip > 0) {
            for (int dy = -1; dy <= 2 && !d.saturated; ++dy)
                for (int dx = -1; dx <= 2; ++dx) {
                    const int x = ix + dx, y = iy + dy;
                    if (x < 0 || y < 0 || x >= w || y >= h) continue;
                    if (cfa[std::size_t(y) * std::size_t(w) + std::size_t(x)] >= .92f * clip) {
                        d.saturated = true;
                        break;
                    }
                }
        }
        found.push_back(d);
    }
    detected_ = int(found.size());

    // Follow the stars: each detection, brightest first, takes the nearest unclaimed star within matchPx.
    std::sort(found.begin(), found.end(), [](const Detection& a, const Detection& b) { return a.flux > b.flux; });
    std::vector<bool> claimed(tracks_.size(), false);
    for (const auto& d : found) {
        const float x = d.x + .5f, y = d.y + .5f;  // box (i, j) is centred between crop pixels i and i+1
        int match = -1;
        float bestD2 = p_.matchPx * p_.matchPx;
        for (std::size_t i = 0; i < tracks_.size(); ++i) {
            if (claimed[i]) continue;
            const float dx = tracks_[i].r.x - x, dy = tracks_[i].r.y - y;
            const float d2 = dx * dx + dy * dy;
            if (d2 < bestD2) {
                bestD2 = d2;
                match = int(i);
            }
        }
        if (match < 0) {
            Track t;
            t.r.id = nextId_++;
            tracks_.push_back(t);
            claimed.push_back(true);
            match = int(tracks_.size()) - 1;
        }
        claimed[std::size_t(match)] = true;
        auto& t = tracks_[std::size_t(match)];
        auto& r = t.r;
        t.missed = 0;
        r.s = t.fresh ? d.s : r.s + p_.smoothing * (d.s - r.s);
        t.fresh = false;
        r.x = x;
        r.y = y;
        r.hfr = d.hfr;
        r.snr = d.snr;
        r.saturated = d.saturated;
        const bool hot = d.hfr < p_.hotHfr;
        r.ring = d.snr >= p_.ringSnr && !hot;
        if (r.ring) {
            if (r.best <= 0 || r.s > r.best) r.best = r.s;
            if (r.worst <= 0 || r.s < r.worst) r.worst = r.s;
        }
        if (r.best > 0 && r.worst > 0 && r.worst * kComparedRatio <= r.best) r.compared = true;
        r.quality = r.best > 0 ? std::clamp(r.s / r.best, 0.0f, 1.0f) : 0.0f;
        // A fit point: this reading (not the running value, which may mix lens positions), weighted by its noise
        // (the area's relative noise is about 2.2 / SNR).
        if (r.ring && std::isfinite(focusD) && d.s > 0) {
            const float area = 1.0f / d.s;
            const float rel = 2.2f / std::max(d.snr, 1.0f);
            t.points.push_back({focusD, area, 1.0f / (area * rel * area * rel)});
            if (t.points.size() > 80) t.points.erase(t.points.begin());
        }
    }
    // Unseen stars: kept a while (far out of focus a star fades out and comes back), then forgotten.
    for (std::size_t i = 0; i < tracks_.size(); ++i) {
        if (claimed[i]) continue;
        ++tracks_[i].missed;
        tracks_[i].fresh = true;
        tracks_[i].r.ring = false;
    }
    tracks_.erase(std::remove_if(tracks_.begin(), tracks_.end(), [&](const Track& t) { return t.missed > p_.dropAfter; }),
                  tracks_.end());
    refit();
    for (auto& t : tracks_) {
        if (t.missed != 0) continue;
        auto r = t.r;
        if (fit_.valid && std::isfinite(focusD)) {
            const float off = std::fabs(focusD - fit_.d0);
            r.colour = std::clamp(1.0f - (off - p_.greenD) / (p_.redD - p_.greenD), 0.0f, 1.0f);
        } else {
            // No fit yet: as sharp as it has been (green at 0.9 of its best, red at 0.75).
            r.colour = std::clamp((r.quality - .75f) / .15f, 0.0f, 1.0f);
        }
        stars_.push_back(r);
    }
}

void StarPeakTracker::refit() {
    // Shared b and D0, an intercept per star: A = c_i + b D^2 - 2 b D0 D. Taking each star's weighted means off leaves
    // two shared unknowns (b, e = -2 b D0): weighted least squares on the centred values.
    double sxx = 0, sxy = 0, syy = 0, sxa = 0, sya = 0, saa = 0, wsum = 0;
    int points = 0, stars = 0;
    float minD = 1e9f, maxD = -1e9f;
    for (const auto& t : tracks_) {
        if (t.points.size() < 3) continue;
        double w = 0, md = 0, md2 = 0, ma = 0;
        for (const auto& p : t.points) {
            w += p.weight;
            md += p.weight * p.d;
            md2 += p.weight * double(p.d) * p.d;
            ma += p.weight * p.area;
        }
        if (w <= 0) continue;
        md /= w;
        md2 /= w;
        ma /= w;
        double spread = 0;
        for (const auto& p : t.points) spread = std::max(spread, std::fabs(p.d - md));
        if (spread < 0.02) continue;  // one lens position: nothing about the curve
        ++stars;
        for (const auto& p : t.points) {
            const double x = double(p.d) * p.d - md2, y = p.d - md, a = p.area - ma;
            sxx += p.weight * x * x;
            sxy += p.weight * x * y;
            syy += p.weight * y * y;
            sxa += p.weight * x * a;
            sya += p.weight * y * a;
            saa += p.weight * a * a;
            wsum += p.weight;
            ++points;
            minD = std::min(minD, p.d);
            maxD = std::max(maxD, p.d);
        }
    }
    FocusFit f;
    f.points = points;
    f.stars = stars;
    f.minD = minD;
    f.maxD = maxD;
    const double det = sxx * syy - sxy * sxy;
    if (points >= 6 && det > 0) {
        const double b = (sxa * syy - sya * sxy) / det;
        const double e = (sya * sxx - sxa * sxy) / det;
        if (b > 0) {
            const double d0 = -e / (2 * b);
            // Residual variance (chi^2 per degree of freedom: the weights are only relative) and the parameter
            // covariance; d0's error from both by propagation.
            const double rss = std::max(0.0, saa - b * sxa - e * sya);
            const int dof = std::max(1, points - 2 - stars);
            const double s2 = rss / dof;
            const double vb = s2 * syy / det, ve = s2 * sxx / det, cbe = -s2 * sxy / det;
            const double gb = e / (2 * b * b), ge = -1 / (2 * b);  // d d0 / d b, d d0 / d e
            const double var = gb * gb * vb + ge * ge * ve + 2 * gb * ge * cbe;
            f.d0 = float(d0);
            f.b = float(b);
            f.errD = float(std::sqrt(std::max(0.0, var)));
            // The stars' own area at their sharpest (weighted mean of A - b (D - D0)^2): the readings must reach
            // clearly softer than that on both sides of D0 (by 8%), or the peak is an extrapolation and the error
            // estimate is too hopeful (host test: a one-sided sweep fitted 0.1 D off with a 0.012 D "error").
            double aw = 0, asum = 0;
            for (const auto& t : tracks_)
                for (const auto& p : t.points) {
                    const double off = double(p.d) - d0;
                    asum += p.weight * (p.area - b * off * off);
                    aw += p.weight;
                }
            const double sharpArea = aw > 0 ? asum / aw : 0;
            const double riseLo = b * (d0 - minD) * (d0 - minD), riseHi = b * (maxD - d0) * (maxD - d0);
            const bool bothSides = sharpArea > 0 && riseLo >= .08 * sharpArea && riseHi >= .08 * sharpArea &&
                                   minD < d0 - p_.greenD && maxD > d0 + p_.greenD;
            f.valid = f.errD <= p_.fitMaxErrD && bothSides;
        }
    }
    fit_ = f;
}

}  // namespace rawrcam::starpeak
