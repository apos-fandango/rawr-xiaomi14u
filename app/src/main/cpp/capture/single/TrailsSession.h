#pragma once
// Night STAR TRAILS (Dec 17): a run of ordinary long-exposure stills, one at a time; while the session is armed each
// still's RAW is also added to a running combine (native/astro_stack TrailsStack) as soon as it is ready, and a
// screen-size preview of the result so far is made for the live build-up (Live Composite idea, OM System).
// At the end the app asks for the result: the next still request adopts it (as a Burst pre-capture frame is adopted)
// and goes through the normal DNG / JPEG outputs.
#include <cstdint>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <vector>

#include "capture/single/SingleFrameCaptureTypes.h"

namespace rawr::astro_stack {
class TrailsStack;
}

namespace rawrcam::capture {

class TrailsSession {
public:
    static TrailsSession& instance();

    // A new run: frames of this exposure (a frame more than 10% off, e.g. a viewfinder frame taken by mistake, is
    // refused); previews at most previewWidth wide.
    void arm(int64_t frameExposureNs, uint32_t previewWidth);
    void disarm();
    bool armed() const;

    // A still's RAW is ready (any still: only the armed run's long frames are taken). True when added; an added frame
    // also gets the lens's built-in falloff as its shading map (BuiltinFalloff.h).
    bool offer(const SingleFrameSnapshot& snapshot);

    // The latest preview: false when none (or no newer than `sinceVersion`).
    struct Preview {
        uint32_t width = 0, height = 0, frames = 0, version = 0;
        std::vector<uint8_t> rgba;
    };
    bool preview(uint32_t sinceVersion, Preview& out) const;

    struct Status {
        uint32_t frames = 0, refused = 0, hotPixels = 0;
        double lastAddMs = 0;
        bool resultPending = false;  // requested, not yet taken by a still
    };
    Status status() const;

    // The run is over: the next still request takes the result (false when no frame was added).
    bool requestResult();
    std::optional<SingleFrameSnapshot> takeResult();

private:
    TrailsSession() = default;
    mutable std::mutex mutex_;
    bool armed_ = false;
    bool resultRequested_ = false;
    int64_t frameExposureNs_ = 0;
    uint64_t runFirstNs_ = 0, runLastNs_ = 0;  // the first frame's start, the last one's end
    uint32_t previewWidth_ = 960;
    std::unique_ptr<rawr::astro_stack::TrailsStack> stack_;
    SingleFrameSnapshot template_{};  // the latest frame without its pixels (metadata, colour, tone)
    uint32_t width_ = 0, height_ = 0;
    bool flatLogged_ = false;
    float black_[4] = {0, 0, 0, 0};
    float wb_[4] = {1, 1, 1, 1};
    Status status_{};
    Preview preview_{};
};

}  // namespace rawrcam::capture
