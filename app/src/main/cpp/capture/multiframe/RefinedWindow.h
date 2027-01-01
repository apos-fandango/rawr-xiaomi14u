#pragma once
// X14U (Dec 31): Rexolution for a digital zoom. Upstream's engine can refine only a part of the frame
// (RextureSuperRes::Grid); this says which part and scale a zoomed photo takes, and where its own framing lies in it.
// Up to 1.6x (35 mm on the 1x) the zoom's framing comes out at the lens's full pixel count, so the JPEG isn't enlarged any
// more; past that the rest is the ordinary enlargement.
#include <rawr/raw_gpu_pipeline/RextureSuperRes.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <optional>

#include "develop/highlight/LensShadingMapSnapshot.h"
#include "encoding/OutputAspect.h"

namespace rawrcam::capture::multiframe {

struct RefinedWindow {
    rawr::raw_gpu_pipeline::RextureSuperRes::Grid grid;  // the part of the raw frame, and refined pixels per raw pixel
    encoding::RefinedZoom zoom;                          // the photo's framing inside the refined part
    encoding::RefinedPlace place;                        // the refined part in the whole frame at that scale (DNG)
};

// MultiframeTuning::superRes against the photo's digital zoom (1 = none): 1 refines every photo, 2 only zoomed ones.
constexpr bool rexolutionWanted(std::uint32_t superRes, float zoom) noexcept {
    return superRes == 1u || (superRes == 2u && zoom > 1.001f);
}

// Nothing: no zoom, or none the engine takes (the whole frame is refined to 24 MP then, or not at all).
inline std::optional<RefinedWindow> refinedWindow(std::uint32_t rawWidth, std::uint32_t rawHeight, float zoom) noexcept {
    if (!(zoom > 1.001f) || !std::isfinite(zoom) || rawWidth < 1024u || rawHeight < 1024u) return std::nullopt;
    // Around the framing, for the lens correction (it reads beyond the edge) and the refinement's own reach.
    constexpr double kMargin = 0.04;
    // The engine goes to 2. On a burst made from a known picture (Dec 31, 12 frames) detail stopped growing at about 1.5, and from
    // 1.7 on a fine mesh appeared that the picture doesn't have.
    constexpr double kBestScale = 1.6;
    const auto even = [](double v) { return std::uint32_t(std::max(v, 0.0) / 2.0 + 1e-6) * 2u; };
    RefinedWindow w{};
    const double scale = std::min(double(zoom), kBestScale);
    const double frameW = double(rawWidth) / zoom, frameH = double(rawHeight) / zoom;
    w.grid.scale = scale;
    w.grid.width = std::min(even(frameW * (1.0 + 2.0 * kMargin)) + 4u, rawWidth & ~1u);
    w.grid.height = std::min(even(frameH * (1.0 + 2.0 * kMargin)) + 4u, rawHeight & ~1u);
    w.grid.x = (rawWidth - w.grid.width) / 4u * 2u;
    w.grid.y = (rawHeight - w.grid.height) / 4u * 2u;
    if (!w.grid.fits(rawWidth, rawHeight)) return std::nullopt;
    const auto extent = w.grid.extent();
    w.zoom.frame.width = std::min({even(frameW * scale), extent.width, rawWidth});
    w.zoom.frame.height = std::min({even(frameH * scale), extent.height, rawHeight});
    // Centred on the frame, as stillCrop centres it; even, so a mosaic keeps its colours.
    const auto place = [&](std::uint32_t raw, std::uint32_t origin, std::uint32_t frame, std::uint32_t size) {
        return std::min(even((double(raw) / 2.0 - origin) * scale - frame / 2.0 + 1.0), size - frame);
    };
    w.zoom.frame.x = place(rawWidth, w.grid.x, w.zoom.frame.width, extent.width);
    w.zoom.frame.y = place(rawHeight, w.grid.y, w.zoom.frame.height, extent.height);
    w.zoom.fullWidth = rawWidth;
    w.zoom.fullHeight = rawHeight;
    w.place.fullWidth = even(rawWidth * scale);
    w.place.fullHeight = even(rawHeight * scale);
    w.place.x = std::min(even(w.grid.x * scale + 1.0), w.place.fullWidth - extent.width);
    w.place.y = std::min(even(w.grid.y * scale + 1.0), w.place.fullHeight - extent.height);
    return w;
}

// The lens shading map over the refined part alone: the map covers the whole frame, the renderer spreads it over its image.
inline develop::highlight::LensShadingMapSnapshot shadingInWindow(const develop::highlight::LensShadingMapSnapshot& map,
                                                                  const rawr::raw_gpu_pipeline::RextureSuperRes::Grid& grid,
                                                                  std::uint32_t rawWidth, std::uint32_t rawHeight) {
    if (!map.valid() || rawWidth < 2u || rawHeight < 2u) return map;
    develop::highlight::LensShadingMapSnapshot out;
    out.width = 33u;
    out.height = 25u;
    out.gains.resize(std::size_t(out.width) * out.height * 4u);
    for (std::uint32_t j = 0; j < out.height; ++j)
        for (std::uint32_t i = 0; i < out.width; ++i) {
            const double x = (grid.x + double(i) / (out.width - 1u) * (grid.width - 1.0)) / (rawWidth - 1.0) * (map.width - 1.0);
            const double y = (grid.y + double(j) / (out.height - 1u) * (grid.height - 1.0)) / (rawHeight - 1.0) * (map.height - 1.0);
            const std::uint32_t x0 = std::min(std::uint32_t(x), map.width - 2u), y0 = std::min(std::uint32_t(y), map.height - 2u);
            const double fx = std::clamp(x - x0, 0.0, 1.0), fy = std::clamp(y - y0, 0.0, 1.0);
            for (std::uint32_t c = 0; c < 4u; ++c) {
                const auto at = [&](std::uint32_t xx, std::uint32_t yy) { return double(map.gains[(std::size_t(yy) * map.width + xx) * 4u + c]); };
                out.gains[(std::size_t(j) * out.width + i) * 4u + c] =
                    float((1.0 - fy) * ((1.0 - fx) * at(x0, y0) + fx * at(x0 + 1u, y0)) +
                          fy * ((1.0 - fx) * at(x0, y0 + 1u) + fx * at(x0 + 1u, y0 + 1u)));
            }
        }
    return out;
}

}  // namespace rawrcam::capture::multiframe
