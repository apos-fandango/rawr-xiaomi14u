#pragma once
#include <vulkan/vulkan.h>

#include <array>
#include <mutex>
#include <chrono>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

#include "local_tone/Dehaze.h"
#include "local_tone/LocalLaplacian.h"
#include "rawr/vk/GpuContext.h"
#include "tonemap/LookSpec.h"

namespace rawrcam::develop::rendered {

// The look engine's Dynamic Range stage (after exposure, before the colour grade): dehaze, then the local
// Laplacian, applied in place to the scene-linear images before the tone curve. The library owns the maths; this
// orchestrates it for the viewfinder and video (one command buffer per frame, the plan from the slot's previous
// frame) and stills (two submissions, the plan from the image itself).
//
// The images at that point, in every path, are white-balanced camera RGB with sensor white at 1: raw_preview
// (viewfinder) and post-demosaic (stills, video) multiply by the white balance gains, the DCP stage edits in place
// and returns to the same basis, and the render gain (AE post-gain x render exposure) is applied later, in the
// tonemap shader. So:
// - luminance = AP1 Y row x camera->AP1 x render gain (dynamicRangeLuma);
// - dehaze runs on the stored values (already white balanced, darktable's input), DehazeParams::exposure = 1.

// One resolution for viewfinder, video and stills: the filter on Gaussian level 2 (1/4 per axis) and the
// guided upsample, so the viewfinder matches the photo.
rawr::local_tone::LlfConfig dynamicRangeConfig() noexcept;
rawr::local_tone::LlfParams llfParams(const tonemap_integration::LookDynamicRange& dr,
                                      const std::array<float, 3>& luma) noexcept;
// X14U: the settings without "keep bright areas" where the render's gain leaves it nothing to do (at most the stop over
// white exposure itself allows): no analysis for it then.
tonemap_integration::LookDynamicRange holdWhereUseful(tonemap_integration::LookDynamicRange dr,
                                                      const std::array<float, 3>& luma) noexcept;
rawr::local_tone::DehazeParams dehazeParams(const tonemap_integration::LookDynamicRange& dr) noexcept;
// Stored camera RGB -> the luminance the filter works on (AP1 Y, as rendered).
std::array<float, 3> dynamicRangeLuma(const std::array<float, 9>& cameraToAp1ColumnMajor, float renderGain) noexcept;

struct DynamicRangeTargets {
    std::uint32_t width = 0, height = 0;
    rawr::local_tone::ImageRef first;   // measured and receives the result (the scene-linear / HDR image)
    rawr::local_tone::ImageRef second;  // optional distinct copy (the SDR display copy): same gain / transmission
    rawr::local_tone::LlfStats seed;    // used while the slot has none of its own (a recording's first frames)
};

struct DynamicRangeRecord {
    bool dehaze = false;    // estimate recorded and applied (fused into the filter or standalone)
    bool analysed = false;  // local Laplacian statistics recorded
    bool applied = false;   // local Laplacian gain applied
    bool identity = false;  // the plan's gain is 1 (scene within the level's range): the filter's apply was skipped
    rawr::local_tone::LlfStats stats;  // the statistics the applied plan came from
    rawr::local_tone::LlfPlan plan;
};

// The viewfinder's last statistics, for a recording's first frames (Paulo's bb57d258): each slot applies its previous
// frame's plan, so the first three came out without Local tone. Invalid while Local tone is off.
class ViewfinderToneStats final {
   public:
    void store(const rawr::local_tone::LlfStats& stats) noexcept {
        std::lock_guard<std::mutex> lock(mutex_);
        stats_ = stats;
    }
    rawr::local_tone::LlfStats load() const noexcept {
        std::lock_guard<std::mutex> lock(mutex_);
        return stats_;
    }

   private:
    mutable std::mutex mutex_;
    rawr::local_tone::LlfStats stats_{};
};
inline ViewfinderToneStats viewfinderToneStats;

class DynamicRangeStage final {
   public:
    using Diagnostic = std::function<void(const std::string&)>;
    // slots: frames in flight (each slot is reused only after its previous command buffer completed).
    // Processors are created on first use.
    DynamicRangeStage(const rawr::vk::GpuContext& gpu, std::uint32_t slots, Diagnostic diagnostic = {});
    ~DynamicRangeStage();
    DynamicRangeStage(const DynamicRangeStage&) = delete;
    DynamicRangeStage& operator=(const DynamicRangeStage&) = delete;

