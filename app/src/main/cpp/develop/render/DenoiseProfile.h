#pragma once

#include <cmath>
#include <cstring>

#include <sys/system_properties.h>

#include "metadata/FrameMetadataSnapshot.h"
#include "raw_denoise/DenoisePipeline.hpp"

namespace rawrcam::develop::rendered {

// Resolves the profiled-denoise noise model from a frame snapshot: green S,O
// from SENSOR_NOISE_PROFILE (CFA-aware channel pick, row-major 2x2 order)
// mapped with the demosaic normalization (physical-RGGB black + effective
// white, the same values Rcd/Vng still processors normalize with). Returns
// false (a/b untouched) when the profile is missing or invalid — callers
// force strength 0 instead of hallucinating a model.
// X14U (Dec 13, user: the denoiser barely changes 3.2x shots, even after their profile was scaled 4x): Camera2's
// SENSOR_NOISE_PROFILE is already on the normalized signal (N(x) = sqrt(S x + O), x in [0, 1]; the user's DNGs:
// S = 5e-4 at ISO 1118 matches the measured noise in [0, 1] units), but the mapping above treats S and O as raw
// codes and divides by the range (a = S / range): the model came out ~range (~960 for 10-bit) times too small in
// variance, ~31x in sigma, on every lens, so the single-frame and video denoise did little at any slider value.
// Normalized (default) takes S and O as they are; adb debug.rawr.noise_profile_units = dn gives the old mapping.
inline bool noiseProfileIsNormalized() {
    static const bool normalized = [] {
        char text[PROP_VALUE_MAX] = {};
        return !(__system_property_get("debug.rawr.noise_profile_units", text) > 0 && std::strcmp(text, "dn") == 0);
    }();
    return normalized;
}

inline bool resolveDenoiseNoise(const metadata::FrameMetadataSnapshot& metadata, float& a, float& b) {
    if (!metadata.cameraContext) return false;
    if (noiseProfileIsNormalized())
        return raw_denoise::GreenNoiseToNormalized(metadata.sensorNoiseProfile.data(),
                                                   metadata.sensorNoiseProfile.size(),
                                                   metadata.cameraContext->rawPreviewCfa, 0.0f, 1.0f, a, b);
    const float black = (metadata.blackLevelPhysicalRggb[1] + metadata.blackLevelPhysicalRggb[2]) * 0.5f;
    return raw_denoise::GreenNoiseToNormalized(metadata.sensorNoiseProfile.data(), metadata.sensorNoiseProfile.size(),
                                               metadata.cameraContext->rawPreviewCfa, black,
                                               metadata.effectiveWhiteLevel, a, b);
}

}  // namespace rawrcam::develop::rendered
