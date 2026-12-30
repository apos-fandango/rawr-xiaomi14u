#pragma once
// Astro > MILKY WAY (Dec 30, user: "can we add off/gentle/medium/strong options"): how bright the band comes out in the
// Stars JPEG (native/astro_stack Look.h, milkyWayLift), 0 = off. Set at the shutter press, read when the frames merge.
#include <atomic>

namespace rawrcam::capture::multiframe {
inline std::atomic<float> gAstroMilkyWay{8.0f};
}  // namespace rawrcam::capture::multiframe
