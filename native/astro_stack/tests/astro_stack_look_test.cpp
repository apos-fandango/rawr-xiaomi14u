// Astro look (Dec 7): a sky with an orange light-pollution dome rising towards the horizon and a side gradient, stars,
// and a fixed ground. Checks the JPEG's CFA (Result::lookCfa): the sky flat, neutral after white balance and at the
// asked level; the stars' own light kept; the ground and the DNG's CFA untouched.
#include <cmath>
#include <cstdio>
#include <random>
#include <vector>

#include "rawr/astro_stack/AstroStack.h"
#include "../src/Look.h"

using namespace rawr::astro_stack;

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "PASS" : "FAIL", what);
    if (!ok) ++failures;
}

constexpr std::uint32_t W = 1024, H = 768, N = 6, kGroundY = 600;
constexpr float kBlack = 64, kNoise = 3.0f;
double kRotDegPerFrame = 0.08;
constexpr double kPx = 300, kPy = -2000;
// RGGB at 2x2 positions 0..3; white balance gains as Camera2 gives them (G = 1).
constexpr float kWb[4] = {2.0f, 1.0f, 1.0f, 1.7f};

// Sky background (above black) at CFA (x, y) for 2x2 position p: a neutral airglow plus an orange dome low in the
// frame and brighter to the right (sodium / LED skyglow: strong red, weaker blue).
double skyBg(double x, double y, int p) {
    const double t = y / kGroundY, s = x / W;
    const double neutral = 20.0;                                     // grey after white balance
    const double dome = 60.0 * t * t * (0.6 + 0.8 * s);              // light pollution
    const double colour[4] = {1.2, 1.0, 1.0, 0.35};                  // per position, before white balance
    return neutral / kWb[p] + dome * colour[p];
}
double groundTexture(double x, double y) {
    return 70.0 + 30.0 * std::sin(x * 0.19) * std::cos(y * 0.23) + 12.0 * ((int(x / 11) + int(y / 5)) % 2);
}
struct StarT {
    double x, y, amp;
};

std::vector<std::uint16_t> makeFrame(std::uint32_t i, const std::vector<StarT>& stars, std::mt19937& rng) {
    std::normal_distribution<float> nd(0.0f, kNoise);
    std::vector<float> img(std::size_t(W) * H);
    for (std::uint32_t y = 0; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x)
            img[std::size_t(y) * W + x] =
                y >= kGroundY ? float(groundTexture(x, y)) : float(skyBg(x, y, int((y & 1) * 2 + (x & 1))));
    const double th = (double(i) - double(N / 2)) * kRotDegPerFrame * 3.14159265358979323846 / 180.0;
    const double c = std::cos(th), s = std::sin(th);
    for (const auto& st : stars) {
        const double x = kPx + c * (st.x - kPx) - s * (st.y - kPy), y = kPy + s * (st.x - kPx) + c * (st.y - kPy);
        for (int dy = -4; dy <= 4; ++dy)
            for (int dx = -4; dx <= 4; ++dx) {
                const int xx = int(std::floor(x)) + dx, yy = int(std::floor(y)) + dy;
                if (xx < 0 || yy < 0 || xx >= int(W) || yy >= int(kGroundY)) continue;
                const double r2 = (xx - x) * (xx - x) + (yy - y) * (yy - y);
                img[std::size_t(yy) * W + std::size_t(xx)] += float(st.amp * std::exp(-r2 / (2 * 1.4 * 1.4)));
            }
    }
    std::vector<std::uint16_t> out(img.size());
    for (std::size_t p = 0; p < img.size(); ++p)
        out[p] = std::uint16_t(std::clamp<long>(std::lround(img[p] + kBlack + nd(rng)), 0, 1023));
    return out;
}

// Median background of one 2x2 position over a box (stars are few: the median ignores them).
double boxMedian(const std::vector<std::uint16_t>& cfa, std::uint32_t x0, std::uint32_t y0, std::uint32_t size, int p) {
    std::vector<float> v;
    for (std::uint32_t y = y0 + std::uint32_t(p >> 1); y < y0 + size; y += 2)
        for (std::uint32_t x = x0 + std::uint32_t(p & 1); x < x0 + size; x += 2) v.push_back(float(cfa[std::size_t(y) * W + x]) - kBlack);
    std::nth_element(v.begin(), v.begin() + std::ptrdiff_t(v.size() / 2), v.end());
    return v[v.size() / 2];
}
}  // namespace

