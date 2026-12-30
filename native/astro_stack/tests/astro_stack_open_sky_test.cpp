// The open sky without ground (Dec 31, the user's 3x: corners of noise without their stars, a noisy glow with a tail round
// the bright ones). The bright stars leave a corner out and its faint ones show only in the finished stack; a very bright
// star has a glow. All of it must come from the sky's stack. And a dark ground stays ground.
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
constexpr std::uint32_t W = 1536, H = 1152;
constexpr float kBlack = 64, kWhite = 4095, kNoise = 12.0f, kSky = 40;
constexpr double kGlowX = 1000, kGlowY = 700;
struct StarT {
    double x, y, amp;
};
// The sky moved by (dx, dy); from `groundY` down a still ground: dark, with a little texture in its lower half.
std::vector<float> scene(const std::vector<StarT>& stars, double mx, double my, std::uint32_t groundY) {
    std::vector<float> img(std::size_t(W) * H, kSky);
    for (std::uint32_t y = 0; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x) {
            const double r2 = (x - kGlowX - mx) * (x - kGlowX - mx) + (y - kGlowY - my) * (y - kGlowY - my);
            img[std::size_t(y) * W + x] += float(60 / (1 + r2 / (18.0 * 18.0)));
        }
    for (const auto& st : stars) {
        const double x = st.x + mx, y = st.y + my;
        for (int dy = -6; dy <= 6; ++dy)
            for (int dx = -6; dx <= 6; ++dx) {
                const int xx = int(std::floor(x)) + dx, yy = int(std::floor(y)) + dy;
                if (xx < 0 || yy < 0 || xx >= int(W) || yy >= int(H)) continue;
                const double r2 = (xx - x) * (xx - x) + (yy - y) * (yy - y);
                img[std::size_t(yy) * W + std::size_t(xx)] += float(st.amp * std::exp(-r2 / (2 * 1.3 * 1.3)));
            }
    }
    for (std::uint32_t y = groundY; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x)
            img[std::size_t(y) * W + x] = y < groundY + 120 ? 25.0f : float(120 + 80 * std::sin(x * 0.5) * std::cos(y * 0.4));
    return img;
}
}  // namespace

int main() {
    std::mt19937 rng(11);
    std::uniform_real_distribution<double> any(0, 1);
    std::vector<StarT> stars;
    // Bright ones everywhere but the lower right corner, faint ones (3 times one frame's noise) all over.
    while (stars.size() < 500) {
        const StarT s{any(rng) * W, any(rng) * H, 200 + 900 * any(rng) * any(rng)};
        if (s.x > 950 && s.y > 800) continue;
        if (std::hypot(s.x - kGlowX, s.y - kGlowY) < 40) continue;
        stars.push_back(s);
    }
    for (int i = 0; i < 1500; ++i) stars.push_back({any(rng) * W, any(rng) * H, 3.0 * kNoise});
    stars.push_back({kGlowX, kGlowY, 30000});
    for (const std::uint32_t groundY : {H, std::uint32_t(800)}) {
        const auto run = [&](std::uint32_t count) {
            std::vector<std::vector<std::uint16_t>> frames;
            std::normal_distribution<float> grain(0.0f, kNoise);
            for (std::uint32_t i = 0; i < count; ++i) {
                const double t = double(i) - double(count / 2);
                const auto img = scene(stars, t * 5.3, t * 0.9, groundY);
                frames.emplace_back(img.size());
                for (std::size_t p = 0; p < img.size(); ++p)
                    frames.back()[p] = std::uint16_t(std::clamp<long>(std::lround(img[p] + kBlack + grain(rng)), 0, long(kWhite)));
            }
            Config cfg;
            cfg.width = W, cfg.height = H;
            for (auto& b : cfg.black) b = kBlack;
            cfg.white = kWhite;
            cfg.outputScale = 4;
            cfg.reference = count / 2;
            cfg.fineStars = true;
            return stack(cfg, count, [&](std::uint32_t i, std::uint32_t y0, std::uint32_t rows, std::uint16_t* dst) {
                std::copy_n(frames[i].begin() + std::ptrdiff_t(std::size_t(y0) * W), std::size_t(rows) * W, dst);
            }, {});
        };
        const auto r = run(21);
        const auto truth = scene(stars, 0, 0, groundY);
        // How far a part is off the scene, over its faint stars and what lies between.
        const auto off = [&](std::uint32_t x0, std::uint32_t y0, std::uint32_t x1, std::uint32_t y1, double hole) {
            double sum = 0, n = 0;
            for (std::uint32_t y = y0; y < y1; ++y)
                for (std::uint32_t x = x0; x < x1; ++x) {
                    if (std::hypot(x - kGlowX, y - kGlowY) < hole) continue;
                    const std::size_t p = std::size_t(y) * W + x;
                    const double d = double(r.cfa[p]) / 4 - kBlack - truth[p];
                    if (truth[p] > 200) continue;
                    sum += d * d, n += 1;
                }
            return std::sqrt(sum / n);
        };
        if (groundY == H) {
            std::printf("  sky %.3f; off the scene: open sky %.2f, corner %.2f, glow %.2f\n", double(r.skyFraction), off(200, 200, 700, 600, 0),
                        off(1100, 900, W - 60, H - 30, 0), off(950, 650, 1050, 750, 14));
            check(r.skyFraction > 0.97f, "an open sky is all sky");
            check(off(1100, 900, W - 60, H - 30, 0) < 1.1 * off(200, 200, 700, 600, 0), "a corner without bright stars keeps its faint ones");
            check(off(950, 650, 1050, 750, 14) < 1.5 * off(200, 200, 700, 600, 0), "the glow round a bright star is the sky's");
        } else {
            std::printf("  sky %.3f of %.3f; off the scene: dark ground %.2f, texture %.2f\n", double(r.skyFraction), double(groundY) / H,
                        off(100, 860, W - 100, 910, 0), off(100, 960, W - 100, H - 20, 0));
            // Where ground without any texture meets the sky, some 50 pixels go to the sky (they look the same).
            check(std::fabs(double(r.skyFraction) - double(groundY) / H) < 0.1, "a dark ground is no sky");
            check(off(100, 960, W - 100, H - 20, 0) < 5, "the ground's texture stays sharp");
        }
    }
    std::printf("%s (%d failures)\n", failures ? "FAILED" : "OK", failures);
    return failures ? 1 : 0;
}
