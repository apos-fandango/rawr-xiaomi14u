// X14U (Dec 26): blown whites stay white in the small RAW pictures (DNG preview); colours below the clip are kept.
// g++ -std=c++20 -O2 -DRAWR_DNG_THUMB_NO_JPEG -Iapp/src/main/cpp -Inative/tinydng tests/native/clipped_white_test.cpp
//     app/src/main/cpp/encoding/dng/DngThumbnail.cpp
#include <cmath>
#include <cstdio>
#include <vector>

#include "color/ClippedWhite.h"
#include "encoding/dng/DngThumbnail.h"

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    if (!ok) { ++failures; std::printf("FAIL %s\n", what); }
}
constexpr uint32_t kSide = 512;
constexpr double kNeutral[3] = {0.43, 1.0, 0.525};
// Raw R, G, B per 128 px column: wall, blown window, nearly blown, red lamp (red full).
constexpr double kRaw[4][3] = {{0.043, 0.10, 0.0525}, {1, 1, 1}, {0.96, 0.96, 0.96}, {1.0, 0.15, 0.05}};
}  // namespace

int main() {
    std::vector<uint16_t> px(kSide * kSide);
    for (uint32_t y = 0; y < kSide; ++y)
        for (uint32_t x = 0; x < kSide; ++x) {
            const int c = (y & 1u) + (x & 1u);  // RGGB
            px[y * kSide + x] = uint16_t(std::lround(64 + kRaw[x / 128][c] * (1023 - 64)));
        }
    rawrcam::encoding::dng::TinyDngWriteParams p;
    p.pixelData = reinterpret_cast<const uint8_t*>(px.data());
    p.image.width = p.image.height = kSide;
    p.image.bits_per_sample = 16;
    p.image.samples_per_pixel = 1;
    p.cfa.present = 1;
    p.cfa.pattern_dim[0] = p.cfa.pattern_dim[1] = 2;
    p.cfa.plane_color_count = 3;
    for (int i = 0; i < 3; ++i) p.cfa.plane_color[i] = uint8_t(i);
    const uint8_t rggb[4] = {0, 1, 1, 2};
    for (int i = 0; i < 4; ++i) p.cfa.pattern[i] = rggb[i];
    p.raw.black_level_present = 1;
    for (int i = 0; i < 4; ++i) p.raw.black_level_exact[i] = 64;
    p.raw.white_level[0] = 1023;
    p.raw.has_as_shot_neutral = 1;
    for (int i = 0; i < 3; ++i) p.raw.as_shot_neutral[i] = kNeutral[i];
    p.raw.has_baseline_exposure = 1;
    p.raw.baseline_exposure = 0;
    uint32_t w = 0, h = 0;
    const auto rgb = rawrcam::encoding::dng::makeDngThumbnailRgb(p, 256, &w, &h);
    if (rgb.empty()) { std::printf("FAIL no picture\n"); return 1; }
    int v[4][3];
    for (int k = 0; k < 4; ++k)
        for (int c = 0; c < 3; ++c) {
            v[k][c] = rgb[(size_t(h / 2) * w + size_t(32 + 64 * k)) * 3 + size_t(c)];
            std::printf("%d%c", v[k][c], c == 2 ? '\n' : ' ');
        }
    const auto grey = [&](int k) { return std::abs(v[k][0] - v[k][1]) <= 2 && std::abs(v[k][2] - v[k][1]) <= 2; };
    check(grey(0), "wall stays neutral");
    check(grey(1) && v[1][1] > 230, "blown window is white");
    check(grey(2) && v[2][1] > 225, "nearly blown window is white");
    check(v[3][0] > v[3][1] + 80 && v[3][0] > v[3][2] + 80, "red lamp stays red");
    double purple[3] = {0.6, 0.3, 0.7};
    rawrcam::color::clipBalancedWhite(purple, kNeutral);
    check(purple[0] == 0.6 && purple[1] == 0.3 && purple[2] == 0.7, "purple below the clip is untouched");
    std::printf(failures ? "%d failed\n" : "clipped_white_test ok\n", failures);
    return failures != 0;
}
