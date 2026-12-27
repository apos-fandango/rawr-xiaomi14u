#pragma once
#include <array>
#include <cstddef>

namespace rawrcam::color {

/** What the light meter needs to read a camera-colour picture in the working space (AP1), before any gain. */
struct SceneMeterColor {
    std::array<float, 3> luma{};      // AP1 luma of a pixel = dot(luma, pixel)
    std::array<float, 3> ceilings{};  // each channel's clip level in the picture
    float whiteLuma = 0.0f;           // luma of a pixel with every channel at its ceiling
    std::array<float, 9> display{};   // picture -> AP1, row-major
};

/**
 * [cameraToAp1] (column-major) takes white-balanced camera colour. The viewfinder's linear picture is balanced
 * ([balanced]); the one a recording hands the meter isn't (video balances after the demosaic). X14U (Dec 27, user:
 * exposure jump while recording): read as if it were, a grey scene came out 0.45 EV too dark under a warm lamp, so auto
 * exposure went up by that after each take's start and back at its end, and clipped channels were missed.
 */
[[nodiscard]] inline SceneMeterColor sceneMeterColor(const std::array<float, 9>& cameraToAp1,
                                                     const std::array<float, 4>& wb, bool balanced) noexcept {
    constexpr std::array<float, 3> kAp1Luma{0.2722287168f, 0.6740817658f, 0.0536895174f};
    const std::array<float, 3> gains{wb[0], 0.5f * (wb[1] + wb[2]), wb[3]};
    SceneMeterColor out;
    for (std::size_t c = 0; c < 3; ++c) {
        const float toBalanced = balanced ? 1.0f : gains[c];
        for (std::size_t r = 0; r < 3; ++r) {
            out.display[r * 3 + c] = cameraToAp1[c * 3 + r] * toBalanced;
            out.luma[c] += kAp1Luma[r] * out.display[r * 3 + c];
        }
        out.ceilings[c] = balanced ? gains[c] : 1.0f;
        out.whiteLuma += out.luma[c] * out.ceilings[c];
    }
    return out;
}

}  // namespace rawrcam::color