int main() {
    std::mt19937 rng(5);
    std::uniform_real_distribution<double> ux(10, W - 10), uy(10, kGroundY - 30), ua(80, 500);
    std::vector<StarT> stars(300);
    for (auto& s : stars) s = {ux(rng), uy(rng), ua(rng)};
    std::vector<std::vector<std::uint16_t>> frames;
    for (std::uint32_t i = 0; i < N; ++i) frames.push_back(makeFrame(i, stars, rng));

    Config cfg;
    cfg.width = W;
    cfg.height = H;
    for (auto& b : cfg.black) b = kBlack;
    cfg.white = 1023;
    cfg.reference = N / 2;
    cfg.look = true;
    cfg.lookSkyLevel = 0.5f;
    for (int p = 0; p < 4; ++p) cfg.wbGains[p] = kWb[p];
    const auto res = stack(cfg, N, [&](std::uint32_t i, std::uint32_t y0, std::uint32_t rows, std::uint16_t* dst) {
        std::copy(frames[i].begin() + std::ptrdiff_t(y0) * W, frames[i].begin() + std::ptrdiff_t(y0 + rows) * W, dst);
    }, [](const std::string& s) {
        if (s.rfind("ASTRO_ALIGN", 0) != 0) std::printf("  %s\n", s.c_str());
    });
    check(!res.lookCfa.empty() && res.lookDegree >= 2, "look applied with a degree 2+ background");
    if (res.lookCfa.empty()) return 1;

    // Sky boxes (well inside the sky): background level per position, before and after.
    constexpr std::uint32_t B = 64;
    double gMin = 1e9, gMax = -1e9, gSum = 0, rSum = 0, bSum = 0, g0Sum = 0;
    int n = 0;
    for (std::uint32_t y0 = 32; y0 + B < kGroundY - 64; y0 += B)
        for (std::uint32_t x0 = 32; x0 + B < W - 32; x0 += B) {
            const double g = 0.5 * (boxMedian(res.lookCfa, x0, y0, B, 1) + boxMedian(res.lookCfa, x0, y0, B, 2));
            gMin = std::min(gMin, g);
            gMax = std::max(gMax, g);
            gSum += g;
            rSum += boxMedian(res.lookCfa, x0, y0, B, 0);
            bSum += boxMedian(res.lookCfa, x0, y0, B, 3);
            g0Sum += 0.5 * (boxMedian(res.cfa, x0, y0, B, 1) + boxMedian(res.cfa, x0, y0, B, 2));
            ++n;
        }
    const double g = gSum / n, r = rSum / n * kWb[0], b = bSum / n * kWb[3], g0 = g0Sum / n;
    std::printf("  sky after: green %.1f (before %.1f), spread %.1f..%.1f; white balanced R %.1f G %.1f B %.1f\n", g, g0,
                gMin, gMax, r, g, b);
    check((gMax - gMin) / g < 0.12, "sky flat (light pollution removed)");
    check(std::fabs(r / g - 1) < 0.08 && std::fabs(b / g - 1) < 0.08, "sky neutral after white balance");
    check(std::fabs(g / (0.5 * g0) - 1) < 0.15, "sky at half its former median level");

    // Stars: their light above the local background is the same in the look and the linear stack.
    double ratio = 0;
    int sn = 0;
    for (const auto& st : stars) {
        if (st.amp < 200 || st.y > kGroundY - 40 || st.x < 40 || st.x > W - 40 || st.y < 40) continue;
        const int x = int(std::lround(st.x)), y = int(std::lround(st.y));
        double a = 0, l = 0;
        for (int dy = -1; dy <= 1; ++dy)
            for (int dx = -1; dx <= 1; ++dx) {
                const std::size_t q = std::size_t(y + dy) * W + std::size_t(x + dx);
                const int p = int(((y + dy) & 1) * 2 + ((x + dx) & 1));
                const double bg0 = boxMedian(res.cfa, std::uint32_t(x - 16) & ~1u, std::uint32_t(y - 16) & ~1u, 32, p);
                const double bg1 = boxMedian(res.lookCfa, std::uint32_t(x - 16) & ~1u, std::uint32_t(y - 16) & ~1u, 32, p);
                a += double(res.cfa[q]) - kBlack - bg0;
                l += double(res.lookCfa[q]) - kBlack - bg1;
            }
        ratio += l / a;
        ++sn;
    }
    ratio /= sn;
    std::printf("  star light kept: %.3f over %d stars\n", ratio, sn);
    check(std::fabs(ratio - 1) < 0.05, "stars keep their light (and colour)");

    // Ground: untouched.
    double gd = 0;
    std::size_t gn = 0;
    for (std::uint32_t y = kGroundY + 30; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x) {
            gd += std::fabs(double(res.lookCfa[std::size_t(y) * W + x]) - double(res.cfa[std::size_t(y) * W + x]));
            ++gn;
        }
    std::printf("  ground change %.3f codes\n", gd / double(gn));
    check(gd / double(gn) < 0.5, "ground untouched");

    // Islands (Dec 8): a big sky region plus small "sky" islands (lamps in the water): only the big one stays.
    {
        const std::uint32_t w2 = 200, h2 = 150;
        std::vector<float> m(std::size_t(w2) * h2, 0.0f);
        for (std::uint32_t y = 0; y < 60; ++y)
            for (std::uint32_t x = 0; x < w2; ++x) m[std::size_t(y) * w2 + x] = 1.0f;
        for (std::uint32_t y = 100; y < 110; ++y)
            for (std::uint32_t x = 50; x < 62; ++x) m[std::size_t(y) * w2 + x] = 0.9f;
        std::uint32_t dropped = 0;
        const auto kept = rawr::astro_stack::detail::largeSkyRegions(m, w2, h2, dropped);
        check(dropped == 1 && kept[std::size_t(105) * w2 + 55] == 0.0f && kept[std::size_t(30) * w2 + 100] == 1.0f,
              "small sky islands dropped, the sky kept");
    }

    // No sky motion (Dec 8: a cloudy night, the "stars" are lamps): no look.
    kRotDegPerFrame = 0.0;
    frames.clear();
    for (std::uint32_t i = 0; i < N; ++i) frames.push_back(makeFrame(i, stars, rng));
    const auto still = stack(cfg, N, [&](std::uint32_t i, std::uint32_t y0, std::uint32_t rows, std::uint16_t* dst) {
        std::copy(frames[i].begin() + std::ptrdiff_t(y0) * W, frames[i].begin() + std::ptrdiff_t(y0 + rows) * W, dst);
    }, [](const std::string& s) {
        if (s.rfind("ASTRO_LOOK", 0) == 0 || s.rfind("ASTRO_LENS", 0) == 0) std::printf("  %s\n", s.c_str());
    });
    check(still.lookCfa.empty() && still.distortionK1 == 0.0f, "no sky motion: no look, no lens estimate");

    std::printf("%s (%d failures)\n", failures ? "FAILED" : "OK", failures);
    return failures ? 1 : 0;
}
