#include "capture/multiframe/mfsr/MergeProcessor.h"

#include <stdexcept>

#include <sys/system_properties.h>

#include "capture/multiframe/CpuAlignPolicy.h"
#include "capture/multiframe/CpuFlowAligner.h"
#include "capture/multiframe/MergeExposure.h"
#include "capture/multiframe/MultiframeQueueHelpers.h"
#include "develop/HotPixelRule.h"
#include "diagnostics/logging/NativeLog.h"
namespace rawrcam::capture::multiframe {
rawr::raw_gpu_pipeline::BurstRunResult MergeProcessor::run(
    vulkan::VulkanContext& context, rawr::raw_gpu_pipeline::AndroidBurstCoordinator& coordinator, FrozenBurst& burst,
    uint32_t width, uint32_t height, uint32_t cfa, const MultiframeTuning& tuning, bool dumpRzslRequested,
    const rawr::raw_gpu_pipeline::AndroidBurstCoordinator::Submit& queueSubmit,
    const rawr::raw_gpu_pipeline::AndroidBurstCoordinator::Submit& mergeSubmit,
    const std::optional<rawr::raw_gpu_pipeline::RextureSuperRes::Grid>& superResGrid) {
    const bool useMfQueue = context.hasMultiframeQueue();
    // The noise model is fitted from the burst; the merges read only the CFA, the burst fit switch and the hot pixels.
    rawr::raw_merge_common::Config mergeConfig{};
    mergeConfig.cfa = static_cast<rawr::raw_merge_common::CfaPattern>(cfa);
    mergeConfig.estimateNoiseFromBurst = true;
    // Dec 27: Settings → RAW → Hot pixel cleanup: its strength for every frame's own search; off, the frames stay as shot.
    const auto hotRule = rawrcam::develop::hotPixelRule();
    if (hotRule.on) mergeConfig.hotPixels = burst.referenceMetadata.hotPixelMap;
    coordinator.setDefectRule(hotRule.on, hotRule.floor, hotRule.ratio);
    auto stageSink = rawrcam::capture::multiframe::makeTraceStageSink();
    // One Rexture window holds ~72 bytes of arena per pixel. The job splits larger frames into strips of at most
    // kRextureMaxPixels; a window above it is refused, which takes the existing failure path (base frame out, capture kept).
    if (tuning.mergeAlgorithm == kMergeAlgorithmRexture && std::uint64_t(width) * height > kRextureMaxPixels)
        throw std::runtime_error("Rexture: merge window above kRextureMaxPixels");
    // Captures journaled by older builds with a removed merge algorithm (super-resolution, HDR+, HDR+ Bracketed) are not
    // merged: the failure path outputs the base frame and keeps the capture.
    if (tuning.mergeAlgorithm != kMergeAlgorithmRexture && tuning.mergeAlgorithm != kMergeAlgorithmHdrPlusQuality)
        throw std::runtime_error("unsupported merge algorithm " + std::to_string(tuning.mergeAlgorithm));
    const auto algorithm = tuning.mergeAlgorithm == kMergeAlgorithmRexture
                               ? rawr::raw_gpu_pipeline::MergeAlgorithm::Rexture
                               : rawr::raw_gpu_pipeline::MergeAlgorithm::HdrPlusFrequency;
    // Per-frame exposure from the (journaled) metadata: both merges scale every companion to the reference exposure
    // (AE may still be settling across the ring).
    if (burst.metadata.size() == burst.frames.size())
        for (std::size_t i = 0; i < burst.frames.size(); ++i)
            burst.frames[i].exposure = float(linearExposure(burst.metadata[i]) * 1.0e-6);
    rawr::raw_merge_hdrplus_gpu::Config hdrplusConfig{};
    // Strength and tile size are fixed (Config defaults); the journaled tuning slots are reserved.
    coordinator.setRextureDetailRestore(tuning.rextureDetailRestore != 0);
    {
        // X14U switches: debug.rawr.rx_even 1 (grain evening on, default since #162 works after white balance) |
        // 0 (off: #132 gave a green / magenta cast on the X14U); debug.rawr.rx_moving 0 turns the moving-texture
        // restore off.
        char value[PROP_VALUE_MAX] = {};
        int grainEven = 1;
        if (__system_property_get("debug.rawr.rx_even", value) > 0 && value[0] >= '0' && value[0] <= '1')
            grainEven = value[0] - '0';
        value[0] = '\0';
        const bool moving = !(__system_property_get("debug.rawr.rx_moving", value) > 0 && value[0] == '0');
        coordinator.setRextureGrainEven(grainEven);
        coordinator.setRextureMovingRestore(moving);
        // debug.rawr.hot.mean 0 turns off the warm pixels found on the burst's mean (Paulo's switch name), for A/B.
        value[0] = '\0';
        const bool warmMean = hotRule.on && !(__system_property_get("debug.rawr.hot.mean", value) > 0 && value[0] == '0');
        // Dec 30: searched for from 1/40 s on (Paulo's threshold in upstream #257): warm pixels build up with the exposure, and
        // the short exposures of a sunny day are all thin bright details that look like them.
        constexpr std::int64_t kWarmSearchFromNs = 25'000'000;
        const bool warmSearch = burst.referenceMetadata.exposureTimeNs >= kWarmSearchFromNs;
        coordinator.setWarmPixelMean(warmMean, warmSearch);
        LOGI("REXTURE_SWITCHES rx_even=%d rx_moving=%d hot_mean=%d hot_search=%d hot=%d floor=%.3f ratio=%.1f", grainEven,
             moving ? 1 : 0, warmMean ? 1 : 0, warmMean && warmSearch ? 1 : 0, hotRule.on ? 1 : 0, double(hotRule.floor), double(hotRule.ratio));
    }
    coordinator.setRextureFullDetailStep(tuning.rextureDetailRestore == 2u);
    const bool superRes = tuning.superRes != 0 && algorithm == rawr::raw_gpu_pipeline::MergeAlgorithm::Rexture;
    coordinator.setRextureSuperRes(superRes, superResGrid);
    std::optional<std::uint32_t> firstLongFrame;
    const auto longCount = tuning.rextureLongFrameCount;
    if (tuning.mergeAlgorithm == kMergeAlgorithmRexture && longCount > 0u && longCount <= kMaxRextureLongFrames &&
        burst.frames.size() == burst.metadata.size() && burst.frames.size() >= longCount + 2u) {
        const auto normalCount = burst.frames.size() - longCount;
        if (burst.referenceIndex < normalCount &&
            std::all_of(burst.metadata.begin() + normalCount, burst.metadata.end(), [&](const auto& longer) {
                return usableRextureLongFrame(burst.metadata[burst.referenceIndex], longer);
            }))
            firstLongFrame = static_cast<std::uint32_t>(normalCount);
    }
    coordinator.setRextureShadowWeighting(firstLongFrame.has_value(), firstLongFrame);
    coordinator.initialize(context.physicalDevice(), context.device(), context.queueFamily(), mergeSubmit, width,
                           height, stageSink, mergeConfig, algorithm, hdrplusConfig);
    ScopedSemaphore mfStartSem(context.device(), useMfQueue);
    if (useMfQueue) {
        // Empty signal ordered after all prior queue-0 work (decodes, base
        // readback); the first merge chunk waits on it. No host wait needed.
        VkSemaphore bridgeSem = mfStartSem.get();
        VkSubmitInfo bridge{};
        bridge.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        bridge.signalSemaphoreCount = 1;
        bridge.pSignalSemaphores = &bridgeSem;
        queueSubmit(bridge, VK_NULL_HANDLE);
        coordinator.setInitialWaitSemaphore(bridgeSem);
    }
    // Queued chunks need the preview on its own, higher-priority queue: it then runs at every chunk boundary.
    const bool pipelinedChunks = useMfQueue && context.multiframeQueueLowPriority();
    coordinator.setPipelinedChunks(pipelinedChunks);
    LOGI("MULTIFRAME_QUEUE mode=%s lowpri=%d pipelined=%d", useMfQueue ? "dualq" : "singleq",
         context.multiframeQueueLowPriority() ? 1 : 0, pipelinedChunks ? 1 : 0);
    // CPU alignment (trial): frames whose flow the CPU has finished skip the GPU alignment.
    struct ClearExternalFlow {
        rawr::raw_gpu_pipeline::AndroidBurstCoordinator& coordinator;
        ~ClearExternalFlow() { coordinator.setExternalFlow({}, {}); }
    } clearExternalFlow{coordinator};
    const std::shared_ptr<CpuFlowAligner> cpuFlow = burst.cpuFlow;
    if (cpuFlow && algorithm == rawr::raw_gpu_pipeline::MergeAlgorithm::Rexture && !burst.loadFrame)
        coordinator.setExternalFlow([cpuFlow](float alpha, float beta) { cpuFlow->begin(alpha, beta); },
                                    [cpuFlow](std::uint32_t frame, std::uint32_t gridW, std::uint32_t gridH) {
                                        return cpuFlow->fetch(frame, gridW, gridH);
                                    });
    else
        coordinator.setExternalFlow({}, {});
    auto result = coordinator.run(
        burst.frames, burst.referenceIndex,
        [&burst, dumpRzslRequested](std::uint32_t index) {
            if (burst.pins) {  // Rawr 17U fork: FramePins.h
                if (!dumpRzslRequested && index != burst.referenceIndex) burst.pins->merged(index);
            } else if (!dumpRzslRequested && burst.snapshot && index < burst.frames.size() && index != burst.referenceIndex &&
                (!burst.pinsMayRelease || burst.pinsMayRelease())) {
                burst.snapshot->release(burst.frames[index].raw.ref.frameId);
            }
            // Journal-backed: the companion's image goes once merged.
            if (burst.releaseFrame && index != burst.referenceIndex) burst.releaseFrame(index);
        },
        burst.loadFrame ? rawr::raw_gpu_pipeline::AndroidBurstCoordinator::FrameLoad(
                              [&burst](std::uint32_t index) { burst.loadFrame(index); })
                        : rawr::raw_gpu_pipeline::AndroidBurstCoordinator::FrameLoad{},
        burst.snapshot != nullptr);

    if (superRes && result.superResView)
        LOGI("MULTIFRAME_REXOLUTION out=%ux%u gpuMs=%.1f wallMs=%.1f", result.superResExtent.width,
             result.superResExtent.height, result.timings.superResMs, result.timings.superResWallMs);
    else if (superRes)
        LOGW("MULTIFRAME_REXOLUTION not run: %s", result.superResError.empty() ? "unsupported burst" : result.superResError.c_str());
    LOGI("MULTIFRAME_DEFECTS concealed=%u frames=%u reported=%zu warm=%u warmKnown=%u warmFrames=%u warmMs=%.1f",
         result.defectsConcealed, result.frameCount, mergeConfig.hotPixels.size() / 2, result.warmPixelsFound,
         result.warmKnown, result.warmFramesUsed, result.warmMs);
    if (cpuFlow) {
        const auto stats = cpuFlow->stats();
        LOGI("MULTIFRAME_CPU_ALIGN cpuFrames=%u gpuFrames=%u referenceMs=%.1f prepareMs=%.1f alignMs=%.1f waitMs=%.1f",
             stats.cpuFrames, stats.gpuFrames, stats.referenceMs, stats.prepareMs, stats.alignMs, stats.waitMs);
        burst.cpuAlignedFrames = int(stats.cpuFrames);
        burst.gpuAlignedFrames = int(stats.gpuFrames);
        burst.cpuFlow.reset();  // the journal keeps its own reference until it has read the last frame
    }
    // What the GPU's own alignment cost per companion and megapixel: the CPU-alignment gate learns it from the companions the GPU
    // aligned (a handful at least; frames the CPU supplied are not in it).
    if (algorithm == rawr::raw_gpu_pipeline::MergeAlgorithm::Rexture && result.timings.gpuAlignedCompanions >= 3u &&
        burst.referenceIndex < burst.frames.size()) {
        const auto& extent = burst.frames[burst.referenceIndex].raw.ref;
        const double megapixels = double(extent.width) * double(extent.height) / 1.0e6;
        if (megapixels > 0.0)
            CpuAlignPolicy::instance().recordGpuAlignment(result.timings.gpuAlignedMs / double(result.timings.gpuAlignedCompanions) /
                                                          megapixels);
    }
    return result;
}
}  // namespace rawrcam::capture::multiframe
