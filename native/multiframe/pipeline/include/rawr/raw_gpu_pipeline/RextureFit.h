#pragma once

#include <cstdint>

// Rexture detail fit (rx_fit.comp, with the green sums rx_accumulate keeps): the push constants and the tuning shared by
// RextureRecorder and the tests.
namespace rawr::raw_gpu_pipeline::rexture_fit {
struct PushConstants {  // as rx_fit.comp declares it
    float black[4];
    float white;
    std::int32_t w, h, cfa, op;  // op 0: base green plane, 1: fitted green, 2: its detail added to the output,
                                 // 3: a companion's motion weight
    float omega, delta;
    float iwb[3];                // 1 / white balance per channel
    float alpha, beta;           // op 3: single-frame noise model
    float gain;                  // op 3: reference exposure / the companion's exposure
    float shrink;                // op 1: noise shrinkage threshold in SDs of the step's own noise (0 = off)
};
static_assert(sizeof(PushConstants) <= 128);
// One over-relaxed step: 2 recovers what three plain steps do (half-burst shared detail on a daylight street: brick, slats
// and foliage within 5% of three steps, the same noise).
constexpr float kOmega = 2.0f;
// Damping, in frames of weight: a pixel that few samples reach keeps the merge.
constexpr float kDelta = 1.0f;
// Op 1's step is limited to this fraction of the pixel's merged green plus 4 single-frame noise SDs (REL in rx_fit.comp: a steep
// edge otherwise overshoots to black on every other pixel), and fades out within 2 px of a (nearly) clipped pixel.
constexpr float kStepBoundRel = 0.12f;
// Op 2 scales the step by a gain from its energy over the 7 x 7 around the pixel against the energy its own noise would have
// (op 1 stores the noise SD next to the step): gain = max(0, 1 - k^2 noise / energy). Without it the fit turns the samples' noise
// into pixel-level green grain that falls slowly with the frame count (smooth synthetic scene with known truth: green noise 0.0042
// against 0.0025 with the fit off at 16 frames). The gain is local and smooth on purpose: a per-pixel threshold broke real texture
// into blotches. k = 0.3: on a dark real burst the noise is back at the fit-off level and 98% of the texture band is kept (0.5: 95%,
// 0.7: 92%); on noisier bursts it takes about 40% of the leak (0.7: about 80%), the price of keeping the texture.
constexpr float kStepNoiseShrink = 0.3f;
}  // namespace rawr::raw_gpu_pipeline::rexture_fit
