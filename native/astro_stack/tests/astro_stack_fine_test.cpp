// Finer stars (Dec 30, Config::fineStars): small coloured stars on a turning sky over a still ground, each frame a mosaic.
// Against the sky as it is, the stack from the raw samples must come nearer than the stack before (stars, noise), in
// both mosaic orders; a star blown in one colour is blown in all; the ground doesn't change; few frames stay as before.
#include <algorithm>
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
constexpr std::uint32_t W = 1024, H = 768, kGroundY = 620;
constexpr float kBlack = 64, kWhite = 4095, kNoise = 6.0f;
constexpr double kSky[3] = {30, 50, 40};  // red, green, blue

struct StarT {
    double x, y, amp, colour[3];
};
// Colour at a mosaic position: RGGB, or GRBG with the greens on the diagonal.
int colourAt(bool diagonal, std::uint32_t x, std::uint32_t y) {
    const int p = int((y & 1) * 2 + (x & 1));
    constexpr int rggb[4] = {0, 1, 1, 2}, grbg[4] = {1, 0, 2, 1};
    return diagonal ? grbg[p] : rggb[p];
}
// The scene without noise, turned by `turn` degrees about a pole above the frame.
std::vector<float> scene(const std::vector<StarT>& stars, double turn, bool diagonal) {
    std::vector<float> img(std::size_t(W) * H);
    for (std::uint32_t y = 0; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x)
            img[std::size_t(y) * W + x] =
                y >= kGroundY ? float(300 + 200 * std::sin(x * 0.7) * std::cos(y * 0.9)) : float(kSky[colourAt(diagonal, x, y)]);
    const double th = turn * 3.14159265358979323846 / 180.0, c = std::cos(th), s = std::sin(th), px = 300, py = -2000;
    for (const auto& st : stars) {
        const double x = px + c * (st.x - px) - s * (st.y - py), y = py + s * (st.x - px) + c * (st.y - py);
        for (int dy = -5; dy <= 5; ++dy)
            for (int dx = -5; dx <= 5; ++dx) {
                const int xx = int(std::floor(x)) + dx, yy = int(std::floor(y)) + dy;
                if (xx < 0 || yy < 0 || xx >= int(W) || yy >= int(kGroundY)) continue;
                const double r2 = (xx - x) * (xx - x) + (yy - y) * (yy - y);
                img[std::size_t(yy) * W + std::size_t(xx)] +=
                    float(st.amp * st.colour[colourAt(diagonal, std::uint32_t(xx), std::uint32_t(yy))] * std::exp(-r2 / (2 * 0.95 * 0.95)));
            }
    }
    return img;
}
}  // namespace

int main() {
    for (const bool diagonal : {false, true}) {
        std::mt19937 rng(7);
        std::uniform_real_distribution<double> any(0, 1);
        std::vector<StarT> stars;
        for (int i = 0; i < 420; ++i)
            stars.push_back({20 + any(rng) * (W - 40), 20 + any(rng) * (kGroundY - 60), 150 + 900 * any(rng) * any(rng),
                             {0.5 + any(rng), 1.0, 0.5 + any(rng)}});
        stars.push_back({500, 300, 9000, {0.35, 1.0, 1.0}});  // blown in green and blue, red not
        const auto make = [&](std::uint32_t count) {
            std::vector<std::vector<std::uint16_t>> frames;
            std::normal_distribution<float> grain(0.0f, kNoise);
            for (std::uint32_t i = 0; i < count; ++i) {
                const auto img = scene(stars, (double(i) - double(count / 2)) * 0.083, diagonal);
                frames.emplace_back(img.size());
                for (std::size_t p = 0; p < img.size(); ++p)
                    frames.back()[p] = std::uint16_t(std::clamp<long>(std::lround(img[p] + kBlack + grain(rng)), 0, long(kWhite)));
            }
            return frames;
        };
        const auto run = [&](const std::vector<std::vector<std::uint16_t>>& frames, bool fine) {
            Config cfg;
            cfg.width = W, cfg.height = H;
            for (auto& b : cfg.black) b = kBlack;
            cfg.white = kWhite;
            cfg.outputScale = 4;
            cfg.reference = std::uint32_t(frames.size() / 2);
            cfg.fineStars = fine;
            cfg.greenOnDiagonal = diagonal;
            return stack(cfg, std::uint32_t(frames.size()), [&](std::uint32_t i, std::uint32_t y0, std::uint32_t rows, std::uint16_t* dst) {
                std::copy_n(frames[i].begin() + std::ptrdiff_t(std::size_t(y0) * W), std::size_t(rows) * W, dst);
            }, {});
        };
        const auto frames = make(14);
        const auto before = run(frames, false), after = run(frames, true);
        check(!before.fineStars && after.fineStars, "made with 14 frames");
        const auto truth = scene(stars, 0, diagonal);
        const auto off = [&](const Result& r, bool atStars) {
            double sum = 0, n = 0;
            for (std::uint32_t y = 30; y < kGroundY - 60; ++y)
                for (std::uint32_t x = 30; x < W - 30; ++x) {
                    if (std::hypot(double(x) - 500, double(y) - 300) < 14) continue;
                    const std::size_t p = std::size_t(y) * W + x;
                    const double over = truth[p] - kSky[colourAt(diagonal, x, y)];
                    if (atStars ? over < 20 : over > 0.01) continue;
                    const double d = double(r.cfa[p]) / 4 - kBlack - truth[p];
                    sum += d * d, n += 1;
                }
            return std::sqrt(sum / n);
        };
        std::printf("  %s: off the true stars %.1f before, %.1f now; sky noise %.2f before, %.2f now\n",
                    diagonal ? "GRBG" : "RGGB", off(before, true), off(after, true), off(before, false), off(after, false));
        check(off(after, true) < 0.85 * off(before, true), "stars nearer to the true ones");
        check(off(after, false) < 1.1 * off(before, false), "no more noise in the sky");
        bool blown = true;
        for (std::uint32_t y = 299; y <= 301; ++y)
            for (std::uint32_t x = 499; x <= 501; ++x) blown = blown && after.cfa[std::size_t(y) * W + x] >= std::uint16_t(kWhite * 4 - 4);
        check(blown, "a star blown in one colour is blown in all");
        double most = 0;
        for (std::uint32_t y = kGroundY + 60; y < H; ++y)
            for (std::uint32_t x = 0; x < W; ++x) {
                const std::size_t p = std::size_t(y) * W + x;
                most = std::max(most, std::fabs(double(before.cfa[p]) - double(after.cfa[p])));
            }
        check(most <= 4, "the ground as before");
        const auto few = make(6);
        const auto a = run(few, false), b = run(few, true);
        check(!b.fineStars && a.cfa == b.cfa, "6 frames: as before");
    }
    std::printf("%s (%d failures)\n", failures ? "FAILED" : "OK", failures);
    return failures ? 1 : 0;
}
