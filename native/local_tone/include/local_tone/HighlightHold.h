#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>

// X14U (Dec 28, user: a lit patch in a dark room came out white while the RAW held it): "Keep bright areas".
// In the dark the picture is brightened after the sensor (digital gain), and that alone can push a bright part of the
// scene past white. Exposure doesn't darken a whole room for it (RawrAutoExposure's guard eases off), and Local tone
// only acts on scenes wider than its Range. Here the local Laplacian filter gets a second job: bring the parts above a
// knee down towards white, with their texture kept, and leave the rest of the picture as bright as it was.
//
// All levels are log2 of the rendered luminance (stops, 0 = the picture's white).
namespace rawr::local_tone {

// The share of the picture per 1/8 stop from kFirst up (the samples above are in the last bin).
struct HoldHistogram {
    static constexpr std::size_t kBins = 64;
    static constexpr float kFirst = -2.0f, kStep = 0.125f;
    std::array<float, kBins> share{};
};

struct HighlightHold {
    float knee = 0.0f;      // the curve leaves the picture alone below this
    float amount = 0.0f;    // 0 = off; the slope far above the knee is 1 - amount
    float shift = 0.0f;     // mean change over the picture: moves the pyramid's residual, so the room keeps its level
};

inline constexpr float kHoldKnee = -1.5f;     // stops under white
inline constexpr float kHoldBend = 0.5f;      // stops over which the curve bends
inline constexpr float kHoldTop = -0.35f;     // where the brightest part is put
inline constexpr float kHoldMaxOver = 2.5f;   // a lamp further over white than this stays white
// Decided by area, so it comes and goes smoothly as a bright patch enters the frame. A stop over white is what exposure
// itself leaves for the render to roll off (RawrAutoExposure's headroom); only what lies above that counts.
inline constexpr float kHoldOver = 1.0f;
inline constexpr float kHoldAreaFrom = 0.002f, kHoldAreaFull = 0.015f;
// Mostly at the sensor's own limit (a window from a dark room): nothing to bring back, it stays white.
inline constexpr float kHoldClipMargin = 0.15f, kHoldClippedFrom = 0.3f, kHoldClippedFull = 0.7f;

// Change of a level x (stops, <= 0); same in llf_common.glsl (llfHold).
inline float holdChange(float x, float knee, float amount) noexcept {
    const float d = std::max(x - knee, 0.0f);
    return -amount * d * d / (d + kHoldBend);
}

inline float holdStep(float a, float b, float x) noexcept {
    const float t = std::clamp((x - a) / (b - a), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

// Share of the picture above a level (linear inside a bin).
inline float holdShareAbove(const HoldHistogram& h, float level) noexcept {
    const float at = std::clamp((level - HoldHistogram::kFirst) / HoldHistogram::kStep, 0.0f, float(HoldHistogram::kBins));
    const auto bin = std::min(HoldHistogram::kBins - 1, std::size_t(at));
    float sum = h.share[bin] * (1.0f - std::min(at - float(bin), 1.0f));
    for (std::size_t i = bin + 1; i < HoldHistogram::kBins; ++i) sum += h.share[i];
    return sum;
}

// clip: the level at which the sensor clips.
inline HighlightHold highlightHold(const HoldHistogram& h, float clip) noexcept {
    HighlightHold out{};
    if (!std::isfinite(clip) || clip <= kHoldOver) return out;  // no gain, or no more than exposure's own headroom
    const float area = holdShareAbove(h, kHoldOver);
    float on = holdStep(kHoldAreaFrom, kHoldAreaFull, area);
    if (!(on > 0.0f)) return out;
    on *= 1.0f - holdStep(kHoldClippedFrom, kHoldClippedFull, holdShareAbove(h, clip - kHoldClipMargin) / area);
    // The level the brightest tenth of that area is above.
    float left = 0.1f * area, over = HoldHistogram::kFirst;
    for (std::size_t i = HoldHistogram::kBins; i-- > 0;) {
        if (h.share[i] >= left) {
            over = HoldHistogram::kFirst + (float(i + 1) - left / h.share[i]) * HoldHistogram::kStep;
            break;
        }
        left -= h.share[i];
    }
    over = std::clamp(over, kHoldOver, kHoldMaxOver);
    out.knee = kHoldKnee;
    const float d = over - out.knee;
    out.amount = on * std::clamp((over - kHoldTop) * (d + kHoldBend) / (d * d), 0.0f, 0.9f);
    for (std::size_t i = 0; i < HoldHistogram::kBins; ++i)
        out.shift += h.share[i] * holdChange(HoldHistogram::kFirst + (float(i) + 0.5f) * HoldHistogram::kStep, out.knee, out.amount);
    return out;
}

}  // namespace rawr::local_tone