    // Viewfinder / video. Call after the slot's fence: reads the statistics of the slot's previous frame, records
    // the dehaze estimate and the analysis of this frame, and applies with the previous frame's plan (none on the
    // slot's first frame, or after a size change: then only dehaze applies). The statistics are smoothed over
    // time (LlfStatsFilter) so the plan does not flicker with sensor noise and hand motion; stills use the exact
    // plan. Dehaze is not smoothed: its airlight and t_min wobble moves the picture by < 0.002 EV.
    DynamicRangeRecord recordRealtime(VkCommandBuffer cmd, std::uint32_t slot, const DynamicRangeTargets& targets,
                                      const std::array<float, 3>& luma, const tonemap_integration::LookDynamicRange& dr);
    // A frame recorded without the stage: the slot's next frame has no plan.
    void skip(std::uint32_t slot) noexcept;

    // Stills: analysis, submit (returns the command buffer to continue in, after the GPU finished), plan, apply.
    DynamicRangeRecord recordStill(VkCommandBuffer cmd, const std::function<VkCommandBuffer()>& submitAndRestart,
                                   const DynamicRangeTargets& targets, const std::array<float, 3>& luma,
                                   const tonemap_integration::LookDynamicRange& dr);

    std::uint64_t deviceBytes() const;
    // Frees the scratch (pipelines stay). No work may be in flight.
    void releaseScratch() noexcept;
    // X14U (Dec 23): builds the Local tone and Dehaze pipelines now (video prepares it before the first take: built
    // on the first recorded frame it held the render thread ~1.1 s, 31 frames dropped). False when unavailable.
    bool prewarm() { return ensure(); }
    VkDevice device() const noexcept { return gpu_.device; }

   private:
    bool ensure();
    static void barrier(VkCommandBuffer cmd);
    struct SlotState {
        std::uint32_t width = 0, height = 0;
        bool analysed = false;
    };
    rawr::vk::GpuContext gpu_;
    std::uint32_t slotCount_;
    Diagnostic diagnostic_;
    std::unique_ptr<rawr::local_tone::LocalLaplacianProcessor> llf_;
    std::unique_ptr<rawr::local_tone::DehazeProcessor> dehaze_;
    bool unavailable_ = false;
    // X14U (Dec 21): debug.rawr.llf_vf for the viewfinder / video, and since Dec 22 for every instance (photos, the
    // DNG renderer and its preview, which a Rextone REF picture showed broken the same way): 0 = Local tone not applied, 1 = Ed's as is (fp16 pyramid: broke the viewfinder on the X14U's
    // Adreno 750 whenever it applied, Ed's own build too), 2 (default) = fp32 pyramid (user: clean), 3 = full
    // barriers (did not help), 4 = both. Read at creation.
    int liveMode_ = 2;
    std::vector<SlotState> slots_;
    rawr::local_tone::LlfStatsFilter filter_;  // realtime plan statistics, shared by the slots (frame order)
    std::chrono::steady_clock::time_point lastPlan_{};
    // X14U (Dec 22, power pass): live instances (more than one slot: viewfinder, video). debug.rawr.llf_base sets the
    // pyramid's base level there (2 = a quarter per axis, the default; 3 = an eighth; read at creation); each phase's
    // GPU time is written per slot and logged every 120 frames (LLF_GPU_PHASES, tag RawrCamNative).
    void timeBegin(VkCommandBuffer cmd, std::uint32_t slot);
    VkCommandBuffer timePhase(VkCommandBuffer cmd, std::uint32_t slot, const char* phase);
    void timeCollect(std::uint32_t slot);
    static constexpr std::uint32_t kPhaseQueries = 16;
    bool live_ = false;
    std::uint32_t baseLevel_ = 2;
    VkQueryPool timing_ = VK_NULL_HANDLE;
    float timestampNs_ = 1.0f;
    std::vector<std::vector<const char*>> phaseNames_;
    std::vector<std::pair<const char*, double>> phaseMs_;
    std::uint32_t timedFrames_ = 0;
    // X14U (Dec 22, user's bench: with nothing to compress, the live analysis alone cost ~4 ms a frame): while the
    // last plan was the identity (and no Dehaze), one frame in three analyses, so the statistics stay current at a
    // third of the cost; any other plan brings every frame back. debug.rawr.llf_idle 0 analyses every frame as before.
    bool idleSkip_ = true;
    bool lastIdentity_ = false;
    std::uint32_t idleFrames_ = 0;
    bool skipNow_ = true;  // idleSkip_ or the power card's switch (pipeline::gLlfIdleSkipOverride)
};

}  // namespace rawrcam::develop::rendered
