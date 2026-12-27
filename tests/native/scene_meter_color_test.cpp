// The light meter reads a recording's picture (camera colour before white balance) as it reads the viewfinder's.
#include <cassert>
#include <cmath>
#include <cstdio>

#include "color/SceneMeterColor.h"

using rawrcam::color::sceneMeterColor;

namespace {
bool near(float a, float b) { return std::abs(a - b) <= 1e-5f * (1.0f + std::abs(b)); }
}  // namespace

int main() {
    // A warm lamp on the 1x: camera -> linear sRGB -> AP1, column-major, and its white balance (diagnostics Dec 27).
    const std::array<float, 9> cameraToAp1{0.8360f, 0.0070f, 0.0896f, -0.0983f, 0.8245f, -0.9199f, 0.2632f, 0.1687f, 1.8322f};
    const std::array<float, 4> wb{1.8643f, 1.0f, 1.0f, 2.2480f};
    const auto view = sceneMeterColor(cameraToAp1, wb, true), take = sceneMeterColor(cameraToAp1, wb, false);
    const std::array<float, 3> gains{wb[0], 1.0f, wb[3]};
    const std::array<float, 3> pixels[] = {{0.1f, 0.19f, 0.08f}, {0.5f, 0.2f, 0.05f}, {0.02f, 0.1f, 0.3f}, {1.0f, 1.0f, 1.0f}};
    for (const auto& camera : pixels) {
        float viewLuma = 0.0f, takeLuma = 0.0f;
        for (std::size_t c = 0; c < 3; ++c) {
            viewLuma += view.luma[c] * camera[c] * gains[c];
            takeLuma += take.luma[c] * camera[c];
            // How near a channel is to clipping.
            assert(near(camera[c] * gains[c] / view.ceilings[c], camera[c] / take.ceilings[c]));
        }
        assert(near(viewLuma, takeLuma));
        for (std::size_t r = 0; r < 3; ++r) {
            float a = 0.0f, b = 0.0f;
            for (std::size_t c = 0; c < 3; ++c) {
                a += view.display[r * 3 + c] * camera[c] * gains[c];
                b += take.display[r * 3 + c] * camera[c];
            }
            assert(near(a, b));
        }
    }
    assert(near(view.whiteLuma, take.whiteLuma));
    // Row-major out of column-major in.
    assert(view.display[1] == cameraToAp1[3] && view.display[3] == cameraToAp1[1]);
    // What it was before: a grey pixel of the take read as if it were balanced.
    float grey = 0.0f, wrong = 0.0f;
    for (std::size_t c = 0; c < 3; ++c) {
        grey += take.luma[c] * 0.18f / gains[c];
        wrong += view.luma[c] * 0.18f / gains[c];
    }
    assert(std::log2(wrong / grey) < -0.3f);
    std::puts("SCENE_METER_COLOR_PASS");
}
