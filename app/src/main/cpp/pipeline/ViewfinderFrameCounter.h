#pragma once

#include <atomic>
#include <cstdint>

namespace rawrcam::pipeline {

/**
 * X14U power readout (Dec 22): every viewfinder frame the GPU finished (FrameSubmitCoordinator::retireSlot), counted
 * for the whole process. The app reads it every 2 s and turns the difference into the viewfinder's frame rate.
 */
inline std::atomic<std::uint64_t> gViewfinderFramesCompleted{0};

}  // namespace rawrcam::pipeline
