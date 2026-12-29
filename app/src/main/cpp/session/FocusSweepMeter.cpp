#include "session/FocusSweepMeter.h"

#include <unistd.h>

#include <algorithm>

#include "geometry/CfaPattern.h"
#include "imaging/Raw16CpuSnapshot.h"
#include "imaging/RawPixelSource.h"

namespace rawrcam::session {

void FocusSweepMeter::setActive(bool on) {
    restart();
    active_.store(on, std::memory_order_relaxed);
}

void FocusSweepMeter::restart() {
    std::lock_guard<std::mutex> lock(mutex_);
    sum_ = low_ = high_ = 0.0;
    frames_ = 0;
}

FocusSweepMeter::Reading FocusSweepMeter::reading() const {
    std::lock_guard<std::mutex> lock(mutex_);
    Reading r;
    r.frames = frames_;
    if (frames_ > 0) r.detail = sum_ / frames_;
    if (r.detail > 0.0) r.spread = (high_ - low_) / r.detail;
    return r;
}

bool FocusSweepMeter::sample(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd,
                             const metadata::FrameMetadataSnapshot& metadata, int* gpuAcquireFenceFd) {
    if (gpuAcquireFenceFd) *gpuAcquireFenceFd = acquireFenceFd;
    if (!needsSample()) return false;
    double detail = 0.0;
    if (!measure(image, ahb, acquireFenceFd, metadata, std::nullopt, gpuAcquireFenceFd, detail)) return false;
    if (detail <= 0.0) return true;
    std::lock_guard<std::mutex> lock(mutex_);
    low_ = frames_ == 0 ? detail : std::min(low_, detail);
    high_ = frames_ == 0 ? detail : std::max(high_, detail);
    sum_ += detail;
    ++frames_;
    return true;
}

bool FocusSweepMeter::measure(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd,
                              const metadata::FrameMetadataSnapshot& metadata,
                              const std::optional<std::array<std::uint32_t, 4>>& rect, int* gpuAcquireFenceFd,
                              double& detail) {
    if (gpuAcquireFenceFd) *gpuAcquireFenceFd = acquireFenceFd;
    if (!image || !ahb || !gpuAcquireFenceFd) return false;
    const auto& camera = metadata.cameraContext;
    if (camera && camera->cfaBlock > 1) return false;
    int32_t imageW = 0, imageH = 0, rowStride = 0;
    const auto format = rawrcam::imaging::rawPixelFormatOf(image);
    if (!format || AImage_getWidth(image, &imageW) != AMEDIA_OK || AImage_getHeight(image, &imageH) != AMEDIA_OK ||
        AImage_getPlaneRowStride(image, 0, &rowStride) != AMEDIA_OK || rowStride <= 0 || imageW < 64 || imageH < 64)
        return false;
    std::uint32_t w = std::min(kSide, std::uint32_t(imageW)) & ~1u, h = std::min(kSide, std::uint32_t(imageH)) & ~1u;
    std::uint32_t x0 = ((std::uint32_t(imageW) - w) / 2) & ~1u, y0 = ((std::uint32_t(imageH) - h) / 2) & ~1u;
    if (rect) {
        x0 = (*rect)[0], y0 = (*rect)[1], w = (*rect)[2], h = (*rect)[3];
        if (w < 64 || h < 64 || x0 + w > std::uint32_t(imageW) || y0 + h > std::uint32_t(imageH)) return false;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    void* address = nullptr;
    if (AHardwareBuffer_lock(ahb, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, acquireFenceFd, nullptr, &address) != 0 || !address)
        return false;  // the fence was not taken: the GPU still waits on it
    const auto blackByPhase = rawrcam::geometry::reorderRggbByCode(metadata.blackLevelPhysicalRggb, cfa_.load());
    crop_.resize(std::size_t(w) * h);
    const rawrcam::imaging::RawPixelSource source{static_cast<const std::uint8_t*>(address), *format,
                                                  std::uint32_t(imageW), std::uint32_t(imageH), std::size_t(rowStride)};
    for (std::uint32_t y = 0; y < h; ++y) {
        const std::uint32_t sy = y0 + y;
        float* out = crop_.data() + std::size_t(y) * w;
        const float b0 = blackByPhase[(sy & 1u) * 2u], b1 = blackByPhase[(sy & 1u) * 2u + 1u];
        if (*format == rawrcam::geometry::RawPixelFormat::Raw16) {
            const auto* row = reinterpret_cast<const std::uint16_t*>(static_cast<const std::uint8_t*>(address) +
                                                                     std::size_t(sy) * std::size_t(rowStride)) + x0;
            for (std::uint32_t x = 0; x < w; x += 2) {
                out[x] = float(row[x]) - b0;
                out[x + 1] = float(row[x + 1]) - b1;
            }
        } else {
            for (std::uint32_t x = 0; x < w; ++x)
                out[x] = float(rawrcam::imaging::readRawPixel(source, x0 + x, sy)) - ((x & 1u) ? b1 : b0);
        }
    }
    int release = -1;
    if (AHardwareBuffer_unlock(ahb, &release) != 0) {
        if (release >= 0) close(release);
        *gpuAcquireFenceFd = -2;
        return false;
    }
    *gpuAcquireFenceFd = release;
    detail = focusDetail(crop_.data(), w, h, grey_);
    return true;
}

}  // namespace rawrcam::session
