// The built-in lens falloff (Dec 26): the right one for the lens, focal length and aperture and none for any other; the
// light it gives matches the measured figures; the Camera2 map is >= 1 with the channels in the right places; and the
// look, given the flat, takes a vignetted sky down evenly.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <vector>

#include "Look.h"
#include "rawr/astro_stack/Flat.h"

using namespace rawr::astro_stack;

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "PASS" : "FAIL", what);
    if (!ok) ++failures;
}
constexpr std::uint32_t W = 1024, H = 768;
double uOf(double x) { return (x + 0.5) / W * 2 - 1; }
double vOf(double y) { return (y + 0.5) / H * 2 - 1; }

// Median green light in a ring around r (share of the half diagonal), 4:3 frame.
double ring(const Flat& f, double r) {
    std::vector<double> s;
    for (int j = 0; j <= 96; ++j)
        for (int i = 0; i <= 128; ++i) {
            const double u = i / 64.0 - 1, v = j / 48.0 - 1;
            if (std::fabs(std::hypot(u * 4, v * 3) / 5 - r) < 0.05) s.push_back(f.relative(1, u, v));
        }
    std::nth_element(s.begin(), s.begin() + std::ptrdiff_t(s.size() / 2), s.end());
    return s[s.size() / 2];
}
}  // namespace

int main() {
    const Flat* wide = builtinFlat("1x", 8.72f, 1.63f);
    const Flat* tele = builtinFlat("3.2x", 12.28f, 1.8f);
    check(wide && tele && wide != tele, "the 1x at f/1.63 and the 3x at f/1.8 have one each");
    if (!wide || !tele) return 1;
    check(!builtinFlat("1x", 8.72f, 2.0f) && !builtinFlat("1x", 8.72f, 1.67f), "not at another aperture of the 1x");
    check(!builtinFlat("2x", 8.72f, 1.63f), "not on the in-sensor 2x (the same focal length)");
    check(!builtinFlat("5x", 12.28f, 1.8f) && !builtinFlat("0.5x", 2.03f, 1.8f), "not on the 0.5x and 5x");
    check(!builtinFlat("1x", 9.10f, 1.63f) && !builtinFlat("", 0.0f, 0.0f), "not on another phone's lens, or an unknown one");

    std::printf("  edge light: 1x %.3f, 3x %.3f; at 0.55: 1x %.3f, 3x %.3f\n", ring(*wide, 0.95), ring(*tele, 0.95),
                ring(*wide, 0.55), ring(*tele, 0.55));
    check(std::fabs(ring(*wide, 0.95) - 0.23) < 0.02 && std::fabs(ring(*wide, 0.55) - 0.53) < 0.02, "1x as measured (23%)");
    check(std::fabs(ring(*tele, 0.95) - 0.52) < 0.02 && std::fabs(ring(*tele, 0.55) - 0.774) < 0.02, "3x as measured (52%)");

    for (const Flat* f : {wide, tele}) {
        // Camera2 map: BGGR (code 3): R is position 3, B position 0.
        std::vector<float> cam;
        std::array<std::vector<float>, 4> byPhase;
        flatShadingMap(*f, 3, 64, 48, cam, byPhase);
        const auto [mn, mx] = std::minmax_element(cam.begin(), cam.end());
        std::printf("  %s: gains %.3f..%.2f; corner R %.2f G %.2f B %.2f\n", f->name, *mn, *mx, cam[0], cam[1], cam[3]);
        const float limit = f == wide ? 6.0f : 2.5f;
        check(*mn >= 1.0f && *mn < 1.01f && *mx > 0.8f * limit && *mx < limit, "gains from 1 to the corners' (1x about 5x, 3x about 2x)");
        check(cam[3] == byPhase[0][0] && cam[0] == byPhase[3][0] && cam[1] == byPhase[1][0] && cam[2] == byPhase[2][0],
              "Camera2 channels: R from position 3, B from 0 on BGGR");

        // The look with the flat: a vignetted, star-free sky (the stack mask all sky) comes out even after the gains.
        std::vector<std::uint16_t> sky(std::size_t(W) * H);
        const float blk[4] = {4096, 4096, 4096, 4096};
        constexpr int kBggr[4] = {2, 1, 1, 0};
        for (std::uint32_t y = 0; y < H; ++y)
            for (std::uint32_t x = 0; x < W; ++x)
                sky[std::size_t(y) * W + x] =
                    std::uint16_t(4096 + 2000 * f->relative(kBggr[(y & 1) * 2 + (x & 1)], uOf(x), vOf(y)));
        std::vector<float> mask(std::size_t(W / 2) * (H / 2), 1.0f);
        std::vector<std::pair<float, float>> stars;
        for (std::uint32_t y = 4; y < H / 2; y += 16)
            for (std::uint32_t x = 4; x < W / 2; x += 16) stars.emplace_back(float(x), float(y));
        detail::GainGrid grid;
        grid.cols = 64;
        grid.rows = 48;
        grid.width = W;
        grid.height = H;
        for (int p = 0; p < 4; ++p) grid.g[p] = &byPhase[std::size_t(p)];
        const float wb[4] = {1.8f, 1, 1, 2.1f};
        auto shown = [&](const std::vector<std::uint16_t>& c, std::uint32_t x, std::uint32_t y) {
            return (double(c[std::size_t(y) * W + x]) - 4096) * grid.at(int((y & 1) * 2 + (x & 1)), x, y);
        };
        check(std::fabs(shown(sky, 5, 4) / shown(sky, W / 2 + 1, H / 2) - 1) < 0.02, "the gains even out the lens's falloff");
        auto look = sky;
        detail::skyDarken(look, W, H, blk, mask, 0.1f, stars, wb, 0.3f, grid);
        const double centre = shown(look, W / 2 + 1, H / 2), corner = shown(look, 5, 4), before = shown(sky, W / 2 + 1, H / 2);
        std::printf("  look with the flat (green, as rendered): centre %.0f -> %.0f, corner %.0f\n", before, centre, corner);
        check(std::fabs(corner / centre - 1) < 0.15, "with the flat the darkened sky is even to the corners");
        check(centre / before < 0.2, "and down to about 10%");
    }
    std::printf("%s (%d failures)\n", failures ? "FAILED" : "OK", failures);
    return failures ? 1 : 0;
}
