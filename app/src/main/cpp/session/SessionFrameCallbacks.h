#pragma once
#include "color/AutoKeyExposure.h"
#include "color/RawrAutoExposure.h"

#include <atomic>
#include <mutex>
#include <optional>
#include <vector>
#include "image_scopes/types.h"
#include "pipeline/FrameCapturePort.h"
#include "pipeline/FrameDiagnosticsPort.h"
#include "pipeline/FrameLifecyclePort.h"
#include "session/SceneMotionFeed.h"
namespace rawrcam::session {
class SessionEngine;
class SessionFrameCallbacks final : public pipeline::FrameLifecyclePort,
                                    public pipeline::FrameCapturePort,
                                    public pipeline::FrameDiagnosticsPort {
   public:
    explicit SessionFrameCallbacks(SessionEngine* engine);
    void postDiagnostic(const std::string& line) override;
    // Night Astro's probe (Dec 9): the latest viewfinder frame's exposure and scene brightness, as JSON
    // {"valid","ageMs","shutterNs","iso","keyEv","p90Ev","clipEv"} (log2 luma, relative to the frame's clip luma).
    std::string nightProbe() const;
    // While on, the scene meter runs on every viewfinder frame even with rawr AE off (Night's manual exposure).
    // X14U (Dec 23): the probe is cleared only when it turns on. Astro's daylight guard asks for it every 250 ms, and
    // clearing it on every ask left it invalid at each read (no frame in between), so the guard never fired.
    void setNightProbeActive(bool on) {
        const bool was = nightProbeActive_.exchange(on, std::memory_order_relaxed);
        if (on && !was) {
            std::lock_guard<std::mutex> lock(probeMutex_);
            probe_ = NightProbe{};
        }
    }
    // X14U Rextone (Dec 22): the tone editor's histograms. While on, the scene meter runs on every viewfinder frame
    // and the latest frame's luminance and AP1 R / G / B histograms are kept, in stops from mid-grey after the render
    // gain (the curves' own axis): kLookHistogramBins bins over [kLookHistogramMin, kLookHistogramMax) per channel
    // (L, R, G, B), then each channel's clipped share, then the clip point in stops. Empty with no reading.
    static constexpr int kLookHistogramBins = 72;
    static constexpr float kLookHistogramMin = -10.0f, kLookHistogramMax = 8.0f;
    // X14U (Dec 25): BALANCE > Motion.
    void setSceneMotion(bool on);
    void setLookHistogramActive(bool on) {
        lookHistogramActive_.store(on, std::memory_order_relaxed);
        if (!on) {
            std::lock_guard<std::mutex> lock(lookHistogramMutex_);
            lookHistogram_.clear();
            lookResult_.clear();
        }
    }
    // Then the finished picture's (display luma) histogram in kLookResultBins bins and its clipped share (any channel
    // at 255), when measured.
    static constexpr int kLookResultBins = 50;
    std::vector<float> lookHistogram() const {
        std::lock_guard<std::mutex> lock(lookHistogramMutex_);
        if (lookHistogram_.empty() || lookResult_.empty()) return lookHistogram_;
        auto out = lookHistogram_;
        out.insert(out.end(), lookResult_.begin(), lookResult_.end());
        return out;
    }
    void observePreviewBlackFloor(const metadata::FrameMetadataSnapshot& frame,
                                   const std::optional<std::array<float, 4>>& floor) override;
    void postAudit(const std::string& line) override;
    void notifySwapchainOutOfDate() override;
    void finalizeDetachedStill() override;
    float postGainFor(const rawrcam::metadata::FrameMetadataSnapshot& metadata) override;
    void applyAutoKey(tonemap::TonemapParams& tone, const rawrcam::metadata::FrameMetadataSnapshot& metadata) override;
    void advanceStill() override;
    bool isStillCaptureRequested() override;
    bool isFullSizeStillCopy(const rawrcam::metadata::FrameMetadataSnapshot& metadata) override;
    void observeFullSizeStillCopy(const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                                  const rawrcam::color::FrameColorTransform& color) override;
    bool fullSizeStillPending() override;
    bool deferSubmittedFrame(const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                             const rawrcam::color::FrameColorTransform& colorState,
                             const tonemap::TonemapParams& tonemapParams, float aePostGain, bool filmEnabled,
                             const spektrafilm_native::FilmLook& filmLook) override;
    bool beginDeferredSnapshot(AImage* imageLease, AHardwareBuffer* ahb, std::uint64_t timestampNs,
                               int acquireFenceFd = -1) override;
    void discardScopesSlot(std::uint32_t slotIndex) override;
    void retireScopesSlot(std::uint32_t slotIndex) override;
    std::optional<RenderedFeedback> consumeExposureFeedback(std::uint32_t slotIndex) override;
    bool sceneKeyMeteringEnabled() override;
    bool renderedHistogramWanted() override { return lookHistogramActive_.load(std::memory_order_relaxed); }
    std::array<float, 4> sceneMeteringSpot() override;
    uint32_t sceneMeteringWeighting() override;
    std::array<float, 4> sceneMeteringFocus() override;
    std::optional<SceneKeyFeedback> updateSceneKey(std::uint32_t slotIndex,
                                                   const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                                                   std::uint64_t timestampNs, bool recording) override;
    bool overlayNeedsRawState() override;
    void recordAuditFrame(const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                          const rawrcam::color::FrameColorTransform& colorState) override;
    void integrityComplete(std::uint32_t slotIndex) override;
    bool cpuCopyNeedsSample() override;
    CpuCopyOutcome sampleCpuCopy(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd, std::uint64_t timestampNs,
                                 const rawrcam::metadata::FrameMetadataSnapshot& metadata) override;

    bool detachedCaptureActive() const noexcept override;
    void resetStillProcessing() noexcept override;
    void configureStillSnapshot(uint32_t width, uint32_t height, uint64_t generation) override;
    void configureMultiframe(uint32_t width, uint32_t height, uint32_t cfa) override;
    void resetMultiframe() noexcept override;
    void shutdownMultiframe() noexcept override;
    bool multiframeEnabled() const noexcept override;
    bool recordMultiframeFrameWith(VkCommandBuffer command, const std::function<void(VkCommandBuffer, VkImage)>& copy,
                                   uint64_t timestampNs, const metadata::FrameMetadataSnapshot& metadata,
                                   const color::FrameColorTransform& color) override;
    void recordMultiframeFrame(VkCommandBuffer command, VkImage rawCopy, uint64_t timestampNs,
                               const metadata::FrameMetadataSnapshot& metadata,
                               const color::FrameColorTransform& color) override;
    void commitMultiframeFrame(uint64_t timestampNs) noexcept override;
    void discardMultiframeFrame(uint64_t timestampNs) noexcept override;
    void retireMultiframeFrame(uint64_t timestampNs) noexcept override;

   private:
    SessionEngine* engine_;
    // Frame-thread only (slot retire).
    rawrcam::color::AutoKeySmoother autoKeySmoother_;
    rawrcam::color::AutoKeySmoother keySmoother_, highlightSmoother_;
    // rawr auto exposure: metered at slot retire, read by postGainFor.
    mutable std::mutex rawrAeMutex_;
    struct NightProbe {
        std::uint64_t timestampNs = 0;
        double shutterNs = 0, iso = 0;
        float keyEv = 0, p90Ev = 0, clipEv = 0;
        bool valid = false;
    };
    mutable std::mutex probeMutex_;
    NightProbe probe_;
    std::atomic<bool> nightProbeActive_{false};
    std::atomic<bool> lookHistogramActive_{false};
    mutable std::mutex lookHistogramMutex_;
    std::vector<float> lookHistogram_;
    std::vector<float> lookResult_;
    // The scene meter as rawr AE and AutoKey need it (without the tone editor's histograms).
    bool autoKeyMeteringEnabled();
    void publishLookHistogram(const image_scopes::SceneExposureStatsData& stats, float clipLuma, float gain);
    rawrcam::color::rawr_ae::Controller rawrAe_;
    SceneMotionFeed motionFeed_;
    void offerMotionPicture(std::uint32_t slotIndex, const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                            std::uint64_t timestampNs);
    std::uint64_t rawrAeCameraGeneration_ = 0;
    // X14U: this session has shown frames of the camera's own AE (guarded by rawrAeMutex_).
    std::uint64_t settledGeneration_ = 0;
    bool cameraAeSeen_ = false;
    float lastLoggedHeadroomEv_ = -1.0f;  // Dec 16: CAMERA_RAWR_AE_HEADROOM log throttle
    bool rawrAeEngaged() const;
    void updateRawrAe(const image_scopes::SceneExposureStatsData* stats, float clipLuma,
                      const rawrcam::metadata::FrameMetadataSnapshot& metadata, std::uint64_t timestampNs);
};

}  // namespace rawrcam::session
