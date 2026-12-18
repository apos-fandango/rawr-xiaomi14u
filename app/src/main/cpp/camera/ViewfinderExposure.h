#pragma once

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>

#include "camera/CameraControlTypes.h"

namespace rawrcam::camera {

// Longest shutter the repeating (viewfinder) request runs. Longer M and rawr S
// shutters run only as a one-shot capture when the shutter is pressed; the
// viewfinder holds this and raises ISO for the difference (render gain covers
// whatever ISO cannot), so it previews the capture's brightness.
inline constexpr int64_t kViewfinderShutterMaxNs = 200'000'000;  // 1/5 s

// X14U Night star focus (Dec 18): while Night's loupe is open on a sky plan, M's viewfinder may run longer frames
// (debug.rawr.star_view_ms; star peaking needs the light: read noise per frame is the limit at 1/5 s). 0 = the cap
// above. Only M's viewfinder pair follows it: captures and rawr AE keep kViewfinderShutterMaxNs.
inline std::atomic<int64_t>& viewfinderManualOverrideNs() {
    static std::atomic<int64_t> value{0};
    return value;
}
inline int64_t viewfinderManualMaxNs() {
    const int64_t o = viewfinderManualOverrideNs().load(std::memory_order_relaxed);
    return o > kViewfinderShutterMaxNs ? o : kViewfinderShutterMaxNs;
}

struct SensorExposurePair {
    int64_t exposureTimeNs = 0;
    int32_t sensitivity = 0;
};

// M's repeating-request pair for the requested (capture) pair.
inline SensorExposurePair viewfinderManualPair(const CameraControlState& s) {
    SensorExposurePair pair{s.requestedExposureTimeNs, s.requestedSensitivity};
    const auto& caps = s.capabilities;
    // The override stays inside what the camera says it can run (the X14U says 1 s).
    const int64_t cap = std::max(kViewfinderShutterMaxNs, std::min(viewfinderManualMaxNs(),
                                                                   caps.exposureTimeMaxNs > 0 ? caps.exposureTimeMaxNs
                                                                                              : kViewfinderShutterMaxNs));
    if (pair.exposureTimeNs <= cap) return pair;
    const double boosted = double(pair.sensitivity) * double(pair.exposureTimeNs) / double(cap);
    pair.sensitivity = int32_t(std::clamp<double>(std::llround(boosted), std::max(1, caps.sensitivityMin),
                                                  std::max(caps.sensitivityMin, caps.sensitivityMax)));
    pair.exposureTimeNs = cap;
    return pair;
}

// True when the requested shutter is longer than the viewfinder runs: a
// capture needs its own one-shot exposure.
inline bool deferredLongExposure(int64_t exposureTimeNs) { return exposureTimeNs > kViewfinderShutterMaxNs; }

}  // namespace rawrcam::camera
