#include "session/StarPeakSampler.h"

#include <sys/system_properties.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>

#include "diagnostics/logging/NativeLog.h"
#include "geometry/CfaPattern.h"
#include "imaging/Raw16CpuSnapshot.h"
#include "imaging/RawPixelSource.h"

namespace rawrcam::session {
namespace {
std::int64_t nowNs() {
    return std::int64_t(
        std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count());
}
// adb switch: debug.rawr.star_snr = the signal to noise a star needs for a ring (default 30).
starpeak::StarPeakParams paramsFromProps() {
    starpeak::StarPeakParams p;
    char value[PROP_VALUE_MAX] = {};
    if (__system_property_get("debug.rawr.star_snr", value) > 0) {
        const float v = std::strtof(value, nullptr);
        if (v >= 3.0f && v <= 500.0f) p.ringSnr = v;
    }
    return p;
}
}  // namespace

void StarPeakSampler::clearWindowLocked() {
    window_.clear();
    sum_.clear();
    sumExposureNs_ = 0;
}

void StarPeakSampler::configure(bool on, const Rect& rect, std::uint32_t rawWidth, std::uint32_t rawHeight, float focusD) {
    std::lock_guard<std::mutex> lock(mutex_);
    const bool usable = on && rect.w >= 64 && rect.h >= 64;
    if (!usable) {
        if (active_.load()) LOGI("STAR_PEAK off readings=%d", tracker_.measurements());
        active_.store(false);
        clearWindowLocked();
        tracker_.reset();
        last_ = {};
        rect_ = {};
        return;
    }
    const bool wasActive = active_.load();
    if (!wasActive || !(rect == rect_) || rawWidth != rawWidth_ || rawHeight != rawHeight_) {
        // A new spot (or a new start): everything over, the best so far too.
        if (!wasActive) tracker_ = starpeak::StarPeakTracker(paramsFromProps());
        else tracker_.reset();
        clearWindowLocked();
        last_ = {};
        rect_ = rect;
        rawWidth_ = rawWidth;
        rawHeight_ = rawHeight;
        focusD_ = focusD;
        lensMovedAtNs_ = nowNs();
        LOGI("STAR_PEAK on rect=%u,%u %ux%u raw=%ux%u focusD=%.3f ringSnr=%.0f", rect.x, rect.y, rect.w, rect.h, rawWidth,
             rawHeight, double(focusD), double(tracker_.params().ringSnr));
    } else if (std::fabs(focusD - focusD_) > 1e-4f) {
        // The lens moves: its frames from now on only (the best so far stays).
        focusD_ = focusD;
        lensMovedAtNs_ = nowNs();
        clearWindowLocked();
        tracker_.lensMoved();
    }
    active_.store(true);
}

bool StarPeakSampler::sample(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd,
                             const metadata::FrameMetadataSnapshot& metadata, int* gpuAcquireFenceFd) {
    if (gpuAcquireFenceFd) *gpuAcquireFenceFd = acquireFenceFd;
    if (!active_.load() || !image || !ahb || !gpuAcquireFenceFd) return false;
    std::lock_guard<std::mutex> lock(mutex_);
    const auto& camera = metadata.cameraContext;
    if (camera && camera->cfaBlock > 1) return false;  // quad-Bayer RAW: not this measure
    const std::int64_t now = nowNs();
    if (now - lensMovedAtNs_ < kLensSettleNs) return false;
    int32_t imageW = 0, imageH = 0, rowStride = 0;
    const auto format = rawrcam::imaging::rawPixelFormatOf(image);
    if (!format || AImage_getWidth(image, &imageW) != AMEDIA_OK || AImage_getHeight(image, &imageH) != AMEDIA_OK ||
        AImage_getPlaneRowStride(image, 0, &rowStride) != AMEDIA_OK || rowStride <= 0) {
        error_ = "layout";
        return false;
    }
    if (std::uint32_t(imageW) != rawWidth_ || std::uint32_t(imageH) != rawHeight_ || rect_.x + rect_.w > rawWidth_ ||
        rect_.y + rect_.h > rawHeight_) {
        error_ = "size";
        return false;
    }
    void* address = nullptr;
    if (AHardwareBuffer_lock(ahb, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, acquireFenceFd, nullptr, &address) != 0 ||
        !address) {
        error_ = "lock";
        return false;  // the fence was not taken: the GPU still waits on it
    }
    // Black per CFA position (the rect starts on an even pixel, so the frame's phases hold).
    const auto blackByPhase = rawrcam::geometry::reorderRggbByCode(metadata.blackLevelPhysicalRggb, cfa_.load());
    Frame frame;
    frame.exposureNs = std::max<std::int64_t>(metadata.exposureTimeNs, 1);
    frame.cfa.resize(std::size_t(rect_.w) * rect_.h);
    const rawrcam::imaging::RawPixelSource source{static_cast<const std::uint8_t*>(address), *format,
                                                  std::uint32_t(imageW), std::uint32_t(imageH), std::size_t(rowStride)};
    for (std::uint32_t y = 0; y < rect_.h; ++y) {
        const std::uint32_t sy = rect_.y + y;
        float* out = frame.cfa.data() + std::size_t(y) * rect_.w;
        const float b0 = blackByPhase[(sy & 1u) * 2u], b1 = blackByPhase[(sy & 1u) * 2u + 1u];
        if (*format == rawrcam::geometry::RawPixelFormat::Raw16) {
            const auto* row = reinterpret_cast<const std::uint16_t*>(static_cast<const std::uint8_t*>(address) +
                                                                     std::size_t(sy) * std::size_t(rowStride)) + rect_.x;
            for (std::uint32_t x = 0; x < rect_.w; x += 2) {
                out[x] = float(row[x]) - b0;
                out[x + 1] = float(row[x + 1]) - b1;
            }
        } else {
            for (std::uint32_t x = 0; x < rect_.w; ++x)
                out[x] = float(rawrcam::imaging::readRawPixel(source, rect_.x + x, sy)) - ((x & 1u) ? b1 : b0);
        }
    }
    int release = -1;
    const int unlocked = AHardwareBuffer_unlock(ahb, &release);
    if (unlocked != 0) {
        if (release >= 0) close(release);
        *gpuAcquireFenceFd = -2;
        error_ = "unlock";
        return false;
    }
    *gpuAcquireFenceFd = release;

    // The running sum of the frames since the lens moved, up to kWindowNs of exposure (the oldest drop out).
    if (sum_.size() != frame.cfa.size()) {
        clearWindowLocked();
        sum_.assign(frame.cfa.size(), 0.0f);
    }
    for (std::size_t i = 0; i < sum_.size(); ++i) sum_[i] += frame.cfa[i];
    sumExposureNs_ += frame.exposureNs;
    window_.push_back(std::move(frame));
    while (window_.size() > 1 && sumExposureNs_ - window_.front().exposureNs >= kWindowNs) {
        const auto& old = window_.front().cfa;
        for (std::size_t i = 0; i < sum_.size(); ++i) sum_[i] -= old[i];
        sumExposureNs_ -= window_.front().exposureNs;
        window_.pop_front();
    }
    // A reading: enough light since the lens moved, and not more often than ~3 a second.
    if (sumExposureNs_ < kFirstReadingNs || now - lastReadingNs_ < 300'000'000) return true;
    lastReadingNs_ = now;
    // The average of the window (the viewfinder's exposure stays put while the loupe is open).
    const float n = float(window_.size());
    average_.resize(sum_.size());
    for (std::size_t i = 0; i < sum_.size(); ++i) average_[i] = sum_[i] / n;
    const float clip = std::max(0.0f, metadata.effectiveWhiteLevel - blackByPhase[0]);
    tracker_.measure(average_.data(), int(rect_.w), int(rect_.h), clip, focusD_);
    last_.seq = ++seq_;
    last_.rect = rect_;
    last_.rawWidth = rawWidth_;
    last_.rawHeight = rawHeight_;
    last_.stars = tracker_.stars();
    last_.fit = tracker_.fit();
    last_.focusD = focusD_;
    last_.frames = int(window_.size());
    if (now - lastLogNs_ > 2'000'000'000) {
        lastLogNs_ = now;
        int rings = 0;
        float maxSnr = 0;
        for (const auto& s : last_.stars) {
            maxSnr = std::max(maxSnr, s.snr);
            if (s.ring) ++rings;
        }
        const auto& f = last_.fit;
        LOGI("STAR_PEAK reading=%d frames=%d exposureMs=%lld focusD=%.3f bg=%.1f noise=%.2f detected=%d rings=%d "
             "maxSnr=%.1f fit=%d d0=%.3f err=%.3f points=%d stars=%d range=%.3f..%.3f error=%s",
             tracker_.measurements(), last_.frames, (long long)(sumExposureNs_ / 1'000'000), double(focusD_),
             double(tracker_.background()), double(tracker_.noise()), tracker_.detected(), rings, double(maxSnr),
             f.valid ? 1 : 0, double(f.d0), double(f.errD), f.points, f.stars, double(f.minD), double(f.maxD),
             error_.c_str());
    }
    return true;
}

StarPeakSampler::Snapshot StarPeakSampler::snapshot() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return last_;
}

}  // namespace rawrcam::session
