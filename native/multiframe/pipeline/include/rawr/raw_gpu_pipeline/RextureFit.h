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
// Op 1's step is shrunk towards zero (James-Stein on its magnitude) below this many SDs of the step's own noise, about
// omega x the single-frame SD over the square root of the weight it sums. Without it the fit turns the samples' noise into
// pixel-level green grain that falls slowly with the frame count (smooth synthetic scene, known truth: green noise 0.0042 vs
// 0.0025 with the fit off at 16 frames, 1.6x; 0.7 brings it to 0.0026). On gratings and edges at the same frame count 0.7
// keeps the whole detail gain (green error -20% against -18% unshrunk); 1.4 keeps about -12%.
constexpr float kStepNoiseShrink = 0.7f;
}  // namespace rawr::raw_gpu_pipeline::rexture_fit
