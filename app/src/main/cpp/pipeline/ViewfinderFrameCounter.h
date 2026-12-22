#pragma once

#include <atomic>
#include <cstdint>

namespace rawrcam::pipeline {

/**
 * X14U power readout (Dec 22): every viewfinder frame the GPU finished (FrameSubmitCoordinator::retireSlot), counted
 * for the whole process. The app reads it every 2 s and turns the difference into the viewfinder's frame rate.
 */
inline std::atomic<std::uint64_t> gViewfinderFramesCompleted{0};

/**
 * X14U (Dec 22, user: compare without a PC): the live Local tone idle skip from the power card's switch. -1 follows
 * debug.rawr.llf_idle (default on), 0 off, 1 on; read by DynamicRangeStage on every viewfinder frame.
 */
inline std::atomic<int> gLlfIdleSkipOverride{-1};

}  // namespace rawrcam::pipeline
