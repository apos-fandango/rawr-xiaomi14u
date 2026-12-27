#include "encoding/dng/DngCaptureWriter.h"
#include "diagnostics/timing/CaptureStageTimer.h"

#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <tinydng.h>
#include <unistd.h>

#include <cerrno>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "develop/HotPixelConceal.h"
#include "develop/HotPixelLearn.h"
#include "develop/HotPixelMemory.h"
#include "encoding/dng/DngMetadataAdapter.h"
#include "encoding/dng/DngThumbnail.h"

namespace rawrcam::encoding::dng {
namespace {
// Seekable-fd sink for the TinyDNG streaming writer. Coalesces the many
// small encoder/header writes into 1MB pwrite batches; large strips bypass
// the buffer. Each DNG byte is written exactly once, in increasing offset
// order, except the final header patch at offset 0 (which flushes first).
class FdWriteIo {
   public:
    explicit FdWriteIo(int fd) : fd_(fd) { buffer_.reserve(kBufferBytes); }

    static size_t writeThunk(tinydng_write_io* io, uint64_t off, const void* data, size_t len) {
        return static_cast<FdWriteIo*>(io->backend)->write(off, data, len);
    }
    static uint64_t sizeThunk(tinydng_write_io* io) { return static_cast<FdWriteIo*>(io->backend)->highWater(); }
    tinydng_write_io io() {
        tinydng_write_io out{};
        out.write = &FdWriteIo::writeThunk;
        out.size = &FdWriteIo::sizeThunk;
        out.close = nullptr;
        out.backend = this;
        return out;
    }

    size_t write(uint64_t off, const void* data, size_t len) {
        if (len == 0) return 0;
        if (!buffer_.empty() && off != pos_ && !flush()) return 0;
        if (len >= kBufferBytes && buffer_.empty()) {
            if (!writeAll(off, data, len)) return 0;
            pos_ = off + len;
            highWater_ = std::max(highWater_, pos_);
            return len;
        }
        if (buffer_.empty() && off != pos_) {
            // Small non-sequential write (the final header patch): direct.
            if (!writeAll(off, data, len)) return 0;
            pos_ = off + len;
            highWater_ = std::max(highWater_, pos_);
            return len;
        }
        if (buffer_.size() + len > kBufferBytes && !flush()) return 0;
        if (buffer_.empty()) {
            bufOff_ = off;
        } else if (off != pos_) {
            return 0;
        }
        const auto* bytes = static_cast<const uint8_t*>(data);
        buffer_.insert(buffer_.end(), bytes, bytes + len);
        pos_ = off + len;
        highWater_ = std::max(highWater_, pos_);
        return len;
    }
    bool flush() {
        if (buffer_.empty()) return true;
        const bool ok = writeAll(bufOff_, buffer_.data(), buffer_.size());
        buffer_.clear();
        return ok;
    }
    uint64_t highWater() const { return highWater_; }
    double pwriteMs() const { return pwriteMs_; }

   private:
    static constexpr size_t kBufferBytes = 1u << 20;
    bool writeAll(uint64_t off, const void* data, size_t len) {
        const auto* p = static_cast<const uint8_t*>(data);
        size_t remaining = len;
        uint64_t cur = off;
        while (remaining > 0) {
#ifndef NDEBUG
            const double writeBegin = diagnostics::captureMonoMs();
#endif
            const ssize_t n = ::pwrite(fd_, p, remaining, static_cast<off_t>(cur));
#ifndef NDEBUG
            const int writeErrno = errno;
            pwriteMs_ += diagnostics::captureMonoMs() - writeBegin;
            errno = writeErrno;
#endif
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) return false;
            p += static_cast<size_t>(n);
            cur += static_cast<uint64_t>(n);
            remaining -= static_cast<size_t>(n);
        }
        return true;
    }
    double pwriteMs_ = 0.0;
    int fd_ = -1;
    uint64_t pos_ = 0;
    uint64_t highWater_ = 0;
    uint64_t bufOff_ = 0;
    std::vector<uint8_t> buffer_;
};

// X14U: debug.rawr.dng_thumb 0 leaves the embedded thumbnail out (default on).
bool thumbnailEnabled() {
    char value[PROP_VALUE_MAX] = {};
    return !(__system_property_get("debug.rawr.dng_thumb", value) > 0 && value[0] == '0');
}

// Dec 27 (user): the hot pixel search of a photo that has no JPEG to do it. One at a time: DNG-only photos are written
// up to three side by side, and the search takes every core for a moment. Never costs the DNG.
void learnHotPixels(const rawrcam::imaging::RawSnapshot& frame) {
    const auto& m = frame.metadata;
    if (!m.cameraContext || !m.hotPixelMap.empty() || frame.raw16.empty() ||
        frame.width * sizeof(uint16_t) != frame.packedRowStrideBytes)
        return;
    if (!rawrcam::develop::hotPixelRule().on &&
        !rawrcam::develop::HotPixelMemory::teachArmed(rawrcam::develop::HotPixelMemory::filesDir()))
        return;
    static std::mutex one;
    std::lock_guard<std::mutex> lock(one);
    try {
        const auto start = std::chrono::steady_clock::now();
        float black = 0.0f;
        for (const float b : m.blackLevelPhysicalRggb) black += b * 0.25f;
        const auto& camera = *m.cameraContext;
        const std::string mapKey = camera.lensId.empty() ? camera.cameraId : camera.lensId;
        const auto candidates = rawrcam::develop::findStandoutCandidates(frame.raw16, frame.width, frame.height, black,
                                                                         m.effectiveWhiteLevel);
        const auto known = rawrcam::develop::learnHotPixelsFromPhoto(rawrcam::develop::HotPixelMemory::filesDir(), mapKey,
                                                                     frame.raw16, frame.width, frame.height, black,
                                                                     m.effectiveWhiteLevel, candidates);
        __android_log_print(ANDROID_LOG_INFO, "RawrCamNative",
                            "DNG_HOT_LEARN requestId=%llu lens=%s candidates=%zu learned=%zu ms=%.0f",
                            static_cast<unsigned long long>(frame.requestId), mapKey.c_str(), candidates.size() / 2,
                            known.size() / 2,
                            std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count());
    } catch (...) {
    }
}

std::string errorText(const tinydng_error& e) {
    return e.message[0] ? std::string("tinydng: ") + e.message : std::string("tinydng_write_failed");
}
}  // namespace

