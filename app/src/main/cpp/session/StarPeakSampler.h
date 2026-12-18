#pragma once
// X14U Night star peaking (Dec 18): reads the loupe area of each viewfinder RAW frame on the CPU while Night's loupe
// is open on a sky plan (never otherwise), averages the frames since the lens last moved (up to ~1.6 s of exposure)
// and measures each star there (StarPeak.h). The session maps the results onto the loupe window.
#include <android/hardware_buffer.h>
#include <media/NdkImage.h>

#include <atomic>
#include <cstdint>
#include <deque>
#include <mutex>
#include <string>
#include <vector>

#include "metadata/FrameMetadataSnapshot.h"
#include "session/StarPeak.h"

namespace rawrcam::session {

class StarPeakSampler {
   public:
    // A region of the RAW frame, pixels (x, y even).
    struct Rect {
        std::uint32_t x = 0, y = 0, w = 0, h = 0;
        bool operator==(const Rect& o) const { return x == o.x && y == o.y && w == o.w && h == o.h; }
    };
    struct Snapshot {
        std::uint64_t seq = 0;
        Rect rect;
        std::uint32_t rawWidth = 0, rawHeight = 0;
        std::vector<starpeak::StarReading> stars;
        starpeak::FocusFit fit;
        float focusD = 0;
        int frames = 0;  // averaged in the latest reading
    };

    void setCfa(std::uint32_t cfa) { cfa_.store(cfa, std::memory_order_relaxed); }
    // On (Night's loupe on a sky plan) with the RAW region under the loupe and the lens position (dioptres, as asked);
    // off clears everything. A new region starts over (the best so far too); a new lens position restarts the average.
    void configure(bool on, const Rect& rect, std::uint32_t rawWidth, std::uint32_t rawHeight, float focusD);
    bool needsSample() const { return active_.load(std::memory_order_relaxed); }
    // On the frame thread, before the frame's GPU submission. gpuAcquireFenceFd: the fence the GPU must wait on (-2:
    // the frame can't be used).
    bool sample(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd, const metadata::FrameMetadataSnapshot& metadata,
                int* gpuAcquireFenceFd);
    Snapshot snapshot() const;

    // Averaged exposure per reading, and the shortest before the first reading after the lens moved.
    static constexpr std::int64_t kWindowNs = 1'600'000'000;
    static constexpr std::int64_t kFirstReadingNs = 600'000'000;
    // Frames arriving this soon after the lens was told to move are skipped (it is still travelling).
    static constexpr std::int64_t kLensSettleNs = 350'000'000;

   private:
    struct Frame {
        std::vector<float> cfa;
        std::int64_t exposureNs = 0;
    };
    void clearWindowLocked();

    std::atomic<std::uint32_t> cfa_{0};
    std::atomic<bool> active_{false};
    mutable std::mutex mutex_;
    Rect rect_;
    std::uint32_t rawWidth_ = 0, rawHeight_ = 0;
    float focusD_ = 0;
    std::int64_t lensMovedAtNs_ = 0;
    std::deque<Frame> window_;
    std::vector<float> sum_;
    std::int64_t sumExposureNs_ = 0;
    std::int64_t lastReadingNs_ = 0;
    std::vector<float> average_;
    starpeak::StarPeakTracker tracker_;
    Snapshot last_;
    std::uint64_t seq_ = 0;
    std::int64_t lastLogNs_ = 0;
    std::string error_;
};

}  // namespace rawrcam::session
