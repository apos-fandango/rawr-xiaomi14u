#pragma once

#include <cmath>
#include <cstdint>
#include <optional>

namespace rawrcam::camera {

/**
 * The ISO a frame with AE off really ran at, on the request's scale ([reportedPerRequest] 0 = unknown). It is what was
 * asked for, unless the camera reports another one. X14U (Dec 27, user's 24 fps take, half a stop brighter for three
 * frames): the first frames after the camera's streams restart still run the previous ISO, and say so.
 */
[[nodiscard]] inline double realizedRequestIso(double requested, double reported, double reportedPerRequest) {
    if (!(reported > 0.0) || !(reportedPerRequest > 0.0)) return requested;
    const double realized = reported / reportedPerRequest;
    // Closer than this is the two scales' rounding.
    return std::abs(realized - requested) <= 0.03 * requested ? requested : realized;
}

/** How many ISO the camera reports per ISO asked for, learned from frames whose request set the ISO. */
class SensitivityScale {
   public:
    [[nodiscard]] std::optional<double> ratio() const { return ratio_; }
    void seed(double ratio) {
        if (!ratio_ && std::isfinite(ratio) && ratio > 0.0) ratio_ = ratio;
    }
    void observe(int32_t requested, int32_t reported) {
        if (requested <= 0 || reported <= 0) return;
        const double seen = double(reported) / double(requested);
        if (!ratio_ || near(seen, *ratio_)) {
            ratio_ = seen;
            agreeing_ = 0;
            return;
        }
        // Another scale, or a frame still on an earlier ISO (realizedRequestIso)? Only a scale holds when the ISO
        // changes, or for longer than those few frames.
        if (agreeing_ == 0 || !near(seen, candidate_)) {
            candidate_ = seen;
            candidateIso_ = requested;
            agreeing_ = 0;
        }
        ++agreeing_;
        const bool isoMoved = std::abs(double(requested) / double(candidateIso_) - 1.0) > 0.1;
        if (isoMoved || agreeing_ >= kFrames) {
            ratio_ = seen;
            agreeing_ = 0;
        }
    }

    static constexpr int kFrames = 8;

   private:
    static bool near(double a, double b) { return std::abs(a / b - 1.0) <= 0.03; }
    std::optional<double> ratio_;
    double candidate_ = 0.0;
    int32_t candidateIso_ = 0;
    int agreeing_ = 0;
};

}  // namespace rawrcam::camera
