#pragma once
// Astro look for the JPEG (Dec 7): light-pollution removal and a dark neutral sky, on a copy of the stacked CFA.
//
// Siril's background extraction, on the CFA: the sky (the stacker's mask) is cut into boxes per colour plane; each
// box's background is a star-rejected median; a low-order polynomial surface is fitted to the boxes (robustly: boxes
// far off the fit, a bright nebula or a lit cloud, are dropped and the fit redone), and the sky gets
//   v - mask * (background(x, y) - pedestal)
// with the same pedestal in every colour after white balance. Stars sit on top of the background and keep their light
// and colour; the ground (mask 0) is untouched.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "Geometry.h"

namespace rawr::astro_stack::detail {

// Polynomial terms x^i y^j, i + j <= degree, on coordinates in [-1, 1].
inline int polyTerms(int degree) { return (degree + 1) * (degree + 2) / 2; }
inline void polyRow(double u, double v, int degree, double* row) {
    int k = 0;
    for (int d = 0; d <= degree; ++d)
        for (int j = 0; j <= d; ++j) row[k++] = std::pow(u, d - j) * std::pow(v, j);
}

struct BoxSample {
    double u, v;   // box centre in [-1, 1]
    double value;  // background, black subtracted
};

inline bool fitPoly(const std::vector<BoxSample>& s, const std::vector<std::uint8_t>& use, int degree,
                    std::vector<double>& coef) {
    const int n = polyTerms(degree);
    std::vector<double> AtA(std::size_t(n * n), 0.0), Atb(std::size_t(n), 0.0);
    double row[15];
    std::size_t used = 0;
    for (std::size_t k = 0; k < s.size(); ++k) {
        if (!use[k]) continue;
        polyRow(s[k].u, s[k].v, degree, row);
        for (int i = 0; i < n; ++i) {
            Atb[std::size_t(i)] += row[i] * s[k].value;
            for (int j = 0; j < n; ++j) AtA[std::size_t(i * n + j)] += row[i] * row[j];
        }
        ++used;
    }
    if (used < std::size_t(n) * 3) return false;
    for (int i = 0; i < n; ++i) AtA[std::size_t(i * n + i)] += 1e-9;  // keeps a sky in one corner solvable
    return solveLinear(AtA, Atb, n, coef);
}

inline double evalPoly(const std::vector<double>& coef, int degree, double u, double v) {
    double row[15];
    polyRow(u, v, degree, row);
    double s = 0;
    for (int i = 0; i < polyTerms(degree); ++i) s += coef[std::size_t(i)] * row[i];
    return s;
}

// Star-rejected median of a box (iterative clip of bright outliers, Siril's sample rejection).
inline double boxBackground(std::vector<float>& v) {
    if (v.empty()) return 0;
    for (int pass = 0; pass < 3; ++pass) {
        auto mid = v.begin() + std::ptrdiff_t(v.size() / 2);
        std::nth_element(v.begin(), mid, v.end());
        const float med = *mid;
        std::vector<float> dev(v.size());
        for (std::size_t i = 0; i < v.size(); ++i) dev[i] = std::fabs(v[i] - med);
        auto dm = dev.begin() + std::ptrdiff_t(dev.size() / 2);
        std::nth_element(dev.begin(), dm, dev.end());
        const float sigma = std::max(1.4826f * *dm, 1e-3f);
        std::vector<float> kept;
        kept.reserve(v.size());
        for (float x : v)
            if (x - med < 2.5f * sigma && med - x < 4.0f * sigma) kept.push_back(x);
        if (kept.size() < v.size() / 4 || kept.size() == v.size()) break;
        v.swap(kept);
    }
    auto mid = v.begin() + std::ptrdiff_t(v.size() / 2);
    std::nth_element(v.begin(), mid, v.end());
    return *mid;
}

// The sky mask's large regions only: connected regions of mask >= 0.5 at least 2% of the frame and 20% of the
// largest, grown by a few pixels so their soft edges stay; the rest of the mask is zeroed. (W2 x H2, binned.)
inline std::vector<float> largeSkyRegions(const std::vector<float>& mask, std::uint32_t W2, std::uint32_t H2,
                                          std::uint32_t& dropped) {
    const std::size_t n = std::size_t(W2) * H2;
    std::vector<std::int32_t> label(n, -1);
    std::vector<std::size_t> sizes;
    std::vector<std::size_t> stack;
    for (std::size_t s = 0; s < n; ++s) {
        if (label[s] >= 0 || mask[s] < 0.5f) continue;
        const std::int32_t id = std::int32_t(sizes.size());
        std::size_t count = 0;
        stack.push_back(s);
        label[s] = id;
        while (!stack.empty()) {
            const std::size_t q = stack.back();
            stack.pop_back();
            ++count;
            const std::uint32_t x = std::uint32_t(q % W2), y = std::uint32_t(q / W2);
            const std::size_t nb[4] = {x > 0 ? q - 1 : q, x + 1 < W2 ? q + 1 : q, y > 0 ? q - W2 : q, y + 1 < H2 ? q + W2 : q};
            for (std::size_t r : nb)
                if (label[r] < 0 && mask[r] >= 0.5f) {
                    label[r] = id;
                    stack.push_back(r);
                }
        }
        sizes.push_back(count);
    }
    dropped = 0;
    std::vector<std::uint8_t> keepId(sizes.size(), 0);
    const std::size_t largest = sizes.empty() ? 0 : *std::max_element(sizes.begin(), sizes.end());
    for (std::size_t i = 0; i < sizes.size(); ++i) {
        keepId[i] = sizes[i] >= std::max<std::size_t>(n / 50, largest / 5) ? 1 : 0;
        if (!keepId[i]) ++dropped;
    }
    // Kept regions grown by 6 px (separable max), so the mask's soft edge around them survives.
    constexpr int kGrow = 6;
    std::vector<std::uint8_t> keep(n, 0), tmp(n, 0);
    for (std::size_t q = 0; q < n; ++q) keep[q] = label[q] >= 0 && keepId[std::size_t(label[q])];
    for (std::uint32_t y = 0; y < H2; ++y)
        for (std::uint32_t x = 0; x < W2; ++x) {
            std::uint8_t v = 0;
            for (int d = -kGrow; d <= kGrow && !v; ++d) {
                const int xx = int(x) + d;
                if (xx >= 0 && xx < int(W2)) v = keep[std::size_t(y) * W2 + std::size_t(xx)];
            }
            tmp[std::size_t(y) * W2 + x] = v;
        }
    std::vector<float> out(n, 0.0f);
    for (std::uint32_t y = 0; y < H2; ++y)
        for (std::uint32_t x = 0; x < W2; ++x) {
            std::uint8_t v = 0;
            for (int d = -kGrow; d <= kGrow && !v; ++d) {
                const int yy = int(y) + d;
                if (yy >= 0 && yy < int(H2)) v = tmp[std::size_t(yy) * W2 + x];
            }
            if (v) out[std::size_t(y) * W2 + x] = mask[std::size_t(y) * W2 + x];
        }
    return out;
}

struct LookReport {
    std::uint32_t boxes = 0;
    int degree = -1;
    float gradient = 0;
    float pedestal = 0;  // green, codes above black
};

// cfa: W x H output codes; black: per 2x2 position in the same codes; mask: (W/2) x (H/2), 1 = sky.
inline LookReport skyLook(std::vector<std::uint16_t>& cfa, std::uint32_t W, std::uint32_t H, const float black[4],
                          const float wb[4], const std::vector<float>& mask, float skyLevel) {
    LookReport rep;
    const std::uint32_t W2 = W / 2, H2 = H / 2;
    constexpr std::uint32_t kBox = 48;  // plane pixels (96 CFA)
    const std::uint32_t bw = std::max(1u, W2 / kBox), bh = std::max(1u, H2 / kBox);
    // Boxes inside the sky, per colour plane.
    std::vector<BoxSample> samples[4];
    std::vector<float> vals;
    for (std::uint32_t by = 0; by < bh; ++by)
        for (std::uint32_t bx = 0; bx < bw; ++bx) {
            const std::uint32_t x0 = bx * W2 / bw, x1 = (bx + 1) * W2 / bw, y0 = by * H2 / bh, y1 = (by + 1) * H2 / bh;
            double m = 0;
            for (std::uint32_t y = y0; y < y1; ++y)
                for (std::uint32_t x = x0; x < x1; ++x) m += mask[std::size_t(y) * W2 + x];
            if (m < 0.97 * double((x1 - x0) * (y1 - y0))) continue;
            const double u = (0.5 * (x0 + x1) / W2) * 2.0 - 1.0, v = (0.5 * (y0 + y1) / H2) * 2.0 - 1.0;
            for (int p = 0; p < 4; ++p) {
                const int px = p & 1, py = p >> 1;
                vals.clear();
                for (std::uint32_t y = y0; y < y1; ++y)
                    for (std::uint32_t x = x0; x < x1; ++x)
                        vals.push_back(float(cfa[std::size_t(2 * y + py) * W + 2 * x + px]) - black[p]);
                samples[p].push_back({u, v, boxBackground(vals)});
            }
        }
    rep.boxes = std::uint32_t(samples[0].size());
    if (rep.boxes < 6) return rep;
    // Degree by how much sky there is (Siril's default is 4; a phone frame's sky part carries less).
    const int degree = rep.boxes >= 60 ? 3 : rep.boxes >= 24 ? 2 : 1;
    std::vector<double> coef[4];
    for (int p = 0; p < 4; ++p) {
        std::vector<std::uint8_t> use(samples[p].size(), 1);
        if (!fitPoly(samples[p], use, degree, coef[p])) return rep;
        for (int pass = 0; pass < 2; ++pass) {
            std::vector<double> r(samples[p].size());
            for (std::size_t k = 0; k < r.size(); ++k)
                r[k] = samples[p][k].value - evalPoly(coef[p], degree, samples[p][k].u, samples[p][k].v);
            std::vector<double> a;
            for (std::size_t k = 0; k < r.size(); ++k)
                if (use[k]) a.push_back(std::fabs(r[k]));
            std::nth_element(a.begin(), a.begin() + std::ptrdiff_t(a.size() / 2), a.end());
            const double tol = std::max(3.0 * 1.4826 * a[a.size() / 2], 1e-3);
            for (std::size_t k = 0; k < r.size(); ++k) use[k] = std::fabs(r[k]) <= tol;
            std::vector<double> refit;
            if (!fitPoly(samples[p], use, degree, refit)) break;
            coef[p] = refit;
        }
    }
    rep.degree = degree;
    // Pedestal: the green sky's median level times skyLevel; the other colours at the level that white balance
    // brings to the same grey.
    // Green: the diagonal pair with the smaller gains (G is the reference, 1.0, in Camera2's gains); no gains known:
    // all four.
    const bool known = !(wb[0] == wb[1] && wb[1] == wb[2] && wb[2] == wb[3]);
    const int ga = wb[0] + wb[3] <= wb[1] + wb[2] ? 0 : 1, gb = 3 - ga;
    std::vector<double> g;
    for (std::size_t k = 0; k < samples[0].size(); ++k)
        g.push_back(known ? 0.5 * (samples[ga][k].value + samples[gb][k].value)
                          : 0.25 * (samples[0][k].value + samples[1][k].value + samples[2][k].value + samples[3][k].value));
    auto gs = g;
    std::nth_element(gs.begin(), gs.begin() + std::ptrdiff_t(gs.size() / 2), gs.end());
    const double gMed = std::max(gs[gs.size() / 2], 1e-3);
    rep.gradient = float((*std::max_element(g.begin(), g.end()) - *std::min_element(g.begin(), g.end())) / gMed);
    const double gGain = known ? 0.5 * (wb[ga] + wb[gb]) : double(wb[0]);
    const double greyWb = gMed * double(skyLevel) * gGain;  // the target, after white balance
    rep.pedestal = float(greyWb / gGain);
    double ped[4];
    for (int p = 0; p < 4; ++p) ped[p] = greyWb / std::max(1e-3f, wb[p]);
    for (std::uint32_t y = 0; y < H; ++y) {
        const int py = int(y & 1u);
        const double v = ((double(y >> 1) + 0.5) / H2) * 2.0 - 1.0;
        for (std::uint32_t x = 0; x < W; ++x) {
            const float m = mask[std::size_t(std::min(y / 2, H2 - 1)) * W2 + std::min(x / 2, W2 - 1)];
            if (m <= 0.0f) continue;
            const int p = py * 2 + int(x & 1u);
            const double u = ((double(x >> 1) + 0.5) / W2) * 2.0 - 1.0;
            const double bg = evalPoly(coef[p], degree, u, v);
            const double out = double(cfa[std::size_t(y) * W + x]) - double(m) * (bg - ped[p]);
            cfa[std::size_t(y) * W + x] = std::uint16_t(std::clamp(std::lround(out), 0L, 65535L));
        }
    }
    return rep;
}

}  // namespace rawr::astro_stack::detail
