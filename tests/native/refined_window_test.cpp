// X14U (Dec 31): Rexolution for a digital zoom: the part refined, the photo's framing in it, its place in the whole frame, and
// the lens shading of that part.
#include "capture/multiframe/RefinedWindow.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>

using namespace rawrcam;
using namespace rawrcam::capture::multiframe;

static void check(bool ok, const char* what, double zoom) {
    if (ok) return;
    std::printf("FAIL %s at %.3f\n", what, zoom);
    std::exit(1);
}

int main() {
    constexpr std::uint32_t W = 4096, H = 3072;
    check(!refinedWindow(W, H, 1.0f), "no zoom, no part", 1.0);
    // The setting: 0 off, 1 every photo, 2 zoomed photos.
    for (const float zoom : {1.0f, 1.0005f, 28.f / 23.f, 6.0f}) {
        check(!rexolutionWanted(0, zoom), "off", zoom);
        check(rexolutionWanted(1, zoom), "every photo", zoom);
        check(rexolutionWanted(2, zoom) == (zoom > 1.01f), "zoomed photos only", zoom);
    }
    check(!rexolutionWanted(2, NAN), "a broken zoom counts as none", 0.0);
    check(!refinedWindow(W, H, NAN), "a broken zoom", 0.0);
    for (const float zoom : {1.05f, 28.f / 23.f, 35.f / 23.f, 1.6f, 1.75f, 2.0f, 50.f / 23.f, 3.0f, 6.0f}) {
        const auto w = refinedWindow(W, H, zoom);
        check(w.has_value(), "a part", zoom);
        const auto& g = w->grid;
        const auto extent = g.extent();
        const auto& f = w->zoom.frame;
        check(g.fits(W, H) && g.scale <= 1.6 + 1e-9, "a part the engine takes", zoom);
        check(f.x % 2 == 0 && f.y % 2 == 0 && f.x + f.width <= extent.width && f.y + f.height <= extent.height, "framing inside", zoom);
        if (zoom <= 1.6f) check(W - f.width <= 2 && H - f.height <= 2, "full size, nothing to enlarge", zoom);
        // The framing is stillCrop's, in raw pixels: same centre and size within a refined pixel or two.
        const auto still = encoding::stillCrop(W, H, zoom, 0.0f);
        const double cx = g.x + (f.x + f.width / 2.0) / g.scale, cy = g.y + (f.y + f.height / 2.0) / g.scale;
        check(std::abs(cx - (still.x + still.width / 2.0)) < 2.5 && std::abs(cy - (still.y + still.height / 2.0)) < 2.5, "centre", zoom);
        check(std::abs(f.width / g.scale - still.width) < 3.0 && std::abs(f.height / g.scale - still.height) < 3.0, "field of view", zoom);
        // What the DNG writer cuts out of the whole frame at that scale lies inside the part.
        const auto& p = w->place;
        const auto cut = encoding::stillCrop(p.fullWidth, p.fullHeight, zoom, 0.0f);
        check(p.x % 2 == 0 && p.y % 2 == 0 && cut.x >= p.x && cut.y >= p.y && cut.x + cut.width <= p.x + extent.width &&
                  cut.y + cut.height <= p.y + extent.height, "the DNG's frame is covered", zoom);
        check(std::abs(double(p.x) - g.x * g.scale) < 2.5 && std::abs(double(p.y) - g.y * g.scale) < 2.5, "place", zoom);
        // JPEG: with an aspect ratio too, and the size it goes to.
        const auto wide = encoding::stillFraming(extent.width, extent.height, zoom, 16.f / 9.f, w->zoom);
        check(wide.unzoomed.width == W && wide.crop.x >= f.x && wide.crop.width == f.width && wide.crop.height < f.height, "16:9", zoom);
        // Shading: a map that rises along x and y keeps its values at the same places.
        develop::highlight::LensShadingMapSnapshot map;
        map.width = 17, map.height = 13;
        for (std::uint32_t y = 0; y < map.height; ++y)
            for (std::uint32_t x = 0; x < map.width; ++x)
                for (int c = 0; c < 4; ++c) map.gains.push_back(1.0f + 0.1f * float(x) + 0.05f * float(y) + 0.01f * float(c));
        const auto part = shadingInWindow(map, g, W, H);
        check(part.valid(), "shading map", zoom);
        const double x0 = g.x / (W - 1.0) * 16, y1 = (g.y + g.height - 1.0) / (H - 1.0) * 12;
        check(std::abs(part.gains[2] - (1.02 + 0.1 * x0 + 0.05 * (g.y / (H - 1.0) * 12))) < 1e-4, "shading, first corner", zoom);
        check(std::abs(part.gains[(std::size_t(part.height - 1) * part.width) * 4] - (1.0 + 0.1 * x0 + 0.05 * y1)) < 1e-4, "shading, lower corner", zoom);
    }
    // Without a refined image the framing is as before.
    const auto plain = encoding::stillFraming(W, H, 2.0f, 0.0f, std::nullopt);
    check(plain.crop.width == 2048 && plain.unzoomed.width == W, "plain zoom", 2.0);
    std::puts("OK");
}
