#pragma once
// Astro (Dec 26): the lens's built-in light falloff (native/astro_stack Flat.h) in place of the camera's shading map,
// which fades out in the dark. One place for Stars (MfsrCaptureJob) and Star trails (TrailsSession).
#include <array>
#include <cstdint>
#include <string>
#include <utility>
#include <vector>

#include "metadata/FrameMetadataSnapshot.h"
#include "rawr/astro_stack/Flat.h"

namespace rawrcam::capture {

// Puts the built-in map into the frame's metadata, so its JPEG and its DNG's GainMap both use it. Returns its name, or
// nullptr with the metadata untouched: another lens or aperture, or not the full 12 MP frame it was measured on.
// gainsByPhase (optional): the same gains per 2x2 position, kBuiltinFalloffCols x kBuiltinFalloffRows.
constexpr std::uint32_t kBuiltinFalloffCols = 64, kBuiltinFalloffRows = 48;

inline const char* applyBuiltinFalloff(metadata::FrameMetadataSnapshot& frame, std::uint32_t rawWidth,
                                       std::uint32_t rawHeight, std::uint32_t cfa,
                                       std::array<std::vector<float>, 4>* gainsByPhase = nullptr) {
    if (rawWidth != 4096 || rawHeight != 3072 || !frame.cameraContext) return nullptr;
    const auto* flat = rawr::astro_stack::builtinFlat(frame.cameraContext->lensId, frame.focalLengthMm.value_or(0.0f),
                                                      frame.aperture.value_or(0.0f));
    if (!flat) return nullptr;
    std::vector<float> gains;
    std::array<std::vector<float>, 4> byPhase;
    rawr::astro_stack::flatShadingMap(*flat, cfa, kBuiltinFalloffCols, kBuiltinFalloffRows, gains, byPhase);
    frame.lensShadingMap = std::move(gains);
    frame.lensShadingMapWidth = kBuiltinFalloffCols;
    frame.lensShadingMapHeight = kBuiltinFalloffRows;
    if (gainsByPhase) *gainsByPhase = std::move(byPhase);
    return flat->name;
}

}  // namespace rawrcam::capture