DngCaptureWriter::~DngCaptureWriter() { joinWorker(); }

bool DngCaptureWriter::busy() const noexcept {
    std::lock_guard<std::mutex> lock(mutex_);
    return busy_;
}

bool DngCaptureWriter::start(std::shared_ptr<const rawrcam::imaging::RawSnapshot> frame, DngCaptureContext context) {
    // A rejected request closes its destination as context goes out of scope.
    if (!frame || !context.outputFd.valid()) return false;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (busy_ || completion_) return false;
        busy_ = true;
    }
    try {
        worker_ = std::thread([this, frame = std::move(frame), context = std::move(context)]() mutable {
            // Background priority: file encoding must never preempt camera or
            // preview threads, especially on throttled silicon.
            ::setpriority(PRIO_PROCESS, 0, 10);
            diagnostics::CaptureStageTimer dngTiming("dng_encode_write_and_fsync", frame->requestId);
            CAPTURE_TIMING_LOG( "DNG_BEGIN requestId=%llu name=%s raw=%ux%u",
                static_cast<unsigned long long>(frame->requestId), context.displayName.c_str(), frame->width, frame->height);
            DngWriteCompletion done{};
            done.requestId = frame->requestId;
            done.displayName = context.displayName;
            const int fd = context.outputFd.get();
#ifndef NDEBUG
            double pwriteMs = 0.0;
#endif
            try {
                if (context.learnHotPixels) learnHotPixels(*frame);
                diagnostics::CaptureStageTimer metadataTiming("dng_metadata_adapt", frame->requestId);
                std::string adaptError;
                auto params = makeTinyDngWriteParams(*frame, context, &adaptError);
                metadataTiming.finish();
                if (!params) {
                    done.error = "metadata_adapter: " + adaptError;
                } else {
                    params->rebind();
                    if (params->dngHotPixelsFixed)
                        CAPTURE_TIMING_LOG("DNG_HOT_PIXELS requestId=%llu fixed=%zu",
                            static_cast<unsigned long long>(frame->requestId), params->dngHotPixelsFixed);
                    // X14U (Nov 26): embedded JPEG thumbnail (IFD1) so Google Photos / galleries show the shot.
                    std::vector<uint8_t> thumbJpeg;
                    if (thumbnailEnabled()) {
                        [[maybe_unused]] const auto thumbStart = std::chrono::steady_clock::now();
                        uint32_t tw = 0, th = 0;
                        const auto rgb = makeDngThumbnailRgb(*params, 512, &tw, &th);
                        if (!rgb.empty()) thumbJpeg = encodeThumbnailJpeg(rgb, tw, th, 85);
                        if (!thumbJpeg.empty()) {
                            params->image.thumbnail_jpeg = thumbJpeg.data();
                            params->image.thumbnail_jpeg_size = thumbJpeg.size();
                            params->image.thumbnail_width = tw;
                            params->image.thumbnail_height = th;
                        }
                        CAPTURE_TIMING_LOG("DNG_THUMB requestId=%llu size=%ux%u bytes=%zu ms=%.1f",
                            static_cast<unsigned long long>(frame->requestId), tw, th, thumbJpeg.size(),
                            std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - thumbStart).count());
                    }
                    diagnostics::CaptureStageTimer writeTiming("dng_encode_and_write", frame->requestId);
                    const auto writeStart = std::chrono::steady_clock::now();
                    tinydng_error err{};
                    tinydng_config cfg{};
                    tinydng_context* tctx = tinydng_context_create(&cfg, &err);
                    if (!tctx) {
                        done.error = errorText(err);
                    } else {
                        FdWriteIo fdio(fd);
                        tinydng_write_io io = fdio.io();
                        tinydng_writer* writer = nullptr;
                        tinydng_status st = tinydng_writer_create(tctx, io, &params->image, &params->options,
                                                                  &params->tiling, &writer, &err);
                        uint64_t endBytes = 0;
                        if (st != TINYDNG_OK) {
                            done.error = errorText(err);
                        } else {
                            st = writeTinyDngPayload(writer, *params, &err);
                            if (st == TINYDNG_OK) st = tinydng_writer_finish(writer, &err);
                            if (st != TINYDNG_OK) {
                                done.error = errorText(err);
                            } else if (!fdio.flush()) {
                                done.error = "output: failed writing buffered DNG bytes";
                            } else {
                                endBytes = fdio.highWater();
                            }
                        }
                        if (done.error.empty()) {
                            // Compressed payloads vary in size; drop any stale
                            // tail when the fd is reused (MediaStore).
                            if (::ftruncate(fd, static_cast<off_t>(endBytes)) != 0) {
                                done.error = "ftruncate failed: " + std::string(std::strerror(errno));
                            } else {
                                done.fileBytes = endBytes;
                            }
                        }
#ifndef NDEBUG
                        pwriteMs = fdio.pwriteMs();
#endif
                        tinydng_context_destroy(tctx);
                    }
                    writeTiming.finish();
                    const auto writeEnd = std::chrono::steady_clock::now();
                    done.writeMs = std::chrono::duration<double, std::milli>(writeEnd - writeStart).count();
                    if (done.error.empty() && done.fileBytes == 0) {
                        struct stat stbuf{};
                        if (::fstat(fd, &stbuf) == 0 && stbuf.st_size >= 0)
                            done.fileBytes = static_cast<uint64_t>(stbuf.st_size);
                    }
                    if (done.error.empty()) {
                        diagnostics::CaptureStageTimer syncTiming("dng_fsync", frame->requestId);
                        const auto fsyncStart = std::chrono::steady_clock::now();
                        if (::fsync(fd) != 0) done.error = "fsync failed: " + std::string(std::strerror(errno));
                        const auto fsyncEnd = std::chrono::steady_clock::now();
                        done.fsyncMs = std::chrono::duration<double, std::milli>(fsyncEnd - fsyncStart).count();
                    }
                    // (fileBytes fallback above covers unexpected paths; the
                    // primary value is the writer high-water mark.)
                }
            } catch (const std::exception& error) {
                done.error = error.what();
            } catch (...) {
                done.error = "dng_encoding_failed";
            }
            // Closed explicitly: a failed close can mean lost data on some file systems.
            if (::close(context.outputFd.release()) != 0 && done.error.empty())
                done.error = "close failed: " + std::string(std::strerror(errno));
            done.success = done.error.empty();
            CAPTURE_TIMING_LOG(
                "DNG_TIMING requestId=%llu name=%s writeMs=%.3f pwriteMs=%.3f nonPwriteMs=%.3f fsyncMs=%.3f bytes=%llu success=%d",
                static_cast<unsigned long long>(frame->requestId), done.displayName.c_str(), done.writeMs, pwriteMs,
                std::max(0.0, done.writeMs - pwriteMs), done.fsyncMs,
                static_cast<unsigned long long>(done.fileBytes), done.success ? 1 : 0);
            std::lock_guard<std::mutex> lock(mutex_);
            completion_ = std::move(done);
            busy_ = false;
        });
    } catch (...) {
        // The unstarted closure, which owns the destination, has already closed it.
        std::lock_guard<std::mutex> lock(mutex_);
        busy_ = false;
        return false;
    }
    return true;
}

std::optional<DngWriteCompletion> DngCaptureWriter::pollCompletion() {
    std::optional<DngWriteCompletion> out;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!completion_) return std::nullopt;
        out = std::move(completion_);
        completion_.reset();
    }
    joinWorker();
    return out;
}

void DngCaptureWriter::joinWorker() {
    if (worker_.joinable()) worker_.join();
}

}  // namespace rawrcam::encoding::dng
