#pragma once
// X14U (Dec 26, user: pink windows on the gallery button): the small RAW pictures (the gallery button, the DNG's own
// preview) balance the raw values without rebuilding highlights. A blown white is full in all three channels, so
// white balance turned it into R 2.3, G 1, B 1.9: pink. Pictures only; the RAW and the photo never pass through here.
#include <algorithm>

namespace rawrcam::color {

// rgb: one white-balanced sample, 1 = the raw white level; neutral: the DNG's AsShotNeutral. Every channel stops
// where the first one clips. Just under the clip (a merge's average of clipped and unclipped frames) a colour with red
// and blue both over a nearly full green is that same white, so it fades to it.
inline void clipBalancedWhite(double rgb[3], const double neutral[3]) noexcept {
    const double clip = 1.0 / std::max({neutral[0], neutral[1], neutral[2], 1e-6});
    for (int c = 0; c < 3; ++c) rgb[c] = std::min(rgb[c], clip);
    if (rgb[0] > rgb[1] && rgb[2] > rgb[1]) {
        const double t = std::clamp((rgb[1] / clip - 0.8) / 0.15, 0.0, 1.0);
        rgb[0] += (rgb[1] - rgb[0]) * t;
        rgb[2] += (rgb[1] - rgb[2]) * t;
    }
}

}  // namespace rawrcam::color
