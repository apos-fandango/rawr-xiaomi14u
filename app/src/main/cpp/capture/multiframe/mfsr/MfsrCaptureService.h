#pragma once
#include <rawr/raw_gpu_pipeline/AndroidBurstCoordinator.h>
#include <rawr/raw_gpu_pipeline/RextureFrameScorer.h>
#include <spektrafilm/SpektraFilm.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>

#include "capture/CaptureRequest.h"
#include "capture/multiframe/MultiframeBaseFrame.h"
#include "capture/multiframe/MultiframeTuning.h"
#include "capture/multiframe/MultiframeWorkItem.h"
#include "capture/multiframe/SharedCompletionMailbox.h"
#include "develop/render/StillImageRenderer.h"
#include "encoding/dng/DngCaptureContext.h"
#include "encoding/jpeg/JpegCaptureContext.h"
#include "vulkan/VulkanContext.h"

struct AAssetManager;

namespace rawrcam::capture::multiframe {

// Owns the background burst lifecycle: warmup, worker thread + queue,
// completion mailboxes, and the GPU burst coordinator. Previously scattered
// across FrameSubmitCoordinator (threads, mutexes, deques, warmup).
// The realtime coordinator keeps only frame pairing/submit and the live
// MultiframeFrameRing; shutter calls below preserve the two-phase prepare→start
// contract (prepare returns the exact frozen count for MediaStore naming).
class MfsrCaptureService {
   public:
    MfsrCaptureService(rawrcam::vulkan::VulkanContext& vulkan, std::mutex& queue0Mutex, std::string filesDir);
    ~MfsrCaptureService();

    MfsrCaptureService(const MfsrCaptureService&) = delete;
    MfsrCaptureService& operator=(const MfsrCaptureService&) = delete;

    struct Geometry {
        std::uint32_t rawWidth = 0;
        std::uint32_t rawHeight = 0;
        std::uint32_t cfa = 0;
    };

    // (Re)configure for a camera session: reset worker state and kick a
    // delayed warmup of burst pipelines + arena. Safe to call repeatedly.
    void configure(const Geometry& geometry, bool warmEnabled);
    void reset() noexcept;

    bool isWorkerActive() const noexcept { return workerActive_; }
    // X14U (Dec 23, 25): called on every viewfinder frame; frees the merge arena and the still engines (~1.05 GB) when
    // the phone runs short of memory a minute after the last merge, or after ten minutes without one.
    void releaseIdleArena() noexcept;
    // Bursts not yet saved: they may still pin camera images (full-size bursts) or wait for
    // post-shutter bracket frames. Once saved, merging needs no camera.
    bool spoolingActive() const noexcept { return spooling_.load(std::memory_order_acquire) != 0; }

    // Enqueue frozen capture for background processing. Returns request id,
    // or 0 when storage admission fails. The service closes FDs on rejection.
    std::uint64_t start(std::unique_ptr<PendingMultiframeCapture> capture,
                        rawrcam::encoding::dng::DngCaptureContext baseDng,
                        rawrcam::encoding::dng::DngCaptureContext mergedDng,
                        rawrcam::capture::JpegCaptureRequest mergedJpeg, bool dumpRzslRequested,
                        tonemap::TonemapParams frozenTonemap, rawrcam::capture::multiframe::MultiframeTuning tuning,
                        rawrcam::capture::multiframe::MultiframeBaseFrameMode baseFrameMode, bool filmEnabled,
                        const spektrafilm_native::FilmLook& filmLook);

    std::string pollDngCompletion();
    std::string pollJpegCompletion();
    // APK asset access for the merged-still film engine's tables. Safe any time.
    void setFilmAssetManager(AAssetManager* assetManager) noexcept { filmAssetManager_ = assetManager; }
    // Persistent render engines toggle (Settings > Experimental > Persistent
    // Engine). Safe any time; takes effect on the next capture at the latest.
    // Default off preserves per-capture rebuilds exactly.
    void setPersistentEngineEnabled(bool enabled) noexcept {
        persistentEngineEnabled_ = enabled;
        renderedStill_.setEnginePersistenceEnabled(enabled);
    }

