#pragma once
// Star trails (Night TRAILS, Dec 17): frames of a tripod run combined one at a time, as Olympus / OM System's Live
// Composite does ("only new light is added"), so a run can go on for hundreds of frames with constant memory, and the
// result so far can be shown after every frame (the live build-up) or taken at any moment (stop, temperature stop).
//
// Per 2x2 CFA group: a running maximum (the group's four values from its brightest frame, by their summed level) and a
// running sum. The result takes the maximum only where it stands clearly above the average for the frames so far
// (threshold grows with the frame count, as the largest of N noise samples does), else the average: stars draw their
// arcs, the sky background and the ground stay at their averaged, low-noise level instead of being lifted by every
// frame's noise peaks (a plain maximum's grey, grainy sky).
//
// Hot pixels: a pixel standing out alone (its same-colour neighbours and its four different-colour neighbours not
// following it) is counted in each frame; stars move a few pixels a frame, so a pixel found again and again is hot.
// Hot pixels are left out of the result and the preview (replaced from their same-colour neighbours).
//
// Ideas: Live Composite (Olympus / OM System); StarStaX's lighten blending; Sequator's star trails mode. The hot pixel
// test follows the paired finder idea of Paulo's single-photo finder (utalpt/rawr) and Google's Night Sight write-up.
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace rawr::astro_stack {

struct TrailsConfig {
    std::uint32_t width = 0;   // CFA size; both even
    std::uint32_t height = 0;
    float black[4] = {0, 0, 0, 0};  // by 2x2 position (y & 1) * 2 + (x & 1)
    float white = 1023.0f;
    float outputScale = 1.0f;       // output codes = (value + black) * outputScale
    float clipFraction = 0.98f;     // a group whose brightest moment reached this share of white comes out white
    // Colour of each 2x2 position for the preview: 0 red, 1 green, 2 blue.
    int colorAt[4] = {0, 1, 1, 2};
    // How far above the noise of N frames' maximum a group must rise to count as light that passed, in noise sigmas.
    float marginSigma = 1.5f;
    float hotSigma = 6.0f;          // a lone pixel this far above its same-colour neighbours counts as an outlier
    float hotShare = 0.3f;          // ...in this share of the frames (and at least 3) is hot
    // Trail colour taken over this many 2x2 groups around (0 = each group's own). A star's light falls on different
    // colour sites from frame to frame, so one group's colour is noisy (speckled trails, user's run Dec 17); each trail
    // group keeps its own brightness and takes the colour of the trail light around it. Off by default (Dec 18, user:
    // the trails look more pixelated with it: each group's four sites then share one shape); adb debug.rawr.trails_colour.
    std::uint32_t colourRadius = 0;
    std::uint32_t threads = 0;      // 0 = hardware concurrency
};

struct TrailsResult {
    std::vector<std::uint16_t> cfa;  // width * height
    std::uint32_t frames = 0;
    std::uint32_t hotPixels = 0;
    std::uint32_t trailGroups = 0;   // 2x2 groups taken from the maximum
    std::uint32_t clippedOut = 0;    // pixels written at full scale
    float noise = 0;                 // one frame's noise (codes above black)
    float thresholdSigma = 0;        // the rise a group needed, in sigmas of its summed noise
    double ms = 0;
};

struct TrailsPreview {
    std::uint32_t width = 0, height = 0;
    std::vector<std::uint8_t> rgba;  // sRGB, 4 bytes a pixel
    float gain = 0;                  // the brightness used (auto unless given)
    double ms = 0;
};

using TrailsLog = std::function<void(const std::string&)>;

class TrailsStack {
public:
    explicit TrailsStack(const TrailsConfig& config, TrailsLog log = {});
    ~TrailsStack();
    TrailsStack(const TrailsStack&) = delete;
    TrailsStack& operator=(const TrailsStack&) = delete;

    // One frame, width * height codes. The frame can be dropped afterwards. Returns the milliseconds it took.
    double add(const std::uint16_t* frame);
    std::uint32_t frames() const;
    std::uint32_t hotPixels() const;
    float noise() const;

    // The result for the frames so far (the run goes on). Throws when no frame was added.
    TrailsResult render() const;
    // The live build-up: the result so far, at most maxWidth wide (whole 2x2 groups averaged), white balanced
    // (wbGains by 2x2 position), brightness `gain` (relative to white; <= 0 = auto: the sky's median to a dark grey).
    TrailsPreview preview(std::uint32_t maxWidth, const float wbGains[4], float gain = 0) const;

private:
    struct State;
    std::unique_ptr<State> s_;
};

}  // namespace rawr::astro_stack
