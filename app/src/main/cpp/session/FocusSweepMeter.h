#pragma once
// X14U Focus check (Dec 29, user's infinity test): the sharpness of the RAW middle, frame by frame, while Rawr moves
// the lens through known positions (Settings -> Debug -> Focus check). Off otherwise.
#include <android/hardware_buffer.h>
#include <media/NdkImage.h>

#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <optional>
#include <vector>

#include "metadata/FrameMetadataSnapshot.h"
#include "session/FocusDetail.h"

namespace rawrcam::session {

class FocusSweepMeter {
   public:
    struct Reading {
        double detail = 0.0;  // mean over the frames
        double spread = 0.0;  // highest minus lowest, over the mean: shake or a moving scene
        int frames = 0;
    };
    static constexpr std::uint32_t kSide = 1024;  // the middle of the RAW frame, pixels

    void setCfa(std::uint32_t cfa) { cfa_.store(cfa, std::memory_order_relaxed); }
    void setActive(bool on);
    bool needsSample() const { return active_.load(std::memory_order_relaxed); }
    // Start a new reading with the frames from now on.
    void restart();
    Reading reading() const;
    // As StarPeakSampler::sample: on the frame thread, before the frame's GPU submission.
    bool sample(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd, const metadata::FrameMetadataSnapshot& metadata,
                int* gpuAcquireFenceFd);
    // One frame's detail in a part of it (x, y, width, height, even; none = the middle). False: the frame couldn't be
    // read; the fence out-parameter is as sample's. Also the far check's (FarFocusCheck.h).
    bool measure(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd, const metadata::FrameMetadataSnapshot& metadata,
                 const std::optional<std::array<std::uint32_t, 4>>& rect, int* gpuAcquireFenceFd, double& detail);

   private:
    std::atomic<std::uint32_t> cfa_{0};
    std::atomic<bool> active_{false};
    mutable std::mutex mutex_;
    std::vector<float> crop_, grey_;
    double sum_ = 0.0, low_ = 0.0, high_ = 0.0;
    int frames_ = 0;
};

}  // namespace rawrcam::session