   private:
    void stopWorker() noexcept;
    void stopWarm() noexcept;
    // Merge pipelines, and the arena when the phone has the room. On the warm thread, or the worker's after a merge.
    void warmNow(std::uint32_t rawW, std::uint32_t rawH, std::uint64_t arenaBytes) noexcept;
    // A camera restart doesn't wait for a merge that needs no camera: the worker keeps the engines and resets them
    // itself before its next burst or when it goes idle (deferredReset_).
    bool workerDetachable() noexcept;
    bool applyDeferredReset() noexcept;

    rawrcam::vulkan::VulkanContext& vulkan_;
    std::mutex& queue0Mutex_;
    std::string filesDir_;
    Geometry geometry_{};

    rawr::raw_gpu_pipeline::AndroidBurstCoordinator burstCoordinator_;
    std::mutex sharpnessMutex_;  // guards the base-frame scorer's lazy init
    // Base-frame selection at the press (own pipeline, independent of the merge coordinator), both merges.
    rawr::raw_gpu_pipeline::RextureFrameScorer rextureScorer_;
    std::mutex queueMutex_;
    AAssetManager* filmAssetManager_ = nullptr;
    bool persistentEngineEnabled_ = false;
    // Persistent render processor for the live path (toggle-gated). When the
    // toggle is off, run() uses a function-local instead, preserving today's
    // per-capture lifecycle bit-for-bit. Declared after filesDir_ for init
    // order; destroyed after the worker/spool threads join.
    develop::rendered::StillImageRenderer renderedStill_;
    // What a burst still needs of the camera: nothing (its frames are in a journal: every full-size burst), the memory
    // of the frame ring it shares, or frames still to come (HDR+ Bracketed).
    enum class CameraNeed : std::uint8_t { None, RingMemory, Frames };
    struct SpoolingWork {
        std::unique_ptr<MultiframeWorkItem> work;
        std::shared_ptr<void> reservation;
        std::string path, error;
        std::mutex mutex;
        std::condition_variable readyCondition;
        bool ready = false;  // the spool thread is done with this capture (journal durable, or failed)
        // Live merge: the base is chosen and the header copied, so the worker may start on the live
        // frames while the journal is still being written. durable: the journal no longer reads the frames.
        bool selected = false;
        bool live = false;
        CameraNeed needs = CameraNeed::Frames;  // set when the burst is queued
        std::atomic<bool> durable{false};
    };
    void spoolLoop();
    std::deque<std::shared_ptr<SpoolingWork>> queuedWork_, spoolQueue_;
    std::mutex spoolMutex_;
    std::condition_variable spoolChanged_;
    bool spoolStopped_ = false;
    std::atomic<std::uint32_t> spooling_{0};
    std::thread spoolThread_;
    StringMailbox dngBox_;
    StringMailbox jpegBox_;
    // Guards submits to the background multiframe queue (queue 0 keeps its
    // own queueSubmitMutex_). Still and preview-worker bursts share this queue.
    std::thread workerThread_;
    std::thread warmThread_;
    std::atomic<std::uint64_t> warmGeneration_{0};
    std::atomic<bool> workerActive_{false};
    CameraNeed currentNeeds_ = CameraNeed::Frames;  // queueMutex_: the worker's current burst
    std::uint64_t deferredWarmBytes_ = 0;  // queueMutex_: arena to lay out after the deferred reset, 0 = none
    std::atomic<bool> deferredReset_{false};
    std::chrono::steady_clock::time_point lastMergeBusy_ = std::chrono::steady_clock::now();
    bool arenaMayBeHeld_ = false;
    std::uint32_t idleFrames_ = 0;  // viewfinder frames since the last look at the free memory
    bool arenaReleaseRunning_ = false;  // queueMutex_
    std::atomic<std::uint64_t> memoryMark_{0};  // GPU allocations before the last shot (GPU_ALLOC lines)
    std::uint32_t memoryLogFrames_ = 0;          // queueMutex_
    std::thread arenaReleaseThread_;    // frees the arena off the viewfinder thread (~90 ms)
    std::uint64_t nextRequestId_ = (std::uint64_t{1} << 62u);
};

}  // namespace rawrcam::capture::multiframe
