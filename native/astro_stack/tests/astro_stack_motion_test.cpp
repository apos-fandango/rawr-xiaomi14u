// Motion combines (Dec 10): a tripod scene of N frames (textured static background, a patch of "water" whose
// pixels change every frame, a bright light moving across = a trail, a clipped lamp, a hot pixel, noise).
// Average: the water smoothed (its spread down by about sqrt(N)), the background kept. Lighten: the trail drawn
// continuously at about its own brightness, the background at its average (not lifted by the noise as a plain
// maximum would), the hot pixel gone in both, the clipped lamp at full scale in both.
#include <cmath>
#include <cstdio>
#include <random>
#include <vector>

#include "rawr/astro_stack/AstroStack.h"

using namespace rawr::astro_stack;

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "PASS" : "FAIL", what);
    if (!ok) ++failures;
}
constexpr std::uint32_t W = 512, H = 384, N = 12;
constexpr float kBlack = 64, kWhite = 1023;
constexpr int kTrailY = 300, kLampX = 400, kLampY = 60, kHotX = 101, kHotY = 151;
double background(std::uint32_t x, std::uint32_t y) { return 120 + 40 * std::sin(x * 0.07) * std::cos(y * 0.05); }
bool inWater(std::uint32_t x, std::uint32_t y) { return x >= 40 && x < 200 && y >= 200 && y < 260; }

std::vector<std::vector<std::uint16_t>> frames() {
    std::mt19937 rng(3);
    std::normal_distribution<double> n(0, 1);
    std::uniform_real_distribution<double> u(0, 1);
    std::vector<std::vector<std::uint16_t>> out(N, std::vector<std::uint16_t>(std::size_t(W) * H));
    for (std::uint32_t i = 0; i < N; ++i) {
        // The light moves 30 px per frame along row kTrailY (frames back to back: a continuous streak).
        const double x0 = 30.0 + 30.0 * i, x1 = x0 + 30.0;
        for (std::uint32_t y = 0; y < H; ++y)
            for (std::uint32_t x = 0; x < W; ++x) {
                double v = background(x, y);
                if (inWater(x, y)) v = 100 + 200 * u(rng);                       // changes every frame
                if (std::abs(int(y) - kTrailY) <= 1 && x >= x0 && x < x1) v += 500; // the moving light
                v += n(rng) * std::sqrt(4.0 + v * 0.3);
                if (std::abs(int(x) - kLampX) <= 2 && std::abs(int(y) - kLampY) <= 2) v = 5000;  // clipped lamp
                if (int(x) == kHotX && int(y) == kHotY) v += 300;                  // hot pixel, every frame
                out[i][std::size_t(y) * W + x] = std::uint16_t(std::clamp(kBlack + v, 0.0, double(kWhite)));
            }
    }
    return out;
}

Result run(const std::vector<std::vector<std::uint16_t>>& f, int combine) {
    Config cfg;
    cfg.width = W;
    cfg.height = H;
    for (auto& b : cfg.black) b = kBlack;
    cfg.white = kWhite;
    cfg.outputScale = 1.0f;
    cfg.reference = N / 2;
    cfg.combine = combine;
    return stack(cfg, N, [&](std::uint32_t i, std::uint32_t y0, std::uint32_t rows, std::uint16_t* dst) {
        std::copy(f[i].begin() + std::ptrdiff_t(y0) * W, f[i].begin() + std::ptrdiff_t(y0 + rows) * W, dst);
    }, [](const std::string& s) { std::printf("  %s\n", s.c_str()); });
}
double at(const Result& r, std::uint32_t x, std::uint32_t y) { return double(r.cfa[std::size_t(y) * W + x]) - kBlack; }
double spread(const std::vector<std::uint16_t>& c) {  // std of the water patch
    double s = 0, s2 = 0;
    int n = 0;
    for (std::uint32_t y = 210; y < 250; ++y)
        for (std::uint32_t x = 50; x < 190; ++x) {
            const double v = c[std::size_t(y) * W + x];
            s += v;
            s2 += v * v;
            ++n;
        }
    return std::sqrt(std::max(0.0, s2 / n - (s / n) * (s / n)));
}
double bgError(const Result& r) {  // mean (stack - true background) over a quiet area
    double e = 0;
    int n = 0;
    for (std::uint32_t y = 20; y < 180; y += 3)
        for (std::uint32_t x = 20; x < 360; x += 3) {
            if (std::abs(int(x) - kHotX) < 3 && std::abs(int(y) - kHotY) < 3) continue;
            e += at(r, x, y) - background(x, y);
            ++n;
        }
    return e / n;
}
}  // namespace

int main() {
    const auto f = frames();
    const auto avg = run(f, 1);
    const auto lit = run(f, 2);
    const double s1 = spread(f[0]), sA = spread(avg.cfa), sL = spread(lit.cfa);
    std::printf("  water spread: one frame %.1f, average %.1f, lighten %.1f\n", s1, sA, sL);
    check(sA < s1 / 2.5, "average smooths the water (spread down by about sqrt(N))");
    std::printf("  background error: average %.2f, lighten %.2f\n", bgError(avg), bgError(lit));
    check(std::fabs(bgError(avg)) < 1.5, "average keeps the background level");
    check(std::fabs(bgError(lit)) < 3.0, "lighten keeps the background at its average (not lifted by the noise)");
    // Trail: continuous over x 40..380 at about +500 above the background.
    double tMin = 1e9, tSum = 0;
    int tn = 0;
    for (std::uint32_t x = 40; x < 380; ++x) {
        const double v = at(lit, x, kTrailY) - background(x, kTrailY);
        tMin = std::min(tMin, v);
        tSum += v;
        ++tn;
    }
    std::printf("  trail above background: min %.0f mean %.0f (the light adds 500); average shows %.0f\n", tMin, tSum / tn,
                at(avg, 200, kTrailY) - background(200, kTrailY));
    check(tMin > 380 && tSum / tn < 560, "lighten draws the trail continuously at about its own brightness");
    check(at(avg, 200, kTrailY) - background(200, kTrailY) < 80, "average shows the trail faint (one frame of N)");
    check(std::fabs(at(avg, kHotX, kHotY) - background(kHotX, kHotY)) < 40 &&
              std::fabs(at(lit, kHotX, kHotY) - background(kHotX, kHotY)) < 40,
          "the hot pixel is concealed in both");
    check(at(avg, kLampX, kLampY) >= kWhite - kBlack && at(lit, kLampX, kLampY) >= kWhite - kBlack,
          "the clipped lamp is full scale in both");
    std::printf("%s (%d failures)\n", failures ? "FAILED" : "OK", failures);
    return failures ? 1 : 0;
}
