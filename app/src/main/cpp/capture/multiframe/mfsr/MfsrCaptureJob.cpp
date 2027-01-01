#include "encoding/dng/DngFilmTone.h"
#include "capture/multiframe/mfsr/MfsrCaptureJob.h"
#include "diagnostics/timing/CaptureStageTimer.h"

#include <future>
#include <android/log.h>
#include <sys/system_properties.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <array>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <optional>
#include <sstream>
#include <stdexcept>
#include <thread>
#include <unordered_set>
#include <utility>

#include "capture/multiframe/MergeExposure.h"
#include "develop/HotPixelMemory.h"
#include "develop/HotPixelRule.h"
#include <rawr/astro_stack/AstroStack.h>
#include "capture/multiframe/MergeArenaEstimate.h"
#include "capture/multiframe/MultiframeDescription.h"
#include "capture/multiframe/MultiframeQueueHelpers.h"
#include "capture/multiframe/RzslCaptureWriter.h"
#include "capture/multiframe/RefinedDngGeometry.h"
#include "capture/multiframe/RefinedWindow.h"
#include "capture/multiframe/RexolutionMemoryPlan.h"
#include "capture/multiframe/StripMerge.h"
#include "capture/multiframe/mfsr/AstroMilkyWay.h"
#include "capture/multiframe/mfsr/MergeMemory.h"
#include "capture/multiframe/mfsr/MergeProcessor.h"
#include "capture/persistence/CaptureJob.h"
#include "tonemap/ColorRenderProfile.h"
#include "capture/persistence/FrameRecipe.h"
#include "capture/persistence/ProcessingRecipe.h"
#include "capture/single/SingleFrameCaptureContextBuilder.h"
#include "capture/single/SingleFrameCaptureDevelop.h"
#include "color/ColorMath.h"
#include "color/FilmExposure.h"
#include "color/WhiteBalance.h"
#include "develop/DevelopContextBuilder.h"
#include "develop/demosaic/AmazeStillProcessor.h"
#include "develop/demosaic/DualStillProcessor.h"
#include "develop/demosaic/RcdStillProcessor.h"
#include "develop/highlight/LensShadingMapSnapshot.h"
#include "capture/BuiltinFalloff.h"
#include "develop/render/DenoiseProfile.h"
#include "develop/render/StillImageRenderer.h"
#include "diagnostics/logging/RuntimeTraceRecorder.h"
#include "encoding/dng/DngCaptureWriter.h"
#include "encoding/SoftwareName.h"
#include "encoding/jpeg/JpegPublicDescription.h"
#include "encoding/jpeg/JpegCaptureWriter.h"
#include "encoding/jpeg/JpegLensMetadata.h"
#include "encoding/jpeg/JpegTimingsFormat.h"
#include "encoding/rzsl/RzslBundleSink.h"
#include "geometry/CfaPattern.h"
#include "geometry/OrientationTransform.h"
#include "geometry/RawGeometry.h"
#include "imaging/RawSnapshot.h"
#include "rawr/raw_gpu_pipeline/AndroidBurstCoordinator.h"
#include "rawr/raw_gpu_pipeline/ReplayMetadata.h"
#include "rawr/raw_multiframe_output/MultiframeOutputAdapter.h"
#include "rawr/zsl_codec/ZslCodec.h"
#include "rawr/zsl_ring/RawImageRing.h"
#include "rawr/zsl_ring/ZslRing.h"

namespace rawrcam::capture::multiframe {
namespace {
constexpr const char* kTag = "RawrCamNative";
// Whole-frame merge window. The arena is laid out for the window, so this
// threshold bounds the per-window arena (~3.40 GiB HDR+ / ~3.4 GiB Rexture at
// 56 MP, ~0.77 / ~1.26 GiB at 12.5 MP). It is not a memory budget by itself.
constexpr std::uint64_t kStripMergePixels = 56'000'000;
static_assert(kRextureMaxPixels >= kStripMergePixels, "a strip window must fit a Rexture merge");
// Smallest window the memory plan will choose: below it the overlap re-merged by every strip costs more than it saves.
constexpr std::uint64_t kMinStripPixels = 16'000'000;
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kTag, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, kTag, __VA_ARGS__)

void vkCheck(VkResult r, const char* what) {
    if (r != VK_SUCCESS) {
        throw std::runtime_error(std::string(what) + " VkResult=" + std::to_string(r));
    }
}

}  // namespace

void MfsrCaptureJob::run() noexcept {
    const std::uint64_t requestId = work_->requestId;
    diagnostics::CaptureStageTimer jobTiming("burst_process_and_outputs", requestId);
    const std::string baseName = work_->baseDng.displayName, mergedName = work_->mergedDng.displayName,
                      jpegName = work_->mergedJpeg.output.displayName;
    const bool wantBase = work_->baseDng.outputFd.valid(), wantMerged = work_->mergedDng.outputFd.valid(),
               wantJpeg = work_->jpegRequested;
    Published published;
    std::string error;
    try {
        runStages(published);
        return;
    } catch (const std::exception& e) {
        error = std::string("multiframe_job_failed: ") + e.what();
    } catch (...) {
        error = "multiframe_job_failed";
    }
    LOGE("MULTIFRAME_JOB_FAIL requestId=%llu %s", static_cast<unsigned long long>(requestId), error.c_str());
    // Unwinding closed every output descriptor the stages still held.
    const std::string prefix = std::to_string(requestId) + "\t0\t";
    try {
        if (wantBase && !published.base) context_.dngBox.push(prefix + baseName + "\t" + error);
        if (wantMerged && !published.merged) context_.dngBox.push(prefix + mergedName + "\t" + error);
        if (wantJpeg && !published.jpeg) context_.jpegBox.push(prefix + jpegName + "\t" + error + "\t0");
    } catch (...) {
        LOGE("MULTIFRAME_JOB_FAIL completions not published requestId=%llu", static_cast<unsigned long long>(requestId));
    }
}

void MfsrCaptureJob::runStages(Published& published) {
    auto& ctx = context_;
    auto& work = work_;
    const std::uint64_t requestId = work->requestId;
    auto job = std::move(work->capture);
    // Merging on the live frames while the journal is written: the capture (and its ring pins) must outlive the
    // journal writer, so wait for it on every exit path, before `job` goes.
    struct DurableGuard {
        std::function<void()> wait;
        ~DurableGuard() {
            if (wait) wait();
        }
    } durableGuard{work->awaitDurable};
    auto baseDng = std::move(work->baseDng);
    auto mergedDng = std::move(work->mergedDng);
    auto mergedJpeg = std::move(work->mergedJpeg);
    // A burst too large for one merge arena (vivo 200 MP: ~8 GB) merges in
    // overlapping strips the size of a 50 MP merge, stitched on the CPU.
    // DNG only: the merged CFA never exists on the GPU whole.
    // The window follows the memory the phone has right now: a frame whose arena (plus its resident frames) fits
    // merges whole at full speed, one that does not is split into the tallest windows that do. The arena is sized
    // by the window geometry, not the frame count, so splitting is the only lever that shortens it. A 12 GB 17U at
    // 8160x6144 needs ~3.8 GB with ~2.8 GB available and was killed. debug.rawr.strip_mp (16..56 MP) overrides.
    const auto residentFrames = [&](std::uint32_t rows) -> std::size_t {
        if (!job) return 0;
        if (!job->loadFrame || work->tuning.mergeAlgorithm == kMergeAlgorithmHdrPlusQuality) return job->frames.size();
        // Rexture holds the base, up to two companions for accumulation, and optionally one frame ahead.
        const unsigned companions = rawr::raw_gpu_pipeline::rexturePrefetchEnabled(ctx.rawWidth, rows) ? 3u : 2u;
        // The noise fit loads the base's neighbour before the first pair. It stays resident until its turn.
        const unsigned noiseNeighbour = job->referenceIndex >= companions ? 1u : 0u;
        return std::min<std::size_t>(job->frames.size(), 1u + companions + noiseNeighbour);
    };
    // X14U (Dec 25): the kept 12 MP arena and still engines (~1 GB) are no use to a full-size merge: free them before its
    // memory plan reads what is available.
    if (std::uint64_t(ctx.rawWidth) * ctx.rawHeight > kKeptMergePixels) {
        if (ctx.burstCoordinator.releaseArenaIfIdle() == 1) ctx.renderedStill.reset();
    }
    // Read before MemAvailable: an arena warmed in between is then counted twice, never missed.
    const std::uint64_t heldArena = ctx.burstCoordinator.heldArenaBytes();
    std::uint64_t memAvailable = readMemAvailableBytes();
    std::uint64_t stripPixels = kStripMergePixels;
    const char* stripReason = "whole";
    {
        char value[PROP_VALUE_MAX] = {};
        // debug.rawr.mem_avail_mb (256..65536) replaces the measured MemAvailable in the plan only, to exercise the
        // memory-fit choice on a phone with plenty of memory. The merge still runs on the real memory.
        if (__system_property_get("debug.rawr.mem_avail_mb", value) > 0) {
            const long mb = std::atol(value);
            if (mb >= 256 && mb <= 65536) memAvailable = std::uint64_t(mb) * 1024u * 1024u;
        }
        value[0] = '\0';
        const int mp = __system_property_get("debug.rawr.strip_mp", value) > 0 ? std::atoi(value) : 0;
        if (mp >= 16 && mp <= 56) {
            stripPixels = std::uint64_t(mp) * 1'000'000u;
            stripReason = "property";
        } else if (job && job->setRowWindow && memAvailable != 0) {
            // Merging next to the system's own working set: leave the rest of what is available to it, and to the
            // stitched frame and the JPEG develop that follow.
            const std::uint64_t budget = memAvailable / 4u * 3u;
            const std::uint64_t fit = memoryFitStripPixels(
                ctx.rawWidth, ctx.rawHeight, kStripMergePixels, kMinStripPixels, budget, [&](std::uint32_t rows) {
                    return estimateMergeArenaBytes(ctx.rawWidth, rows, work->tuning.mergeAlgorithm) +
                           std::uint64_t(ctx.rawWidth) * rows * sizeof(std::uint16_t) * residentFrames(rows);
                });
            if (fit < kStripMergePixels) {
                stripPixels = fit;
                stripReason = "memory";
            }
        }
    }
    // X14U Night / Astro: the CPU stacker reads the journal itself; no GPU merge, no strips.
    const bool astro = isStackerMerge(work->tuning.mergeAlgorithm) && job && job->readRows;
    // Motion (Dec 10): the stacker without alignment; no look, no flat, the JPEG at the viewfinder's exposure.
    const int motionCombine = work->tuning.mergeAlgorithm == kMergeAlgorithmMotionAverage   ? 1
                              : work->tuning.mergeAlgorithm == kMergeAlgorithmMotionLighten ? 2
                              : work->tuning.mergeAlgorithm == kMergeAlgorithmMotionAligned ? 3
                                                                                            : 0;
    const auto strips = job && job->setRowWindow && !astro
                            ? stripWindows(ctx.rawWidth, ctx.rawHeight, stripPixels, 256, 128,
                                           /*balanced=*/std::strcmp(stripReason, "memory") == 0)
                            : std::vector<StripWindow>{};
    const bool stripMode = strips.size() > 1;
    const bool jpegRequested = work->jpegRequested && !stripMode && !astro;
    // A frame split only to fit memory (<= 56 MP) still gets its JPEG: the stitched CFA is on the CPU at full size and
    // develops like a single still once the arena is released. Larger frames (vivo 200 MP) stay DNG-only.
    const bool stripJpeg =
        (stripMode || astro) && work->jpegRequested && std::uint64_t(ctx.rawWidth) * ctx.rawHeight <= kStripMergePixels;
    // Astro: the JPEG's brightness comes from the stack's measured sky, not the viewfinder's exposure (0: not Astro).
    float astroJpegGain = 0.0f;
    bool stripJpegPublished = !stripJpeg;
    // Rexture JPEG from its own RGB (setting "JPEG demosaic: Rexture native"); the DNG is the mosaic either way.
    // Rexolution renders from its own RGB too.
    const bool nativeRgbSetting = work->tuning.mergeAlgorithm == kMergeAlgorithmRexture && jpegRequested &&
                                  mergedJpeg.develop.multiframeNativeRgb;
    bool nativeRgb = nativeRgbSetting;
    // Rexolution (upstream #269, #270): a finer JPEG and merged DNG from 12.5 MP frames: 24 MP, or (X14U) a digital zoom's part of
    // the frame at the lens's own size. It keeps every frame until the merge is done, so it is planned only where the memory for
    // that is there; the shot is an ordinary merge otherwise.
    using SuperRes = rawr::raw_gpu_pipeline::RextureSuperRes;
    bool superResPlanned = false, superResShortOfMemory = false;
    std::optional<RefinedWindow> superResWindow;
    SuperRes::Grid superResGrid = SuperRes::wholeFrame(ctx.rawWidth, ctx.rawHeight);
    // X14U: not on the in-sensor zoom (the 2x, 46 mm). The camera sends it already remosaiced from its 50 MP readout; pairs with
    // and without showed twice the pixels and no more detail (Dec 31).
    const float inSensorZoom =
        job && job->referenceMetadata.cameraContext ? job->referenceMetadata.cameraContext->inSensorZoom : 1.0f;
    const float photoZoom = jpegRequested ? mergedJpeg.output.cropZoom : mergedDng.cropZoom;
    // X14U (Jan 1, user): "Zoomed photos" leaves photos without a digital zoom to the ordinary merge.
    const bool rexolution = rexolutionWanted(work->tuning.superRes, photoZoom);
    if (work->tuning.superRes != 0 && !rexolution)
        LOGI("MULTIFRAME_REXOLUTION_PLAN run=0 reason=no_zoom zoom=%.3f", double(photoZoom));
    if (rexolution && inSensorZoom > 1.0f)
        LOGI("MULTIFRAME_REXOLUTION_PLAN run=0 reason=in_sensor_zoom factor=%.2f", double(inSensorZoom));
    if (rexolution && inSensorZoom <= 1.0f && job && work->tuning.mergeAlgorithm == kMergeAlgorithmRexture && !stripMode && !astro &&
        (jpegRequested || mergedDng.outputFd.valid()) && SuperRes::supports(ctx.rawWidth, ctx.rawHeight)) {
        superResWindow = refinedWindow(ctx.rawWidth, ctx.rawHeight, photoZoom);
        if (superResWindow) superResGrid = superResWindow->grid;
        const std::uint64_t frames = job->loadFrame ? std::uint64_t(ctx.rawWidth) * ctx.rawHeight * sizeof(std::uint16_t) *
                                                          job->frames.size()
                                                    : 0u;
        const auto plan = planRexolutionMemory(
            estimateMergeArenaBytes(ctx.rawWidth, ctx.rawHeight, work->tuning.mergeAlgorithm), heldArena, frames,
            SuperRes::estimateBytes(ctx.rawWidth, ctx.rawHeight, static_cast<std::uint32_t>(job->frames.size()), superResGrid),
            memAvailable);
        superResPlanned = plan.run;
        superResShortOfMemory = !plan.run;
        LOGI("MULTIFRAME_REXOLUTION_PLAN run=%d neededMB=%.0f availMB=%.0f heldArenaMB=%.0f zoom=%.2f part=%ux%u scale=%.3f",
             superResPlanned ? 1 : 0, double(plan.needed) / (1024.0 * 1024.0), double(memAvailable) / (1024.0 * 1024.0),
             double(heldArena) / (1024.0 * 1024.0), double(photoZoom), superResGrid.width, superResGrid.height, superResGrid.scale);
    }
    const bool dumpRzslRequested = work->dumpRzslRequested;
    {
        // Pre-merge footprint: the arena grows with the window geometry, and
        // HDR+ Quality keeps every journaled frame resident (Rexture
        // and HDR+ stream one companion). Logged so a device trace shows which
        // side of the limit a failed burst ran on.
        const std::uint32_t mergeRows = stripMode ? strips.front().rows : ctx.rawHeight;
        const std::uint64_t arenaEstimate = estimateMergeArenaBytes(ctx.rawWidth, mergeRows, work->tuning.mergeAlgorithm);
        const std::uint64_t frameBytes = std::uint64_t(ctx.rawWidth) * mergeRows * sizeof(std::uint16_t);
        LOGI("MULTIFRAME_MEMORY_PLAN raw=%ux%u mergeRows=%u frames=%zu strips=%zu stripMP=%.1f reason=%s "
             "arena1xMaxMB=%.0f residentFrameMB=%.0f availMB=%.0f",
             ctx.rawWidth, ctx.rawHeight, mergeRows, job->frames.size(), strips.size(), double(stripPixels) / 1e6,
             stripReason, double(arenaEstimate) / (1024.0 * 1024.0),
             double(frameBytes * residentFrames(mergeRows)) / (1024.0 * 1024.0), double(memAvailable) / (1024.0 * 1024.0));
    }
    // Both merges work on the RAW grid.
    const auto tuning = [&] {
        auto t = work->tuning;
        t.outputScale = 1.0f;
        t.superRes = superResPlanned ? 1u : 0u;
        return t;
    }();
    auto frozenTonemap = work->frozenTonemap;
    if (work->filmEnabled) {
        // X14U: StopBath spektra.rawr, from the tone the merged render uses.
        mergedDng.filmTone = encoding::dng::filmToneFrom(frozenTonemap, frozenTonemap.aePostGain);
        baseDng.filmTone = mergedDng.filmTone;
    }
    mergedJpeg.output.outputGamut = rawrcam::tonemap_integration::applyDisplayP3Output(
                                        mergedJpeg.output.outputGamut == rawrcam::encoding::jpeg::OutputGamut::DisplayP3,
                                        work->filmEnabled, frozenTonemap)
                                        ? rawrcam::encoding::jpeg::OutputGamut::DisplayP3
                                        : rawrcam::encoding::jpeg::OutputGamut::SRgb;
    const auto baseFrameMode = work->baseFrameMode;
    const auto sharpnessScores = work->sharpnessScores;
    const double sharpnessMs = work->sharpnessMs;
    double baseReadMs = 0.0, projectMs = 0.0, rgbPrepMs = 0.0;
    auto wallMs = [](const std::chrono::steady_clock::time_point& t0) {
        return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    };
    // Shared EXIF inputs (capture settings; timings attach per file horizon).
    MultiframeTuningView tuningView{};
    tuningView.outputScale = tuning.outputScale;
    tuningView.mergeAlgorithm = tuning.mergeAlgorithm;
    tuningView.baseFrameMode = baseFrameMode;
    MultiframeOutputInfo outputInfo{};
    outputInfo.noiseProfile = "Burst (fitted per capture)";
    if (nativeRgb) outputInfo.jpegInput = "merged RGB (Rexture native, no re-demosaic)";
    outputInfo.demosaicLabel = "n/a";
    outputInfo.dualLabel = "n/a";
    outputInfo.fccSteps = mergedJpeg.develop.fccSteps;
    outputInfo.captureSharpenIterations = mergedJpeg.develop.captureSharpenIterations;
    outputInfo.captureSharpenFineDetail = mergedJpeg.develop.captureSharpenFineDetail;
    outputInfo.lscEnabled = mergedJpeg.develop.lensShadingCorrectionEnabled;
    outputInfo.highlightReconstructionEnabled = mergedJpeg.develop.highlightReconstructionEnabled;
    outputInfo.highlightMethodLabel =
        rawrcam::encoding::highlightMethodLabel(mergedJpeg.develop.highlightReconstructionMethod);
    outputInfo.jpegQuality = mergedJpeg.output.quality;
    outputInfo.subsampling = rawrcam::encoding::jpeg::subsamplingLabel(mergedJpeg.output.subsampling);
    outputInfo.colorProfile = mergedJpeg.output.rendererDisplayName;
    const TonemapUiValues toneUi =
        rawrcam::encoding::jpeg::toneParametersFrom(frozenTonemap, mergedJpeg.develop.colorRenderProfile,
                                                    mergedJpeg.develop.lookDescription,
                                                    mergedJpeg.develop.lookDescriptionFilm);
    MultiframeStageTimings mfStages{};
    mfStages.sharpnessMs = sharpnessMs;
    mfStages.baseSelectMs = work->baseSelectMs;
    mfStages.baseSelectFrames = work->baseSelectFrames;
    using rawr::raw_multiframe_output::MultiframeOutputAdapter;
    using rawrcam::develop::rendered::RenderedStillCompletion;
    using rawrcam::develop::rendered::RenderedStillContext;
    using rawrcam::develop::rendered::StillImageRenderer;
    using rawrcam::encoding::dng::DngCaptureWriter;
    using rawrcam::encoding::dng::DngWriteCompletion;
    using rawrcam::encoding::jpeg::JpegCaptureWriter;
    using rawrcam::encoding::jpeg::JpegWriteCompletion;
    using rawrcam::imaging::RawSnapshot;

    const std::string baseDisplayName = baseDng.displayName;
    const std::string mergedDisplayName = mergedDng.displayName;
    const std::string jpegDisplayName = mergedJpeg.output.displayName;
    auto publishDng = [&](const DngWriteCompletion& done) {
        __android_log_print(ANDROID_LOG_INFO, "RawrCamNative",
            "BURST_DNG_DONE requestId=%llu name=%s success=%d writeMs=%.1f fsyncMs=%.1f",
            static_cast<unsigned long long>(done.requestId), done.displayName.c_str(),
            done.success ? 1 : 0, done.writeMs, done.fsyncMs);
        std::ostringstream out;
        out << done.requestId << '\t' << (done.success ? 1 : 0) << '\t' << done.displayName << '\t' << done.error;
        ctx.dngBox.push(out.str());
        if (done.displayName == baseDisplayName) published.base = true;
        if (done.displayName == mergedDisplayName) published.merged = true;
    };
    const bool wantBase = baseDng.outputFd.valid(), wantMerged = mergedDng.outputFd.valid();
    auto failDng = [&](const std::string& displayName, const std::string& error) {
        if ((displayName == baseDisplayName && !wantBase) || (displayName == mergedDisplayName && !wantMerged)) return;
        DngWriteCompletion done{};
        done.requestId = requestId;
        done.displayName = displayName;
        done.error = error;
        publishDng(done);
    };
    auto publishJpeg = [&](const JpegWriteCompletion& done) {
        std::ostringstream out;
        out << done.requestId << '\t' << (done.success ? 1 : 0) << '\t' << done.displayName << '\t' << done.error
            << '\t' << (done.filmFallbackMemory ? 1 : done.success && superResShortOfMemory ? 2 : 0);
        ctx.jpegBox.push(out.str());
        published.jpeg = true;
    };
    auto failJpeg = [&](const std::string& error) {
        JpegWriteCompletion done{};
        done.requestId = requestId;
        done.displayName = jpegDisplayName;
        done.error = error;
        publishJpeg(done);
    };
    if (stripMode && work->jpegRequested && !stripJpeg) {
        mergedJpeg.output.outputFd.reset();
        failJpeg("strip_merge_dng_only");
    }
    auto makeCaptured = [&](rawr::raw_multiframe_output::PackedRaw16 packed) {
        auto captured = std::make_shared<rawrcam::imaging::RawSnapshot>();
        captured->requestId = requestId;
        captured->timestampNs = job->referenceMetadata.timestampNs;
        captured->width = packed.width;
        captured->height = packed.height;
        captured->packedRowStrideBytes = packed.rowStrideBytes;
        captured->sourceRowStrideBytes = static_cast<int32_t>(packed.rowStrideBytes);
        captured->sourcePixelStrideBytes = static_cast<int32_t>(sizeof(std::uint16_t));
        captured->metadata = job->referenceMetadata;
        // Long exp. (Dec 12, user): the EXIF exposure time is the time the frames cover (Lightroom and galleries show
        // e.g. "5 s"), not one frame's shutter; short daylight frames come one per 1/30 s at least. The ISO and the
        // per-frame shutter stay in the description.
        if (motionCombine != 0 && !job->frames.empty()) {
            const std::int64_t frameNs = std::max<std::int64_t>(job->referenceMetadata.exposureTimeNs, 33'333'333);
            captured->metadata.exposureTimeNs = frameNs * static_cast<std::int64_t>(job->frames.size());
        }
        captured->colorState = job->referenceColor;
        captured->raw16 = std::move(packed.pixels);
        return captured;
    };
    auto queueSubmit = [&](const VkSubmitInfo& info, VkFence fence) {
        vkCheck(ctx.vulkan.primaryQueue().submit(info, fence), "multiframe output queue submit");
    };
    // Merge compute targets the second same-family queue when present so
    // preview submits no longer wait behind whole merge chunks in one FIFO.
    // Same family => no queue-ownership transfers for any image.
    const bool useMfQueue = ctx.vulkan.hasMultiframeQueue();
    const VkQueue mfQueue = ctx.vulkan.multiframeQueue();
    auto mfQueueSubmit = [&](const VkSubmitInfo& info, VkFence fence) {
        vkCheck(ctx.vulkan.multiframeSubmission().submit(info, fence), "multiframe queue submit");
    };
    rawr::raw_gpu_pipeline::AndroidBurstCoordinator::Submit mergeSubmit = queueSubmit;
    if (useMfQueue) mergeSubmit = mfQueueSubmit;

    DngCaptureWriter baseWriter;
    DngCaptureWriter mergedWriter;
    bool baseStarted = false;
    bool mergedStarted = false;
    const bool baseRequested = baseDng.outputFd.valid();
    const bool mergedRequested = mergedDng.outputFd.valid();
    bool basePublished = !baseRequested;
    bool mergedPublished = !mergedRequested;
    bool jpegPublished = !jpegRequested;
    bool rzslDumpAttempted = false;
    // Noise is fitted from the burst at merge time; offline replay re-fits it
    // (--noise-source burst), so the replay record carries the legacy model.
    rawr::raw_merge_common::Config resolvedNoise{};
    std::ostringstream replayMetadata;
    replayMetadata << rawr::raw_gpu_pipeline::serializeReplayNoise(resolvedNoise) << "rawrReferenceIndex\t"
                   << job->referenceIndex << '\n';
    auto dumpRzsl = [&]() {
        if (!dumpRzslRequested || rzslDumpAttempted) return;
        rzslDumpAttempted = true;
        const std::filesystem::path failedPath =
            std::filesystem::path(ctx.filesDir) / "rawrcam_zsl_bundle_latest.failed";
        std::error_code removeError;
        std::filesystem::remove(failedPath, removeError);
        try {
            writePostShutterRzsl(ctx.vulkan, ctx.queue0Mutex, ctx.filesDir, ctx.cfa, job->frames, job->metadata,
                                 sharpnessScores, replayMetadata.str());
            rawrcam::diagnostics::RuntimeTraceRecorder::instance().record(
                rawrcam::diagnostics::RuntimeTraceStage::ZslDumpComplete, 0, 0, -1, 0, 0,
                static_cast<uint32_t>(job->frames.size()), 0);
        } catch (const std::exception& e) {
            std::ofstream failed(failedPath, std::ios::trunc);
            failed << e.what() << '\n';
            rawrcam::diagnostics::RuntimeTraceRecorder::instance().record(
                rawrcam::diagnostics::RuntimeTraceStage::ZslDumpFail, 0, 0, -1, 0, 0, 1u, 0);
            LOGE("POST_SHUTTER_RZSL_FAIL %s", e.what());
        }
    };
    MultiframeOutputAdapter outputAdapter;
    // The render engine builds beside the merge: a lens switch, a return to the app or a new look drops it, and
    // rebuilding it (the look's tables, pipelines, a full-size image) costs ~200 ms after the merge (upstream #260).
    std::future<void> renderPrewarm;
    bool outputAdapterReady = false;
    // The base DNG is published like every output, only once the journal is durable. The journal is written while the
    // merge runs, so the base writer starts after the merge (or on the way out when the merge fails) instead of holding
    // the merge back until the journal is in.
    std::function<void()> startBaseDng;
    if (baseRequested) try {
            outputAdapter.initialize(ctx.vulkan.physicalDevice(), ctx.vulkan.device(), ctx.vulkan.queueFamily(),
                                     queueSubmit, ctx.rawWidth, ctx.rawHeight);
            outputAdapterReady = true;
            const auto baseReadBegin = std::chrono::steady_clock::now();
            auto basePacked = outputAdapter.readBase(job->frames[job->referenceIndex].raw.image);
            baseReadMs = wallMs(baseReadBegin);
            outputAdapter.reset();
            outputAdapterReady = false;
            auto baseFrame = makeCaptured(std::move(basePacked));
            baseDng.imageDescription = std::string(rawrcam::encoding::kCapturedWith) + "\nMultiframe base frame\n";
            auto context = std::make_shared<rawrcam::encoding::dng::DngCaptureContext>(std::move(baseDng));
            rawrcam::capture::persistence::attachFrameRecipes(*context, *baseFrame);
            startBaseDng = [&, baseFrame, context] {
                if (work->awaitDurable) work->awaitDurable();  // publishing: the journal must be durable first
                try {
                    baseStarted = baseWriter.start(baseFrame, std::move(*context));
                    if (!baseStarted) {
                        failDng(baseDisplayName, "base_dng_start_rejected");
                        basePublished = true;
                    }
                } catch (const std::exception& e) {
                    context->outputFd.reset();
                    failDng(baseDisplayName, std::string("base_output_failed: ") + e.what());
                    basePublished = true;
                }
            };
        } catch (const std::exception& e) {
            baseDng.outputFd.reset();
            failDng(baseDisplayName, std::string("base_output_failed: ") + e.what());
            basePublished = true;
        }

    std::optional<rawr::raw_gpu_pipeline::BurstRunResult> mergeResult;
    std::shared_ptr<rawrcam::imaging::RawSnapshot> mergedFrame;
    // project_cfa_u16 indexes black by physical position (colour order in metadata).
    // 16-bit merged DNG: widen codes so white maps to 65535 and the merge's
    // sub-code precision survives; HDR+ also projects from its full-precision
    // R32F CFA plane instead of the RGBA16F output.
    auto projectionFor = [&](const rawr::raw_gpu_pipeline::BurstRunResult& merged) {
        rawr::raw_multiframe_output::CfaProjectionParameters projection{};
        projection.blackByPhase =
            rawrcam::geometry::reorderRggbByCode(job->referenceMetadata.blackLevelPhysicalRggb, ctx.cfa);
        projection.whiteLevel = job->referenceMetadata.effectiveWhiteLevel;
        projection.cfa = ctx.cfa;
        projection.codeScale = rawr::raw_multiframe_output::sixteenBitCodeScale(projection.whiteLevel);
        projection.sourceIsCfaR32f = merged.cfaView != VK_NULL_HANDLE;
        return projection;
    };
    auto projectMerged = [&](const rawr::raw_gpu_pipeline::BurstRunResult& merged) {
        const auto projection = projectionFor(merged);
        return projection.sourceIsCfaR32f ? outputAdapter.projectMerged(merged.cfaImage, merged.cfaView, projection)
                                          : outputAdapter.projectMerged(merged.output, merged.outputView, projection);
    };
    std::optional<rawr::raw_multiframe_output::PackedRaw16> stitched;
    // Astro: the JPEG's CFA with the Astro look, when it was made; the DNG takes `stitched` (the linear stack).
    std::optional<rawr::raw_multiframe_output::PackedRaw16> astroLook;
    // Strip merge JPEG: the stitched CFA in the merged DNG's widened 16-bit codes, developed and written like a single
    // still after the merge arena is released, so the peak is the frame plus the develop. The develop normalizes with
    // the frame's black/white, so they are widened with the codes. Rounding back to sensor codes would throw away the
    // merge's sub-code precision: on a 10-bit sensor the denoised shadows collapse onto black and one-code steps
    // (flat black patches and single-colour speckle once the render lifts them).
    std::shared_ptr<rawrcam::imaging::RawSnapshot> stripJpegFrame;
    auto stripWideCodes = [&](const rawr::raw_multiframe_output::PackedRaw16& full) {
        auto captured = makeCaptured(full);
        const float codeScale =
            rawr::raw_multiframe_output::sixteenBitCodeScale(job->referenceMetadata.effectiveWhiteLevel);
        for (auto& black : captured->metadata.blackLevelPhysicalRggb) black *= codeScale;
        captured->metadata.effectiveWhiteLevel *= codeScale;
        return captured;
    };
    // Only encoding and saving are left: a switch to Video that waits for this photo can go on.
    auto gpuWorkDone = [&] {
        if (work->gpuWork.finish())
            LOGI("STILL_GPU_DONE requestId=%llu acceptedToDoneMs=%.1f", static_cast<unsigned long long>(requestId),
                 wallMs(work->acceptedAt));
    };
    auto renderStripJpeg = [&](std::shared_ptr<rawrcam::imaging::RawSnapshot> captured) {
        const auto begin = std::chrono::steady_clock::now();
        rawrcam::capture::SingleFrameCaptureDevelop develop(
            ctx.vulkan, ctx.queue0Mutex, ctx.filesDir,
            [](const std::string& line) { __android_log_print(ANDROID_LOG_INFO, "RawrCamNative", "%s", line.c_str()); });
        develop.setAssetManager(ctx.assetManager);
        if (!develop.start(captured, frozenTonemap, astroJpegGain > 0.0f ? astroJpegGain : frozenTonemap.aePostGain,
                           work->filmEnabled, work->filmLook, mergedJpeg)) {
            throw std::runtime_error("strip_jpeg_develop_rejected");
        }
        std::optional<rawrcam::capture::SingleFrameDevelopResult> result;
        while (!(result = develop.pollCompletion())) std::this_thread::sleep_for(std::chrono::milliseconds(5));
        gpuWorkDone();
        const auto& completed = result->completion;
        if (!completed.success) {
            develop.shutdown();
            throw std::runtime_error("strip_jpeg_render_failed: " + completed.error);
        }
        auto jpegContext = std::move(mergedJpeg);
        // EXIF orientation, exposure and lens tags (the merged-JPEG block that sets them does not run for strips).
        rawrcam::capture::applySingleFrameCaptureMetadata(jpegContext.output, *captured);
        jpegContext.output.appliedLensShadingCorrection = jpegContext.develop.lensShadingCorrectionEnabled;
        jpegContext.output.appliedFccSteps = jpegContext.develop.fccSteps;
        outputInfo.demosaicLabel = astro ? (motionCombine ? "single-frame demosaic on the long-exposure stack"
                                                          : "single-frame demosaic on the astro stack")
                                         : "single-frame demosaic on the stitched merge";
        outputInfo.jpegInput = astro ? (motionCombine == 1   ? "long-exposure stack CFA (Smooth: frames averaged)"
                                        : motionCombine == 2 ? "long-exposure stack CFA (Light trails: brightest moments)"
                                        : motionCombine == 3 ? "long-exposure stack CFA (Smooth handheld: frames aligned, then averaged)"
                                                             : "astro stack CFA (sky aligned on the stars, ground fixed; Astro look when applied)")
                                     : "stitched strip merge CFA";
        outputInfo.chromaDenoiseLabel = result->context && result->context->chromaDenoise
                                            ? "chroma (measured per image, merged)"
                                            : "off";
        {
            const bool filmActual = completed.filmRendered && !jpegContext.output.filmDescription.empty();
            jpegContext.output.imageDescription =
                buildExifHeader(job->referenceMetadata.flashMode == 2 /* TORCH */, astro) +
                buildParametersBlock(tuningView, outputInfo, toneUi, filmActual ? jpegContext.output.filmDescription : "",
                                     filmActual, mergeResult->frameCount, ctx.rawWidth, ctx.rawHeight) +
                buildSharpnessSection(baseFrameMode, job->pressWindowBase ? job->pressWindowScores : sharpnessScores, job->referenceIndex,
                                      static_cast<std::uint32_t>(job->frames.size()),
                                      tuning.mergeAlgorithm == kMergeAlgorithmRexture, job->pressWindowBase);
            jpegContext.output.hasMultiframeTimings = mergeResult.has_value();
            jpegContext.output.multiframeTimingsBlock = formatMultiframeTimings(mfStages, baseFrameMode);
            jpegContext.output.multiframeTotalMs = mfStages.multiframeTotalMs();
            jpegContext.output.mfBaseReadMs = baseReadMs;
            jpegContext.output.mfProjectMs = projectMs;
            jpegContext.output.acceptedAt = work->acceptedAt;
        }
        JpegCaptureWriter writer;
        const auto& px = result->pixels;
        const bool ultraHdr = jpegContext.output.ultraHdr.enabled && px.gainmapPixels && px.gainmapBytes > 0;
        // Dec 15: the render's GPU gain-map fit (CPU fit otherwise), as the merged path below.
        if (ultraHdr) jpegContext.output.fittedGainMap = completed.fittedGainMap;
        const bool accepted =
            ultraHdr ? writer.startUltraHdr(requestId, px.pixels, px.bytes, completed.width, completed.height,
                                            px.gainmapPixels, px.gainmapBytes, px.gainmapWidth, px.gainmapHeight,
                                            std::move(jpegContext.output))
                     : writer.start(requestId, px.pixels, px.bytes, completed.width, completed.height,
                                    std::move(jpegContext.output));
        if (!accepted) {
            develop.shutdown();
            throw std::runtime_error("strip_jpeg_writer_start_rejected");
        }
        std::optional<JpegWriteCompletion> done;
        while (!(done = writer.pollCompletion())) std::this_thread::sleep_for(std::chrono::milliseconds(5));
        develop.releasePixels();
        develop.shutdown();
        publishJpeg(*done);
        LOGI("MULTIFRAME_STRIP_JPEG requestId=%llu success=%d totalMs=%.1f", static_cast<unsigned long long>(requestId),
             done->success ? 1 : 0, wallMs(begin));
    };
    auto runStripJpeg = [&]() {
        if (!stripJpegFrame) return;
        try {
            renderStripJpeg(std::move(stripJpegFrame));
        } catch (const std::exception& e) {
            mergedJpeg.output.outputFd.reset();
            failJpeg(std::string("strip_jpeg_failed: ") + e.what());
            LOGE("MULTIFRAME_STRIP_JPEG_FAIL %s", e.what());
        }
        stripJpegFrame.reset();
        stripJpegPublished = true;
    };
    // Dec 14 (Paulo Gonçalves, utalpt/rawr xiaomi-17u fd226784 / 1612bf1c): merges conceal the hot pixels learned for
    // this lens and RAW size too, not only the HAL's list, at every exposure (his fork started at 1/8 s; ours learns
    // only sites seen twice, so it's safe at any speed). The merged DNG already had them fixed by the writer; this
    // reaches the merged JPEG. debug.rawr.merge_learned_hot 0 = the HAL's list only.
    {
        bool addLearned = true;
        char value[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.rawr.merge_learned_hot", value) > 0 && value[0] == '0') addLearned = false;
        if (!rawrcam::develop::hotPixelRule().on) addLearned = false;  // Settings → RAW → Hot pixel cleanup off
        const auto& camera = job->referenceMetadata.cameraContext;
        if (addLearned && camera) {
            const std::string mapKey = camera->lensId.empty() ? camera->cameraId : camera->lensId;
            const auto learned = rawrcam::develop::HotPixelMemory::known(mapKey, ctx.rawWidth, ctx.rawHeight);
            auto& map = job->referenceMetadata.hotPixelMap;
            std::unordered_set<std::int64_t> have;
            for (std::size_t i = 0; i + 1 < map.size(); i += 2)
                have.insert((std::int64_t(map[i + 1]) << 32) | std::uint32_t(map[i]));
            std::size_t added = 0;
            for (std::size_t i = 0; i + 1 < learned.size(); i += 2)
                if (have.insert((std::int64_t(learned[i + 1]) << 32) | std::uint32_t(learned[i])).second) {
                    map.push_back(learned[i]);
                    map.push_back(learned[i + 1]);
                    ++added;
                }
            LOGI("MULTIFRAME_LEARNED_HOT lens=%s reported=%zu learned=%zu added=%zu", mapKey.c_str(),
                 map.size() / 2 - added, learned.size() / 2, added);
        }
    }
    // X14U (Dec 21): warm-pixel clusters learned from earlier merges of this lens and size (HotPixelMemory::knownWarm) go
    // to the merge with the ones its mean finds; what this merge finds is counted after it (learnWarm below).
    const std::string warmKey = [&] {
        const auto& camera = job->referenceMetadata.cameraContext;
        return !camera ? std::string() : (camera->lensId.empty() ? camera->cameraId : camera->lensId);
    }();
    const auto knownWarm = warmKey.empty() || !rawrcam::develop::hotPixelRule().on ? std::vector<std::int32_t>{}
                                           : rawrcam::develop::HotPixelMemory::knownWarm(warmKey, ctx.rawWidth, ctx.rawHeight);
    std::vector<std::int32_t> foundWarm;
    try {
        auto& coordinator = ctx.burstCoordinator;
        if (jpegRequested && ctx.persistentEngine)
            try {
                develop::rendered::RenderedStillContext early{};
                if (job->referenceMetadata.cameraContext)
                    early.dcpProfile = job->referenceMetadata.cameraContext->dcpProfile;
                const auto superExtent = superResGrid.extent();
                early.width = superResPlanned ? superExtent.width : ctx.rawWidth;
                early.height = superResPlanned ? superExtent.height : ctx.rawHeight;
                develop::applyDevelopSettings(early, mergedJpeg.develop);
                // The full-size image only at 12 MP-class sizes: at 50 MP it would stand beside the merge's own memory.
                const bool frameSized = !superResPlanned && std::uint64_t(ctx.rawWidth) * ctx.rawHeight <= 16'000'000u;
                renderPrewarm = std::async(std::launch::async, [&ctx, early = std::move(early), frameSized] {
                    try {
                        const double ms = ctx.renderedStill.prewarm(ctx.vulkan, ctx.queue0Mutex, early, frameSized);
                        LOGI("MULTIFRAME_RENDER_PREWARM ms=%.1f frameSized=%d", ms, frameSized ? 1 : 0);
                    } catch (const std::exception& e) {
                        LOGE("MULTIFRAME_RENDER_PREWARM_FAILED %s", e.what());  // the render builds its engine as before
                    }
                });
            } catch (const std::exception& e) {
                LOGE("MULTIFRAME_RENDER_PREWARM_SKIPPED %s", e.what());
            }
        if (stripMode) {
            // Each window: its rows of every frame from the journal, merged and
            // projected like a whole burst, then crossfaded into the full CFA.
            const auto stripsBegin = std::chrono::steady_clock::now();
            rawr::raw_multiframe_output::PackedRaw16 packed;
            packed.width = ctx.rawWidth;
            packed.height = ctx.rawHeight;
            packed.rowStrideBytes = ctx.rawWidth * sizeof(std::uint16_t);
            packed.pixels.resize(std::size_t(packed.rowStrideBytes) * ctx.rawHeight);
            auto* full = reinterpret_cast<std::uint16_t*>(packed.pixels.data());
            const auto hotPixels = job->referenceMetadata.hotPixelMap;
            rawr::raw_gpu_pipeline::BurstStageTimings total{};
            for (const auto& window : strips) {
                diagnostics::CaptureStageTimer stripTiming("merge_strip", requestId, window.y0);
                CAPTURE_DEBUG_LOG("MERGE_STRIP_BEGIN requestId=%llu y0=%u rows=%u frames=%zu algorithm=%u",
                     static_cast<unsigned long long>(requestId), window.y0, window.rows, job->frames.size(), tuning.mergeAlgorithm);
                job->setRowWindow(window.y0, window.rows);
                auto& stripHot = job->referenceMetadata.hotPixelMap;
                stripHot.clear();
                for (std::size_t i = 0; i + 1 < hotPixels.size(); i += 2)
                    if (hotPixels[i + 1] >= int32_t(window.y0) && hotPixels[i + 1] < int32_t(window.y0 + window.rows)) {
                        stripHot.push_back(hotPixels[i]);
                        stripHot.push_back(hotPixels[i + 1] - int32_t(window.y0));
                    }
                {
                    std::vector<std::int32_t> stripWarm;
                    for (std::size_t i = 0; i + 1 < knownWarm.size(); i += 2)
                        if (knownWarm[i + 1] >= int32_t(window.y0) && knownWarm[i + 1] < int32_t(window.y0 + window.rows)) {
                            stripWarm.push_back(knownWarm[i]);
                            stripWarm.push_back(knownWarm[i + 1] - int32_t(window.y0));
                        }
                    coordinator.setKnownWarmSites(std::move(stripWarm));
                }
                diagnostics::CaptureStageTimer mergeTiming("merge_strip_compute_and_load", requestId, window.y0);
                auto merged = MergeProcessor::run(ctx.vulkan, coordinator, *job, ctx.rawWidth, window.rows, ctx.cfa,
                                                  tuning, false, queueSubmit, mergeSubmit);
                // Found sites back to frame rows; only each strip's written rows (the overlaps are merged twice).
                for (std::size_t i = 0; i + 1 < merged.warmSites.size(); i += 2) {
                    const int32_t y = merged.warmSites[i + 1] + int32_t(window.y0);
                    if (y >= int32_t(window.writeBegin) && y < int32_t(window.writeEnd)) {
                        foundWarm.push_back(merged.warmSites[i]);
                        foundWarm.push_back(y);
                    }
                }
                mergeTiming.finish();
                diagnostics::CaptureStageTimer projectionTiming("merge_strip_project_and_stitch", requestId, window.y0);
                if (!outputAdapterReady) {
                    outputAdapter.initialize(ctx.vulkan.physicalDevice(), ctx.vulkan.device(),
                                             ctx.vulkan.queueFamily(), mergeSubmit, ctx.rawWidth, window.rows);
                    outputAdapterReady = true;
                }
                const auto projectBegin = std::chrono::steady_clock::now();
                const auto packed = projectMerged(merged);
                projectMs += wallMs(projectBegin);
                writeStrip(full, ctx.rawWidth, window, reinterpret_cast<const std::uint16_t*>(packed.pixels.data()));
                projectionTiming.finish();
                const auto& t = merged.timings;
                CAPTURE_DEBUG_LOG("MERGE_STRIP_STAGES requestId=%llu y0=%u initMs=%.3f noiseMs=%.3f refMs=%.3f prepMs=%.3f alignMs=%.3f kernelMs=%.3f robustMs=%.3f accumMs=%.3f finalizeMs=%.3f totalMs=%.3f",
                     static_cast<unsigned long long>(requestId), window.y0, t.initializeMs, t.noiseEstimateMs,
                     t.referencePrepareMs + t.referenceStatsMs, t.companionPrepareMs, t.alignmentMs,
                     t.kernelStatsMs, t.robustnessMs, t.accumulationMs, t.finalizeMs, t.totalMs);
                total.initializeMs += t.initializeMs;
                total.noiseEstimateMs += t.noiseEstimateMs;
                total.referencePrepareMs += t.referencePrepareMs;
                total.referenceStatsMs += t.referenceStatsMs;
                total.companionPrepareMs += t.companionPrepareMs;
                total.alignmentMs += t.alignmentMs;
                total.kernelStatsMs += t.kernelStatsMs;
                total.robustnessMs += t.robustnessMs;
                total.accumulationMs += t.accumulationMs;
                total.finalizeMs += t.finalizeMs;
                total.totalMs += t.totalMs;
                LOGI("MULTIFRAME_STRIP y0=%u rows=%u write=%u..%u blend=%u mergeMs=%.1f", window.y0, window.rows,
                     window.writeBegin, window.writeEnd, window.blendEnd - window.writeBegin, t.totalMs);
                mergeResult = std::move(merged);
            }
            job->referenceMetadata.hotPixelMap = hotPixels;
            job->setRowWindow(0, 0);
            mergeResult->timings = total;
            mergeResult->outputExtent = {ctx.rawWidth, ctx.rawHeight};
            stitched = std::move(packed);
            LOGI("MULTIFRAME_STRIPS count=%zu totalMs=%.1f", strips.size(), wallMs(stripsBegin));
        } else if (astro) {
            diagnostics::CaptureStageTimer astroTiming("astro_stack", requestId);
            rawr::astro_stack::Config cfg;
            cfg.width = ctx.rawWidth;
            cfg.height = ctx.rawHeight;
            const auto blackByPhase =
                rawrcam::geometry::reorderRggbByCode(job->referenceMetadata.blackLevelPhysicalRggb, ctx.cfa);
            for (int i = 0; i < 4; ++i) cfg.black[i] = float(blackByPhase[std::size_t(i)]);
            cfg.white = float(job->referenceMetadata.effectiveWhiteLevel);
            // The merged DNG's widened 16-bit codes, as the strip merge writes them.
            cfg.outputScale = rawr::raw_multiframe_output::sixteenBitCodeScale(job->referenceMetadata.effectiveWhiteLevel);
            const auto frameCount = static_cast<std::uint32_t>(job->frames.size());
            cfg.reference = frameCount / 2;  // the sky is aligned to the middle frame
            cfg.combine = motionCombine;
            // Lens (Dec 7): the focal from LENS_INTRINSIC_CALIBRATION (active-array pixels, principal point about the
            // centre) scaled to this readout; the distortion is estimated from the stars (the 1x reports none).
            if (const auto& camera = job->referenceMetadata.cameraContext;
                camera && camera->lensIntrinsicCalibration.size() >= 4) {
                const auto& k = camera->lensIntrinsicCalibration;
                const float fx = k[0], cx = k[2], cy = k[3];
                const bool sameAspect = cx > 0.0f && cy > 0.0f &&
                    std::fabs(cy / cx - float(ctx.rawHeight) / float(ctx.rawWidth)) < 0.01f;
                if (fx > 0.0f && sameAspect) {
                    const float scale = float(ctx.rawWidth) / (2.0f * cx);
                    cfg.focalPx = fx * scale;
                    cfg.centerX = cx * scale - 0.5f;
                    cfg.centerY = cy * scale - 0.5f;
                }
            }
            // Dec 9 adb switches (one build compares): debug.rawr.astro_look 0 = no look (the JPEG is the plain
            // stack), 1 = global darkening (default: one offset per colour, keeps the sky's hue), 2 = regional
            // (experimental: light-pollution gradient removed, neutral sky); debug.rawr.astro_sky 0.02..1 = the
            // darkest sky's level after the look (default 0.1, Dec 10); debug.rawr.astro_sky_color 0..1 = how much of
            // the sky's own colour stays (default 0.3; 1 = hue kept as on Dec 9);
            // debug.rawr.astro_resample 0 = bilinear (as before Dec 9); debug.rawr.astro_clip 0 = clipped frames
            // averaged as before (no full-scale marking).
            {
                char prop[PROP_VALUE_MAX] = {};
                cfg.look = true;
                if (__system_property_get("debug.rawr.astro_look", prop) > 0) {
                    if (prop[0] == '0') cfg.look = false;
                    else if (prop[0] == '2') cfg.lookMode = 2;
                }
                if (__system_property_get("debug.rawr.astro_sky", prop) > 0) {
                    const float v = std::strtof(prop, nullptr);
                    if (v >= 0.02f && v <= 1.0f) cfg.lookSkyLevel = v;
                }
                if (__system_property_get("debug.rawr.astro_sky_color", prop) > 0) {
                    char* end = nullptr;
                    const float v = std::strtof(prop, &end);
                    if (end != prop && v >= 0.0f && v <= 1.0f) cfg.lookSkyColor = v;
                }
                if (__system_property_get("debug.rawr.astro_resample", prop) > 0 && prop[0] == '0') cfg.resample = 0;
                // Finer stars (Dec 30, AstroStack.h), in the JPEG and the DNG; 0 = the stack as before, to compare.
                cfg.fineStars = motionCombine == 0 &&
                                !(__system_property_get("debug.rawr.astro_fine", prop) > 0 && prop[0] == '0');
                cfg.greenOnDiagonal = ctx.cfa == 1 || ctx.cfa == 2;
                if (__system_property_get("debug.rawr.astro_clip", prop) > 0 && prop[0] == '0') cfg.clipFraction = 0.0f;
                // The white balance the JPEG develops with (the reference frame's colour state), per 2x2 position.
                std::array<float, 4> wbRggb{};
                for (std::size_t i = 0; i < 4; ++i) wbRggb[i] = float(job->referenceColor.baselineWbRggb[i]);
                const auto wbByPhase = rawrcam::geometry::reorderRggbByCode(wbRggb, ctx.cfa);
                for (int i = 0; i < 4; ++i) cfg.wbGains[i] = float(wbByPhase[std::size_t(i)]);
            }
            // Stars (Dec 26): the lens's falloff, built in for the 1x at f/1.63 and the 3x (Flat.h), replaces the
            // camera's shading map, which fades out in the dark. The JPEG renders evenly, the DNG's GainMap carries it,
            // and the look measures and darkens the sky as it will look evened out. Other lenses and apertures: the
            // camera's map.
            if (motionCombine == 0) {
                auto& reference = job->referenceMetadata;
                const char* falloff =
                    rawrcam::capture::applyBuiltinFalloff(reference, ctx.rawWidth, ctx.rawHeight, ctx.cfa, &cfg.lookGain);
                if (falloff) {
                    mergedJpeg.develop.lensShadingCorrectionEnabled = true;
                    cfg.lookGainCols = rawrcam::capture::kBuiltinFalloffCols;
                    cfg.lookGainRows = rawrcam::capture::kBuiltinFalloffRows;
                    // The sky's own slope (a glow at the horizon, dawn) goes too (Look.h, evenNight); 0 = one level taken off.
                    char prop[PROP_VALUE_MAX] = {};
                    cfg.lookEven = !(__system_property_get("debug.rawr.astro_even", prop) > 0 && prop[0] == '0');
                    // The Milky Way brought out of the even sky (Astro > MILKY WAY); the property 0..20 for trying others.
                    cfg.lookMilkyWay = gAstroMilkyWay.load(std::memory_order_relaxed);
                    if (__system_property_get("debug.rawr.astro_milkyway", prop) > 0) {
                        char* end = nullptr;
                        const float v = std::strtof(prop, &end);
                        if (end != prop && v >= 0.0f && v <= 20.0f) cfg.lookMilkyWay = v;
                    }
                }
                LOGI("ASTRO_FLAT %s lens=%s focal=%.2f f=%.2f raw=%ux%u", falloff ? falloff : "camera_map",
                     reference.cameraContext ? reference.cameraContext->lensId.c_str() : "?",
                     double(reference.focalLengthMm.value_or(0.0f)), double(reference.aperture.value_or(0.0f)),
                     ctx.rawWidth, ctx.rawHeight);
            }
            auto stacked = rawr::astro_stack::stack(
                cfg, frameCount,
                [&](std::uint32_t i, std::uint32_t y0, std::uint32_t rows, std::uint16_t* dst) {
                    job->readRows(i, y0, rows, dst);
                },
                [](const std::string& line) { LOGI("%s", line.c_str()); });
            rawr::raw_multiframe_output::PackedRaw16 packed;
            packed.width = ctx.rawWidth;
            packed.height = ctx.rawHeight;
            packed.rowStrideBytes = ctx.rawWidth * sizeof(std::uint16_t);
            packed.pixels.resize(std::size_t(packed.rowStrideBytes) * ctx.rawHeight);
            std::memcpy(packed.pixels.data(), stacked.cfa.data(), packed.pixels.size());
            stitched = std::move(packed);
            if (!stacked.lookCfa.empty()) {
                rawr::raw_multiframe_output::PackedRaw16 look;
                look.width = ctx.rawWidth;
                look.height = ctx.rawHeight;
                look.rowStrideBytes = ctx.rawWidth * sizeof(std::uint16_t);
                look.pixels.resize(std::size_t(look.rowStrideBytes) * ctx.rawHeight);
                std::memcpy(look.pixels.data(), stacked.lookCfa.data(), look.pixels.size());
                astroLook = std::move(look);
            }
            rawr::raw_gpu_pipeline::BurstRunResult r{};
            r.referenceIndex = cfg.reference;
            r.frameCount = frameCount;
            r.outputExtent = {ctx.rawWidth, ctx.rawHeight};
            r.timings.totalMs = stacked.totalMs;
            mergeResult = std::move(r);
            // JPEG brightness: the stacked sky background lifted to a dark night sky (Pixel keeps night skies dark
            // so they don't read as day), within a sane gain range. The DNG stays linear.
            constexpr float kSkyTarget = 0.035f;
            if (motionCombine == 0 && stacked.skyBackground > 0.0f)
                astroJpegGain = std::clamp(kSkyTarget / stacked.skyBackground, 0.5f, 32.0f);
            LOGI("ASTRO_STACK requestId=%llu frames=%u aligned=%u hot=%u skyStars=%u skyFraction=%.2f "
                 "skyBackground=%.4f k1=%.3f cornerResPx=%.2f clippedOut=%u fine=%d look=%d jpegGain=%.2f readMB=%.0f totalMs=%.0f",
                 static_cast<unsigned long long>(requestId), frameCount, stacked.alignedFrames, stacked.hotPixels,
                 stacked.skyStars, double(stacked.skyFraction), double(stacked.skyBackground),
                 double(stacked.distortionK1), double(stacked.cornerResidualPx), stacked.clippedOut,
                 stacked.fineStars ? 1 : 0, stacked.lookCfa.empty() ? 0 : 1, double(astroJpegGain),
                 double(stacked.bytesRead) / 1048576.0, stacked.totalMs);
        } else {
            diagnostics::CaptureStageTimer mergeTiming("merge_whole_compute_and_load", requestId);
            coordinator.setKnownWarmSites(knownWarm);
            mergeResult = MergeProcessor::run(ctx.vulkan, coordinator, *job, ctx.rawWidth, ctx.rawHeight, ctx.cfa,
                                              tuning, dumpRzslRequested, queueSubmit, mergeSubmit,
                                              superResGrid);
            foundWarm = mergeResult->warmSites;
        }
        coordinator.setKnownWarmSites({});
        // One sighting per site per merge; sites seen in two merges are hidden in single photos and later merges too.
        if (!warmKey.empty() && !foundWarm.empty()) {
            rawrcam::develop::HotPixelMemory::learnWarm(warmKey, ctx.rawWidth, ctx.rawHeight, foundWarm);
            LOGI("MULTIFRAME_WARM_LEARN lens=%s found=%zu known=%zu", warmKey.c_str(), foundWarm.size() / 2,
                 knownWarm.size() / 2);
        }
        if (work->awaitDurable) work->awaitDurable();  // outputs follow: the journal must be durable first
        if (startBaseDng) std::exchange(startBaseDng, {})();
        if (stripJpeg && stitched) try {
                stripJpegFrame = stripWideCodes(astroLook ? *astroLook : *stitched);  // before the merged DNG consumes it
                astroLook.reset();
                outputAdapter.releaseDngResources();  // per-strip projection buffers: nothing reads them any more
            } catch (const std::exception& e) {
                mergedJpeg.output.outputFd.reset();
                failJpeg(std::string("strip_jpeg_failed: ") + e.what());
                LOGE("MULTIFRAME_STRIP_JPEG_FAIL %s", e.what());
                stripJpegPublished = true;
            }
        // Merge timings feed both horizons (merged DNG and JPEG). Populate
        // here — not inside the merged-DNG gate below — so JPEG-only captures
        // (no merged DNG requested) still report the merge/alignment stages
        // instead of an all-zero block.
        {
            mfStages.baseReadMs = baseReadMs;
            mfStages.initMs = mergeResult->timings.initializeMs;
            mfStages.noiseMs = mergeResult->timings.noiseEstimateMs;
            mfStages.refPrepareMs = mergeResult->timings.referencePrepareMs;
            mfStages.refStatsMs = mergeResult->timings.referenceStatsMs;
            mfStages.companionPrepareMs = mergeResult->timings.companionPrepareMs;
            mfStages.alignMs = mergeResult->timings.alignmentMs;
            mfStages.kernelMs = mergeResult->timings.kernelStatsMs;
            mfStages.robustnessMs = mergeResult->timings.robustnessMs;
            mfStages.accumMs = mergeResult->timings.accumulationMs;
            mfStages.finalizeMs = mergeResult->timings.finalizeMs;
            mfStages.superResMs = mergeResult->timings.superResWallMs;
            const auto& t = mergeResult->timings;
            const auto& n = mergeResult->estimatedNoise;
            LOGI(
                "MULTIFRAME_MERGE_TIMING frames=%u noiseMs=%.1f refMs=%.1f prepMs=%.1f alignMs=%.1f "
                "kernelMs=%.1f robustMs=%.1f accumMs=%.1f finalizeMs=%.1f totalMs=%.1f noiseBurst=%d "
                "slope=%g offset=%g arenaImgMB=%.0f arenaBufMB=%.0f",
                mergeResult->frameCount, t.noiseEstimateMs, t.referencePrepareMs + t.referenceStatsMs,
                t.companionPrepareMs, t.alignmentMs, t.kernelStatsMs, t.robustnessMs, t.accumulationMs, t.finalizeMs,
                t.totalMs, mergeResult->noiseEstimated ? 1 : 0,
                .25f * (n.slopeBySite[0] + n.slopeBySite[1] + n.slopeBySite[2] + n.slopeBySite[3]),
                .25f * (n.offsetBySite[0] + n.offsetBySite[1] + n.offsetBySite[2] + n.offsetBySite[3]),
                double(mergeResult->physicalImageBytes) / (1024.0 * 1024.0),
                double(mergeResult->physicalBufferBytes) / (1024.0 * 1024.0));
            // X14U (Nov 17): the camera's noise profile (what single-frame and video denoise use) against the noise
            // measured from this burst, green sites, same units. ratio 1 = the profile is right for this ISO.
            if (mergeResult->noiseEstimated) {
                float camA = 0.0f, camB = 0.0f;
                const bool camKnown = rawrcam::develop::rendered::resolveDenoiseNoise(job->referenceMetadata, camA, camB);
                const float fitA = .5f * (n.slopeBySite[1] + n.slopeBySite[2]);
                const float fitB = .5f * (n.offsetBySite[1] + n.offsetBySite[2]);
                LOGI("NOISE_PROFILE_CHECK iso=%d exposureNs=%lld lens=%s fitA=%g fitB=%g camA=%g camB=%g ratioA=%.2f ratioB=%.2f",
                     int(job->referenceMetadata.sensitivity), (long long)job->referenceMetadata.exposureTimeNs,
                     job->referenceMetadata.cameraContext ? job->referenceMetadata.cameraContext->lensId.c_str() : "?",
                     fitA, fitB, camKnown ? camA : 0.0f, camKnown ? camB : 0.0f,
                     camKnown && camA > 0.0f ? fitA / camA : 0.0f, camKnown && camB > 0.0f ? fitB / camB : 0.0f);
            }
            // Wall time versus the GPU-timestamp stages above: chunks = submissions, gpu = summed GPU intervals, wait =
            // host blocked on the fence (GPU work plus queue latency), rec/sub = host recording and queue submit,
            // between = host time outside any submission.
            LOGI("MULTIFRAME_MERGE_WALL chunks=%u wallMs=%.1f chunkWallMs=%.1f gpuMs=%.1f waitMs=%.1f recMs=%.1f "
                 "subMs=%.1f betweenMs=%.1f idleMs=%.1f",
                 t.chunkCount, t.totalMs, t.chunkWallMs, t.chunkGpuMs, t.chunkWaitMs, t.chunkRecordMs, t.chunkSubmitMs,
                 t.totalMs - t.chunkWallMs, t.chunkWaitMs - t.chunkGpuMs);
            mfStages.mergeWallMs = t.totalMs;
            mfStages.mergeGpuMs = t.chunkGpuMs;
            mfStages.mergeWaitMs = t.chunkWaitMs;
            mfStages.cpuAlignedFrames = job->cpuAlignedFrames;
            mfStages.gpuAlignedFrames = job->gpuAlignedFrames;
            mfStages.initNote = mergeResult->resourcesReused
                                    ? "pipelines warm"
                                    : (mergeResult->pipelineCacheReused ? "pipeline cache reused" : "cold");
        }
        // The refined image, until the DNG projection and prepareRgb have read it.
        struct ReleaseSuperRes {
            rawr::raw_gpu_pipeline::AndroidBurstCoordinator& coordinator;
            ~ReleaseSuperRes() { coordinator.releaseSuperRes(); }
        } releaseSuperRes{coordinator};
        bool superRes = mergeResult->superResView != VK_NULL_HANDLE;
        const auto useSuperRes = [&](bool on) {
            superRes = on;
            nativeRgb = on || nativeRgbSetting;
            outputInfo.jpegInput = on ? (superResWindow ? "merged RGB, the zoom refined (Rexolution)" : "merged RGB refined to 24 MP (Rexolution)")
                                 : nativeRgb ? "merged RGB (Rexture native, no re-demosaic)" : "merged CFA";
        };
        if (superRes) useSuperRes(true);
        // 1A: the reference RAW stays pinned until prepareRgb consumes it for
        // the sensor-clip OR below. Non-reference frames were released by the
        // run callback; the reference release happens after prepareRgb (or
        // here on early exit paths that skip prepareRgb).
        bool referenceReleased = false;
        auto releaseReference = [&]() {
            if (job->pins) {  // Rawr 17U fork: FramePins.h
                if (!dumpRzslRequested) job->pins->merged(job->referenceIndex);
                return;
            }
            if (!dumpRzslRequested && !referenceReleased && job->snapshot &&
                (!job->pinsMayRelease || job->pinsMayRelease())) {
                job->snapshot->release(job->frames[job->referenceIndex].raw.ref.frameId);
                referenceReleased = true;
            }
        };
        auto& workerTrace = rawrcam::diagnostics::RuntimeTraceRecorder::instance();
        workerTrace.record(rawrcam::diagnostics::RuntimeTraceStage::MultiframeComplete,
                           job->referenceMetadata.timestampNs, job->refs[job->referenceIndex].frameId, -1, 0, 0,
                           mergeResult->frameCount,
                           static_cast<int64_t>((mergeResult->physicalImageBytes * 1000ull) / (1024ull * 1024ull)));

        if (!stripMode) try {
            // Projection reads merge-arena output: keep it on the merge queue
            // so no cross-queue handoff is needed (host fence covers readback).
            const auto initialize = [&](std::uint32_t width, std::uint32_t height) {
                outputAdapter.initialize(ctx.vulkan.physicalDevice(), ctx.vulkan.device(), ctx.vulkan.queueFamily(),
                                         mergeSubmit, width, height);
            };
            if (superRes) try {
                    initialize(mergeResult->superResExtent.width, mergeResult->superResExtent.height);
                } catch (const std::exception& e) {
                    LOGE("MULTIFRAME_REXOLUTION_OUTPUT_FAIL %s; the outputs are the ordinary merge", e.what());
                    useSuperRes(false);
                }
            if (!superRes) initialize(mergeResult->outputExtent.width, mergeResult->outputExtent.height);
            outputAdapterReady = true;
        } catch (const std::exception& e) {
            LOGE("MULTIFRAME_OUTPUT_INIT_FAIL %s", e.what());
        }

        if (mergedRequested && outputAdapterReady) {
            try {
                auto projection = projectionFor(*mergeResult);
                if (superRes) projection.sourceIsCfaR32f = false;
                const auto dngExtent = superRes ? mergeResult->superResExtent : mergeResult->outputExtent;
                const auto projectBegin = std::chrono::steady_clock::now();
                auto mergedPacked = stitched ? std::move(*stitched)
                                    : superRes ? outputAdapter.projectMerged(mergeResult->superResImage,
                                                                             mergeResult->superResView, projection)
                                               : projectMerged(*mergeResult);
                if (!stitched) projectMs = wallMs(projectBegin);
                mergedFrame = makeCaptured(std::move(mergedPacked));
                // DNG BlackLevel/WhiteLevel follow the widened code range.
                for (auto& black : mergedFrame->metadata.blackLevelPhysicalRggb) black *= projection.codeScale;
                mergedFrame->metadata.effectiveWhiteLevel *= projection.codeScale;
                LOGI("MULTIFRAME_DNG_16BIT scale=%.3f white=%.0f source=%s", projection.codeScale,
                     mergedFrame->metadata.effectiveWhiteLevel, astro ? "astro_stack" : projection.sourceIsCfaR32f ? "r32f" : "rgba16f");
                mergedDng.reconstructedGeometry = false;
                if (superRes) {
                    const auto fullWidth = superResWindow ? superResWindow->place.fullWidth : mergedFrame->width;
                    const auto fullHeight = superResWindow ? superResWindow->place.fullHeight : mergedFrame->height;
                    mergedDng.reconstructedGeometry =
                        !refineSensorGeometry(*mergedFrame, ctx.rawWidth, ctx.rawHeight, fullWidth, fullHeight);
                    mergedDng.refinedGrid = true;
                    if (superResWindow) mergedDng.refinedPlace = superResWindow->place;
                }
                // The merged DNG's NoiseProfile is measured from its own mosaic (every algorithm: the reference frame's
                // sensor profile describes one frame, and on some devices not even that). Where the mosaic cannot be
                // measured, HDR+ Quality (an exposure-weighted mean on the raw grid) falls back to the reference profile
                // scaled by its closed-form noise; Rexture (per-pixel weights) has none and keeps the reference profile.
                mergedDng.measureNoiseProfile = true;
                if (tuning.mergeAlgorithm != kMergeAlgorithmRexture && job->metadata.size() == job->frames.size()) {
                    mergedDng.noiseVarianceScale = mergedNoiseVarianceScale(job->metadata, job->referenceIndex);
                    LOGI("MULTIFRAME_DNG_NOISE shot=%.4f read=%.4f", (*mergedDng.noiseVarianceScale)[0],
                         (*mergedDng.noiseVarianceScale)[1]);
                }
                {
                    // Core merge/alignment stages were populated right after
                    // coordinator.run() (shared by both horizons); only the
                    // DNG-horizon projection time attaches here.
                    mfStages.baseReadMs = baseReadMs;
                    mfStages.projectMs = projectMs;
                    const std::string filmBlock = (work->filmEnabled && !mergedJpeg.output.filmDescription.empty())
                                                      ? mergedJpeg.output.filmDescription
                                                      : "";
                    auto dngTuningView = tuningView;
                    dngTuningView.outputScale = superRes ? float(superResGrid.scale) : tuningView.outputScale;
                    mergedDng.imageDescription =
                        buildExifHeader(job->referenceMetadata.flashMode == 2 /* TORCH */, astro) +
                        buildParametersBlock(dngTuningView, outputInfo, toneUi, filmBlock, work->filmEnabled,
                                             mergeResult->frameCount, dngExtent.width, dngExtent.height) +
                        buildSharpnessSection(baseFrameMode, job->pressWindowBase ? job->pressWindowScores : sharpnessScores, job->referenceIndex,
                                              static_cast<std::uint32_t>(job->frames.size()),
                                              tuning.mergeAlgorithm == kMergeAlgorithmRexture, job->pressWindowBase) +
                        "\nTIMINGS (through CFA projection): " +
                        rawrcam::encoding::jpeg::formatMs1(
                            dngSubtotalMs(baseReadMs, mfStages.multiframeTotalMs(), projectMs)) +
                        " ms\n" + formatMultiframeTimings(mfStages, baseFrameMode) +
                        formatOutputProjection(baseReadMs, projectMs) +
                        "\n(Processing subtotal excludes capture, queue, burst save/load and output encoding/write.)\n" +
                        (work->acceptedAt != std::chrono::steady_clock::time_point{}
                             ? "Elapsed since capture accepted (before DNG encoding/write): " +
                                   rawrcam::encoding::jpeg::formatMs1(wallMs(work->acceptedAt)) + " ms\n"
                             : "");
                }
                auto context = std::move(mergedDng);
                rawrcam::capture::persistence::attachFrameRecipes(context, *mergedFrame);
                mergedStarted = mergedWriter.start(mergedFrame, std::move(context));
                if (!mergedStarted) {
                    failDng(mergedDisplayName, "merged_dng_start_rejected");
                    mergedPublished = true;
                }
            } catch (const std::exception& e) {
                mergedDng.outputFd.reset();
                failDng(mergedDisplayName, std::string("merged_projection_failed: ") + e.what());
                mergedPublished = true;
            }
        } else if (mergedRequested) {
            mergedDng.outputFd.reset();
            failDng(mergedDisplayName, "merged_projection_unavailable");
            mergedPublished = true;
        }

        // Keep only the packed merged CFA + clip mask for multiframe JPEG, so merge
        // scratch can be released before the demosaic/render allocations. The
        // JPEG path demosaics the merged mosaic with the still Dual demosaicer:
        // the merge's own per-channel reconstruction is softer on fine texture.
        // DNG stays CFA (host copy in mergedFrame already done by
        // projectMerged/copyMapped). A prepare failure must only fail JPEG: the
        // DNG writer already holds a valid host copy, so never let it reach the
        // outer catch (which would mark the DNG as merge_failed).
        bool rgbPrepareFailed = false;
        bool sensorClipOrApplied = false;
        if (jpegRequested && outputAdapterReady) {
            try {
                const auto lsc = rawrcam::develop::highlight::LensShadingMapSnapshot::fromMetadata(
                    job->referenceMetadata, mergedJpeg.develop.lensShadingCorrectionEnabled);
                {
                    const auto& g = job->referenceMetadata.lensShadingMap;
                    float lo = 0.0f, hi = 0.0f;
                    std::size_t bad = 0, finite = 0;
                    for (const float v : g) {
                        if (!std::isfinite(v)) {
                            ++bad;
                            continue;
                        }
                        lo = (finite == 0 || v < lo) ? v : lo;
                        hi = (finite == 0 || v > hi) ? v : hi;
                        ++finite;
                    }
                    LOGI("MULTIFRAME_LSC_MAP enabled=%d map=%ux%u values=%zu min=%.3f max=%.3f nonfinite=%zu used=%d",
                         mergedJpeg.develop.lensShadingCorrectionEnabled ? 1 : 0, job->referenceMetadata.lensShadingMapWidth,
                         job->referenceMetadata.lensShadingMapHeight, g.size(), lo, hi, bad, lsc.valid() ? 1 : 0);
                }
                // 1A sensor OR: reference RAW (R16U, pre-LSC/WB) supplies
                // per-phase truth that merge dilution can hide. On the finer grid too:
                // its own values alone let the clip decision flip from pixel to
                // pixel, which the highlight reconstruction turned into speckles.
                rawr::raw_multiframe_output::SensorClipParams sensorClip{};
                // The adapter needs the CFA also where the reference's clip mask is not used (below). Left at 0 (RGGB),
                // the merged CFA was packed at the wrong sites on a BGGR sensor: doubled rows and columns in the JPEG.
                sensorClip.cfa = ctx.cfa;
                sensorClip.cfaWithoutClip = true;
                if (job->referenceIndex < job->frames.size() &&
                    job->frames[job->referenceIndex].raw.view != VK_NULL_HANDLE) {
                    sensorClip.refRawView = job->frames[job->referenceIndex].raw.view;
                    sensorClip.refWidth = ctx.rawWidth;
                    sensorClip.refHeight = ctx.rawHeight;
                    sensorClip.blackByPhase = job->referenceMetadata.blackLevelPhysicalRggb;
                    sensorClip.whiteLevel = job->referenceMetadata.effectiveWhiteLevel;
                    sensorClip.clipThreshold = 0.995f;
                }
                if (superRes) try {
                        // On the finer grid colour already comes from the red and blue samples themselves.
                        const auto begin = std::chrono::steady_clock::now();
                        outputAdapter.releaseDngResources();
                        auto refinedClip = sensorClip;
                        const auto shading =
                            superResWindow ? shadingInWindow(lsc, superResGrid, ctx.rawWidth, ctx.rawHeight) : lsc;
                        if (superResWindow)
                            refinedClip.refWindow = {superResGrid.x, superResGrid.y, superResGrid.width, superResGrid.height};
                        outputAdapter.prepareRgb(mergeResult->superResView, shading.width, shading.height, shading.gains,
                                                 refinedClip, {});
                        sensorClipOrApplied = outputAdapter.sensorClipOrApplied();
                        rgbPrepMs = wallMs(begin);
                    } catch (const std::exception& e) {
                        LOGE("MULTIFRAME_REXOLUTION_PREPARE_FAIL %s; the JPEG is the ordinary merge", e.what());
                        useSuperRes(false);
                        outputAdapter.initialize(ctx.vulkan.physicalDevice(), ctx.vulkan.device(), ctx.vulkan.queueFamily(),
                                                 mergeSubmit, mergeResult->outputExtent.width, mergeResult->outputExtent.height);
                    }
                coordinator.releaseSuperRes();
                if (!superRes) {
                    outputAdapter.releaseDngResources();
                    const auto rgbPrepBegin = std::chrono::steady_clock::now();
                    if (nativeRgb) {
                        // Rexture's red / blue between their own CFA sites alias into broad false-colour bands on fine
                        // texture; prepareRgb takes their smooth colour from the sites (see SiteChromaParams).
                        const auto wb = rawrcam::color::collapseRggbToRgb(job->referenceColor.baselineWbRggb);
                        rawr::raw_multiframe_output::SiteChromaParams siteChroma{};
                        siteChroma.enabled = wb[1] > 0.0f;
                        siteChroma.cfa = ctx.cfa;
                        siteChroma.whiteBalanceR = siteChroma.enabled ? wb[0] / wb[1] : 1.0f;
                        siteChroma.whiteBalanceB = siteChroma.enabled ? wb[2] / wb[1] : 1.0f;
                        if (mergeResult->noiseEstimated) {   // merged noise: burst fit / frames, as the multiframe chroma denoise
                            const float frames = mergeResult->effectiveFrames > 0.0f
                                                     ? std::max(mergeResult->effectiveFrames, 1.0f)
                                                     : float(std::max<std::uint32_t>(mergeResult->frameCount, 1u));
                            const auto& n = mergeResult->estimatedNoise;
                            siteChroma.noiseSlope =
                                .25f * (n.slopeBySite[0] + n.slopeBySite[1] + n.slopeBySite[2] + n.slopeBySite[3]) / frames;
                            siteChroma.noiseOffset =
                                .25f * (n.offsetBySite[0] + n.offsetBySite[1] + n.offsetBySite[2] + n.offsetBySite[3]) / frames;
                        }
                        outputAdapter.prepareRgb(mergeResult->outputView, lsc.width, lsc.height, lsc.gains, sensorClip,
                                                 siteChroma);
                    } else
                        outputAdapter.preparePackedCfa(mergeResult->outputView, lsc.width, lsc.height, lsc.gains, sensorClip);
                    rgbPrepMs = wallMs(rgbPrepBegin);
                    sensorClipOrApplied = outputAdapter.sensorClipOrApplied();
                    LOGI("MULTIFRAME_SENSOR_CLIP applied=%d ref=%ux%u out=%ux%u", sensorClipOrApplied ? 1 : 0,
                         sensorClip.refWidth, sensorClip.refHeight, mergeResult->outputExtent.width,
                         mergeResult->outputExtent.height);
                }
            } catch (const std::exception& e) {
                LOGE("MULTIFRAME_RGB_PREPARE_FAIL %s (DNG unaffected)", e.what());
                rgbPrepareFailed = true;
            }
            // Reference pin held for the sensor OR above; release now that
            // prepareRgb has fence-waited the merged+raw reads.
            releaseReference();
        } else {
            outputAdapter.reset();
            outputAdapterReady = false;
            releaseReference();
        }
        {
            // ORDERING: prepareRgb above synchronously copies linear_output
            // (fence-waited inside prepareRgb) before releaseScratch below
            // destroys the merge arena. Do not swap: the merge output view
            // must be consumed before the arena is released (UAF otherwise).
            const long pages = sysconf(_SC_PHYS_PAGES);
            const long pageSize = sysconf(_SC_PAGESIZE);
            const unsigned long long totalRam =
                (pages > 0 && pageSize > 0)
                    ? static_cast<unsigned long long>(pages) * static_cast<unsigned long long>(pageSize)
                    : 0ull;
            // Retain only what the next burst can use without starving the
            // still render that follows this one. The old freeram test ignores
            // reclaimable cache and would keep a multi-GiB 50 MP arena next to
            // the JPEG render. Arena bytes are the merge run's own report.
            constexpr std::uint64_t kMaxRetainedArenaBytes = 1536ull * 1024u * 1024u;
            const std::uint64_t arenaBytes = mergeResult->physicalImageBytes + mergeResult->physicalBufferBytes;
            const std::uint64_t availRam = readMemAvailableBytes();
            const bool retainArena = totalRam >= 12ull * 1024ull * 1024ull * 1024ull &&
                                     arenaBytes <= kMaxRetainedArenaBytes &&
                                     // X14U (Dec 25): the arena is already out of what is available, so keeping it takes
                                     // nothing more (it was counted twice: thrown away with 4.4 GB free).
                                     availRam >= kMergeMemoryKeepFreeBytes;
            LOGI("MULTIFRAME_ARENA retain=%d totalRamGB=%.1f availMB=%.0f arenaMB=%.0f", retainArena ? 1 : 0,
                 double(totalRam) / (1024.0 * 1024.0 * 1024.0), double(availRam) / (1024.0 * 1024.0),
                 double(arenaBytes) / (1024.0 * 1024.0));
            if (!retainArena || stripJpeg) coordinator.releaseScratch();
        }

        if (jpegRequested) {
            if (renderPrewarm.valid()) renderPrewarm.get();
            // Declared outside try so the catch below can release mapped
            // pixels after a worker exception (persistent-engine poison).
            develop::rendered::StillImageRenderer localRendered(ctx.filesDir);
            // Per capture, like the single-frame still demosaicers. VNG4 alone
            // has no merged-CFA entry point and falls back to RCD+VNG4.
            develop::demosaic::amaze::AmazeStillProcessor mergedAmaze;
            develop::demosaic::dual::DualStillProcessor mergedDual;
            develop::demosaic::rcd::RcdStillProcessor mergedRcd;
            develop::rendered::StillImageRenderer& rendered =
                ctx.persistentEngine ? ctx.renderedStill : localRendered;
            try {
                if (!job->referenceMetadata.cameraContext) {
                    throw std::runtime_error("missing_camera_context");
                }
                const auto& camera = *job->referenceMetadata.cameraContext;
                const uint32_t turns = rawrcam::geometry::presentationQuarterTurns(
                    camera.geometry.sensorOrientationDegrees, mergedJpeg.output.deviceRotationDegrees);
                mergedJpeg.output.exifOrientation = turns == 1u ? 6u : (turns == 2u ? 3u : (turns == 3u ? 8u : 1u));
                mergedJpeg.output.exposureTimeNs = job->referenceMetadata.exposureTimeNs;
                mergedJpeg.output.sensitivity = rawrcam::encoding::jpeg::exifIsoFor(
                    mergedJpeg.output.sensitivity, job->referenceMetadata.sensitivity);
                rawrcam::encoding::jpeg::applyRawrAeIso(mergedJpeg.output, frozenTonemap.aePostGain);
                mergedJpeg.output.aperture = job->referenceMetadata.aperture;
                mergedJpeg.output.focalLengthMm = job->referenceMetadata.focalLengthMm;
                mergedJpeg.output.digitalZoomRatio = rawrcam::encoding::jpeg::captureDigitalZoomRatio(
                    camera.geometry.activeArray, job->referenceMetadata.scalerCropRegion);
                mergedJpeg.output.captureSensorSizeMm = camera.sensorPhysicalSizeMm;
                mergedJpeg.output.captureLensFacing = camera.lensFacing;
                const auto widestAperture = rawrcam::encoding::widestLensAperture(camera.availableApertures);
                mergedJpeg.output.captureLensOptics =
                    rawrcam::encoding::lensIdentityOptics(camera.availableFocalLengthsMm, widestAperture);
                mergedJpeg.output.lensSpecification =
                    rawrcam::encoding::lensSpecification(camera.availableFocalLengthsMm, widestAperture);
                mergedJpeg.output.maxApertureValue = rawrcam::encoding::lensApertureValue(widestAperture);
                if (rgbPrepareFailed) {
                    throw std::runtime_error("merged_rgb_prepare_failed");
                }
                if (outputAdapter.rgbImage() == VK_NULL_HANDLE || outputAdapter.clipView() == VK_NULL_HANDLE) {
                    throw std::runtime_error("merged_cfa_unavailable");
                }
                const auto jpegExtent = superRes ? mergeResult->superResExtent : mergeResult->outputExtent;
                const std::uint32_t mergedW = jpegExtent.width;
                const std::uint32_t mergedH = jpegExtent.height;
                const auto demosaicBegin = std::chrono::steady_clock::now();
                const auto geometry = develop::StillDemosaicGeometry::SensorNative;
                VkQueue demosaicQueue = useMfQueue ? mfQueue : VK_NULL_HANDLE;
                std::mutex* demosaicMutex = useMfQueue ? &ctx.vulkan.mfSubmitMutex() : nullptr;
                std::optional<develop::demosaic::StillCompletion> demosaicDone;
                VkImage demosaicedImage = VK_NULL_HANDLE;
                VkImageView demosaicedView = VK_NULL_HANDLE;
                auto runDemosaic = [&](auto& processor, auto&& start) {
                    if (!start()) throw std::runtime_error("merged_demosaic_start_rejected");
                    while (!(demosaicDone = processor.pollCompletion())) {
                        std::this_thread::sleep_for(std::chrono::milliseconds(2));
                    }
                    if (!demosaicDone->success)
                        throw std::runtime_error("merged_demosaic_failed: " + demosaicDone->error);
                    processor.releaseWorkspaceKeepOutput();
                    demosaicedImage = processor.outputImage();
                    demosaicedView = processor.outputView();
                };
                const auto algorithm = mergedJpeg.develop.demosaicAlgorithm;
                if (nativeRgb) {
                    // The merged RGB (LSC applied, clamped) is already the render input.
                    demosaicDone.emplace();
                    demosaicDone->success = true;
                    demosaicedImage = outputAdapter.rgbImage();
                    demosaicedView = outputAdapter.rgbView();
                    outputInfo.demosaicLabel = superRes ? "none (Rexolution RGB)" : "none (Rexture merged RGB)";
                    outputInfo.dualLabel = "n/a";
                } else if (algorithm == develop::DemosaicAlgorithm::Amaze) {
                    mergedAmaze.configure(ctx.vulkan, ctx.queue0Mutex, camera.cameraContextGeneration,
                                          camera.cameraId, mergedW, mergedH, ctx.cfa, geometry, demosaicQueue,
                                          demosaicMutex, /*externalPackedInput=*/true);
                    runDemosaic(mergedAmaze, [&] {
                        return mergedAmaze.startExternalPacked(outputAdapter.rgbImage(), outputAdapter.rgbView(),
                                                         job->referenceColor.baselineWbRggb, requestId,
                                                         job->referenceMetadata.timestampNs);
                    });
                    outputInfo.demosaicLabel = "AMaZE (merged CFA)";
                    outputInfo.dualLabel = "n/a";
                } else if (algorithm == develop::DemosaicAlgorithm::Rcd) {
                    mergedRcd.configure(ctx.vulkan, ctx.queue0Mutex, camera.cameraContextGeneration, camera.cameraId,
                                        mergedW, mergedH, ctx.cfa,
                                        develop::demosaic::rcd::RcdStillInputMode::SharedHighlightPacked, geometry,
                                        demosaicQueue, demosaicMutex, /*externalPackedInput=*/true);
                    runDemosaic(mergedRcd, [&] {
                        return mergedRcd.startExternalPacked(outputAdapter.rgbImage(), outputAdapter.rgbView(),
                                                             requestId, job->referenceMetadata.timestampNs);
                    });
                    outputInfo.demosaicLabel = "RCD (merged CFA)";
                    outputInfo.dualLabel = "n/a";
                } else {
                    const bool amazePrimary = algorithm == develop::DemosaicAlgorithm::DualAmazeVng4;
                    mergedDual.configure(ctx.vulkan, ctx.queue0Mutex, camera.cameraContextGeneration, camera.cameraId,
                                         mergedW, mergedH, ctx.cfa, mergedJpeg.develop.dualAutoContrast,
                                         mergedJpeg.develop.dualContrastPercent,
                                         mergedJpeg.develop.pipelineDiagnosticsEnabled, geometry, demosaicQueue,
                                         demosaicMutex, /*externalPackedInput=*/true,
                                         amazePrimary ? ::dual::Primary::Amaze : ::dual::Primary::Rcd);
                    runDemosaic(mergedDual, [&] {
                        return mergedDual.startExternalPacked(outputAdapter.rgbImage(), outputAdapter.rgbView(),
                                                              requestId, job->referenceMetadata.timestampNs,
                                                              job->referenceColor.baselineWbRggb);
                    });
                    outputInfo.demosaicLabel = std::string(mergedDual.algorithmName()) + " (merged CFA)";
                    outputInfo.dualLabel =
                        mergedJpeg.develop.dualAutoContrast
                            ? std::string("auto")
                            : rawrcam::encoding::jpeg::formatMs1(mergedJpeg.develop.dualContrastPercent) + "%";
                }
                const double demosaicMs = wallMs(demosaicBegin);
                VkImage clipStateImage = outputAdapter.clipImage();
                VkImageView clipStateView = outputAdapter.clipView();
                if (demosaicedImage == VK_NULL_HANDLE || demosaicedView == VK_NULL_HANDLE ||
                    clipStateView == VK_NULL_HANDLE) {
                    throw std::runtime_error("merged_demosaic_output_unavailable");
                }
                LOGI("MULTIFRAME_JPEG_INPUT mode=merged_cfa demosaic=%s requestId=%llu raw=%ux%u setupMs=%.1f demosaicMs=%.1f",
                     outputInfo.demosaicLabel.c_str(), static_cast<unsigned long long>(requestId), mergedW, mergedH,
                     demosaicDone->setupMs, demosaicMs);

                const rawrcam::color::math::Vec3 whiteBalanceRgb =
                    rawrcam::color::collapseRggbToRgb(job->referenceColor.baselineWbRggb);
                RenderedStillContext renderedContext{};
                if (job->referenceMetadata.cameraContext)
                    renderedContext.dcpProfile = job->referenceMetadata.cameraContext->dcpProfile;
                renderedContext.dcpWeight1 = job->referenceColor.calibrationWeight1;
                renderedContext.requestId = requestId;
                renderedContext.timestampNs = job->referenceMetadata.timestampNs;
                renderedContext.width = mergedW;
                renderedContext.height = mergedH;
                renderedContext.presentationQuarterTurns = turns;
                renderedContext.whiteBalanceRgb = whiteBalanceRgb;
                renderedContext.cameraToWorkingColumnMajor =
                    rawrcam::color::math::cameraToWorkingColumnMajor(job->referenceColor.cameraToLinearSrgbRowMajor);
                renderedContext.tonemapParams = frozenTonemap;
                // Film state rides the merge job (same shutter-time snapshot
                // semantics as single-frame): full look + sensor matrix.
                renderedContext.filmEnabled = work->filmEnabled;
                renderedContext.filmTiled = uint64_t(renderedContext.width) * renderedContext.height >= 12000000u &&
                                            (!work->filmLook.grainEnabled || work->filmLook.grainModel != 2);
                renderedContext.filmLook = work->filmLook;
                renderedContext.sensorToLinearSrgb = job->referenceColor.cameraToLinearSrgbRowMajor;
                develop::applyDevelopSettings(renderedContext, mergedJpeg.develop);
                renderedContext.mergedInput = true;
                // The single-frame denoisers (Image > Denoise: wavelet) never
                // runs here; Kotlin resolves them off and native
                // enforces it. The multiframe Chroma Denoise toggle instead runs
                // the profiled wavelet chroma-only (forceY 0: luma untouched) on
                // the merged image, with the burst-fitted green noise divided by
                // the merged frame count (the merged noise level). A larger
                // assumed noise makes the wavelet's per-band thresholds erase
                // texture, so the single-frame profile is never used.
                renderedContext.denoiseStrength = 0.0f;
                outputInfo.chromaDenoiseLabel = "off";
                if (mergedJpeg.develop.multiframeChromaDenoise && !develop::rendered::legacyDenoiseRequested()) {
                    // Chroma denoise measures the merged image's noise level itself (burst-fit model not needed).
                    renderedContext.chromaDenoise = true;
                    renderedContext.chromaMerged = true;
                    // X14U (Dec 21): the reference frame's noise profile (b / a) anchors the ceiling on the measured model.
                    {
                        float pa = 0.0f, pb = 0.0f;
                        if (develop::rendered::resolveDenoiseNoise(job->referenceMetadata, pa, pb) && pa > 0.0f && pb >= 0.0f)
                            renderedContext.chromaProfileRatio = pb / pa;
                    }
                    outputInfo.chromaDenoiseLabel = "chroma (measured per image, merged)";
                } else if (mergedJpeg.develop.multiframeChromaDenoise) {
                    const auto& n = mergeResult->estimatedNoise;
                    // HDR+ Quality reports the frames' worth of averaging the merged image got: frames gated out of moving
                    // tiles do not lower the noise there. Rexture divides by the burst, but at most by
                    // kRextureChromaModelFrames: its grain evening (rx_even) already holds the merged colour noise at one
                    // level from about 4 frames on (a 12-frame burst left as much as a 4-frame one), so dividing by the
                    // whole burst weakened this denoise 3x from 4 to 12 frames and 12-frame shots kept 2.6x the colour
                    // noise of 4-frame ones. Capped, 8 and 12 frames come out as clean as 4 and keep more colour detail;
                    // 2 and 4 frames are unchanged.
                    constexpr std::uint32_t kRextureChromaModelFrames = 4u;
                    const float frames =
                        mergeResult->effectiveFrames > 0.0f
                            ? std::max(mergeResult->effectiveFrames, 1.0f)
                            : float(std::clamp<std::uint32_t>(mergeResult->frameCount, 1u, kRextureChromaModelFrames));
                    const float a = .5f * (n.slopeBySite[1] + n.slopeBySite[2]) / frames;
                    const float b = .5f * (n.offsetBySite[1] + n.offsetBySite[2]) / frames;
                    if (mergeResult->noiseEstimated && std::isfinite(a) && a > 0.0f && std::isfinite(b) && b >= 0.0f) {
                        renderedContext.denoiseStrength = 1.0f;
                        renderedContext.denoiseDetail = 1.0f;
                        renderedContext.denoiseForceY = 0.0f;
                        // 5 wavelet scales (about 1 to 32 px), not 7: the 64 and 128 px scales cost about half the denoise
                        // (12 MP on the Mac: 142 -> 69 ms) and change nothing visible on 2-4 frame ISO 700-1300 bursts (large
                        // flat areas 2-5 % more colour variation, chart noise within 3 %, colour kept and edges slightly better).
                        renderedContext.denoiseMaxScale = 5;
                        // Colour axes of the white-balanced image on an exact VST: darktable's rows (built for
                        // white-balanced input) on this pre-WB image left pre-WB grey alone, magenta / green after
                        // white balance, so with luma untouched that noise survived at every scale as blotches.
                        renderedContext.denoiseWbColourAxes = true;
                        // Colour thresholds from the noise (k x band noise) with the garrote shrink, not darktable's
                        // BayesShrink: that takes the signal from the whole tile, ~0 in a mostly neutral tile, so every
                        // colour detail went (small coloured objects kept 7-45% of their colour) whatever the force.
                        // k 0.75 on synthetic 7-frame Rexture noise, deep / dark / mid grey (tmp/crush/tradeoff.py):
                        // colour noise left 7 / 6 / 5% (shipping 13 / 11 / 9%), at the 32 px blotch scale 4 / 3 / 3%
                        // (36 / 11 / 6%); object colour kept 29-64 / 39-83 / 43-92% (17-30 / 8-33 / 7-45%); edge bleed
                        // as without denoise.
                        renderedContext.denoiseNoiseThresholdUv = 0.75f;
                        renderedContext.denoiseGarrote = true;
                        // The merged image reaching the render carries lens shading (prepareRgb / preparePackedCfa apply
                        // renderedContext.lensShading): a corner with gain g holds g to g^2 times the noise variance the
                        // burst model gives, and was left blotchy. Scale the model by the gain.
                        renderedContext.denoiseShadingAware = true;
                        renderedContext.denoiseEdgeK = 0.2f;
                        renderedContext.denoiseNoiseA = a;
                        renderedContext.denoiseNoiseB = b;
                        outputInfo.chromaDenoiseLabel =
                            "wavelet chroma (burst noise / " + std::to_string(frames) + ")";
                    } else {
                        outputInfo.chromaDenoiseLabel = "skipped (no burst noise fit)";
                    }
                }
                renderedContext.multiframeSensorClipOrApplied = sensorClipOrApplied;
                renderedContext.clipFromMultiframe = true;
                renderedContext.diagnosticsEnabled = mergedJpeg.develop.pipelineDiagnosticsEnabled;
                renderedContext.cfaPattern = camera.rawPreviewCfa;
                renderedContext.lensShading = develop::highlight::LensShadingMapSnapshot::fromMetadata(
                    job->referenceMetadata, mergedJpeg.develop.lensShadingCorrectionEnabled);
                // X14U: a refined zoom is a part of the frame: the shading of that part, and the lens calibration placed in it.
                const bool refinedZoom = superRes && superResWindow;
                if (superRes) renderedContext.rawPixelScale = float(superResGrid.scale);
                if (refinedZoom)
                    renderedContext.lensShading =
                        shadingInWindow(renderedContext.lensShading, superResGrid, ctx.rawWidth, ctx.rawHeight);
                // Lens profile calibration scaled to the merge output (Camera2's
                // pixel-array model doesn't fit merged or super-resolved grids).
                if (capture::applyProfileLensDistortion(renderedContext, *job->referenceMetadata.cameraContext,
                                                        refinedZoom ? ctx.rawWidth : renderedContext.width,
                                                        refinedZoom ? ctx.rawHeight : renderedContext.height,
                                                        mergedJpeg.develop.distortionCorrectionEnabled) &&
                    renderedContext.distortionCorrectionEnabled)
                    LOGI("DISTORTION_CORRECTION_APPLY model=rational source=profile merged=%ux%u",
                         renderedContext.width, renderedContext.height);
                if (refinedZoom) {
                    renderedContext.lensFrameOrigin = {float(superResGrid.x), float(superResGrid.y)};
                    renderedContext.lensFrameScale = float(1.0 / superResGrid.scale);
                    mergedJpeg.output.refinedZoom = superResWindow->zoom;
                }
                renderedContext.ultraHdrEnabled = mergedJpeg.output.ultraHdr.enabled;
                const auto& uh = mergedJpeg.output.ultraHdr;
                renderedContext.gainmapParams = uh.toGainmapParams();
                // Fit the same pixels the JPEG writer will encode. Diagnostics sample the original wide map.
                // X14U fork: upstream's raw edge crop (#150) isn't in this fork, so there are no cropped edges.
                const bool cropEdges = false;
                const uint64_t pixels = uint64_t(renderedContext.width) * renderedContext.height;
                if (tuning.mergeAlgorithm == kMergeAlgorithmRexture && uh.enabled && uh.fullResMap &&
                    uh.gamma == 1.f && uh.gainMapMinLog2 == 0.f && uh.gainMapMaxLog2 > 0.f &&
                    uh.offsetSdr > 0.f && uh.offsetHdr > 0.f &&
                    !cropEdges && !renderedContext.diagnosticsEnabled && pixels <= 13'000'000)
                    renderedContext.gainMapFitParams = uh;
                // HDR gainmap input is camera RGB: same calibrated matrix the
                // tonemap/film path uses (never the AP1->sRGB default).
                renderedContext.gainmapCstRowMajor = job->referenceColor.cameraToLinearSrgbRowMajor;
                renderedContext.hasGainmapCst = true;
                // Scene-exposure match (see SingleFrameCoordinator): the SDR
                // base contains the capture exposure gain, the HDR tap does
                // not. frozenTonemap carries aePostGain + exposureEV for the
                // tonemap path; the film path mirrors its folded EV.
                if (renderedContext.filmEnabled) {
                    renderedContext.gainmapParams.hdrExposure =
                        std::exp2(rawrcam::color::filmExposureEv(renderedContext.filmLook, frozenTonemap.aePostGain));
                } else {
                    renderedContext.gainmapParams.hdrExposure =
                        std::max(frozenTonemap.aePostGain, 1.0e-6f) * std::exp2(frozenTonemap.exposureEV);
                }
                // Persistent-engine toggle (Settings > Experimental > Persistent
                // Engine): member reuse across captures vs. a function-local
                // with today's per-capture lifecycle, bit-for-bit. On the
                // persistent path release pixels only so cached engines
                // survive; reset() would recompile the gainmap compute
                // pipeline every shot. reset() still self-heals leaked
                // busy/completion state on the per-capture path.
                LOGI("MULTIFRAME_RENDER_ENGINE mode=%s", ctx.persistentEngine ? "persistent" : "per-capture");
                if (ctx.persistentEngine) {
                    rendered.releasePixels();
                } else {
                    rendered.reset();
                }
                rendered.setAssetManager(ctx.assetManager);
                // Still chain on the multiframe queue when present: the film
                // render alone holds the GPU ~500ms, which would stall every
                // preview submit behind it in queue0's FIFO. Same family, so
                // no ownership transfers; CPU fence-waits already order the
                // demosaic -> render handoff across queues.
                if (!rendered.start(ctx.vulkan, ctx.queue0Mutex, renderedContext, demosaicedImage, demosaicedView,
                                    clipStateImage, clipStateView, useMfQueue ? mfQueue : VK_NULL_HANDLE,
                                    useMfQueue ? &ctx.vulkan.mfSubmitMutex() : nullptr)) {
                    throw std::runtime_error("merged_render_start_rejected");
                }
                std::optional<RenderedStillCompletion> renderedDone;
                while (!renderedDone) {
                    renderedDone = rendered.pollCompletion();
                    if (!renderedDone) {
                        std::this_thread::sleep_for(std::chrono::milliseconds(5));
                    }
                }
                gpuWorkDone();
                if (renderedDone->filmFallbackMemory) {
                    persistence::markFilmFallback(persistence::jobPath(ctx.filesDir, baseDisplayName));
                    mergedJpeg.output.outputFd.reset();
                    JpegWriteCompletion fallback{};
                    fallback.requestId = requestId;
                    fallback.displayName = jpegDisplayName;
                    fallback.error = "film_memory_saved_as_dng";
                    fallback.filmFallbackMemory = true;
                    publishJpeg(fallback);
                    jpegPublished = true;
                    rendered.releasePixels();
                } else {
                    if (!renderedDone->success) {
                        throw std::runtime_error(renderedDone->error);
                    }
                    mergedJpeg.output.colorProcessingMs = renderedDone->colorProcessingMs;
                    mergedJpeg.output.highlightReconstructionMs = renderedDone->highlightReconstructionMs;
                    mergedJpeg.output.refinementMs = renderedDone->refinementMs;
                    mergedJpeg.output.tonemapMs = renderedDone->tonemapMs;
                    mergedJpeg.output.lookStageMs = renderedDone->lookStageMs;
                    mergedJpeg.output.denoiseMs = renderedDone->denoiseMs;
                    mergedJpeg.output.gainmapMs = renderedDone->gainmapMs;
                    mergedJpeg.output.postTailMs = renderedDone->postTailMs;
                    mergedJpeg.output.captureSharpenMs = renderedDone->captureSharpenMs;
                    mergedJpeg.output.highlightStage = renderedDone->highlightStage;
                    mergedJpeg.output.defringeEnabled = renderedDone->defringeEnabled;
                    mergedJpeg.output.renderSetupMs = renderedDone->renderSetupMs;
                    mergedJpeg.output.renderEngineBuildMs = renderedDone->engineBuildMs;
                    mergedJpeg.output.demosaicSetupMs = demosaicDone->setupMs;
                    mergedJpeg.output.queueGapsMs = renderedDone->queueGapsMs;
                    mergedJpeg.output.readbackMs = renderedDone->readbackMs;
                    mergedJpeg.output.filmRendered = renderedDone->filmRendered;
                    mergedJpeg.output.filmFallbackMemory = renderedDone->filmFallbackMemory;
                    // Demosaic covers the CFA packing and the merged-CFA demosaic.
                    mergedJpeg.output.demosaicMs = rgbPrepMs + demosaicMs;
                    mergedJpeg.output.renderTotalMs = mergedJpeg.output.demosaicMs + renderedDone->totalMs;
                    // The JPEG description is what gallery apps (e.g. Google Photos)
                    // show. Assembled here — after render — so the film block
                    // reflects what actually rendered rather than what was
                    // requested: film can fall back to tonemap (RAM gate, record
                    // fault) after the intent was frozen. The writer appends the
                    // unified TIMINGS section post-encode. (The merged DNG keeps
                    // the shutter-time intent: it is written before render runs.)
                    {
                        const bool filmActual =
                            mergedJpeg.output.filmRendered && !mergedJpeg.output.filmDescription.empty();
                        const std::string filmBlock = filmActual ? mergedJpeg.output.filmDescription : "";
                        auto jpegTuningView = tuningView;
                        jpegTuningView.outputScale = superRes ? float(superResGrid.scale) : tuningView.outputScale;
                        mergedJpeg.output.imageDescription =
                            buildExifHeader(job->referenceMetadata.flashMode == 2 /* TORCH */, astro) +
                            buildParametersBlock(jpegTuningView, outputInfo, toneUi, filmBlock, filmActual,
                                                 mergeResult->frameCount, mergedW, mergedH) +
                            buildSharpnessSection(baseFrameMode, job->pressWindowBase ? job->pressWindowScores : sharpnessScores, job->referenceIndex,
                                                  static_cast<std::uint32_t>(job->frames.size()),
                                                  tuning.mergeAlgorithm == kMergeAlgorithmRexture, job->pressWindowBase);
                        // mergeResult is engaged here (a run failure jumps to the
                        // outer catch); guard anyway so a future early-exit path
                        // can never emit an all-zero multiframe block.
                        mergedJpeg.output.hasMultiframeTimings = mergeResult.has_value();
                        mergedJpeg.output.multiframeTimingsBlock = formatMultiframeTimings(mfStages, baseFrameMode);
                        mergedJpeg.output.multiframeTotalMs = mfStages.multiframeTotalMs();
                        mergedJpeg.output.mfBaseReadMs = baseReadMs;
                        mergedJpeg.output.mfProjectMs = projectMs;
                        mergedJpeg.output.mfRgbPrepMs = rgbPrepMs;
                        mergedJpeg.output.mfDirectRgb = nativeRgb;
                        mergedJpeg.output.acceptedAt = work->acceptedAt;
                    }
                    JpegCaptureWriter jpegWriter;
                    auto jpegContext = std::move(mergedJpeg);
                    jpegContext.output.appliedLensShadingCorrection = jpegContext.develop.lensShadingCorrectionEnabled;
                    jpegContext.output.appliedFccSteps = jpegContext.develop.fccSteps;
                    const bool mfUltraHdr = jpegContext.output.ultraHdr.enabled && rendered.gainmapPixelData() &&
                                            rendered.gainmapPixelBytes() > 0;
                    bool mfWriterAccepted = false;
                    if (mfUltraHdr) {
                        jpegContext.output.fittedGainMap = renderedDone->fittedGainMap;
                        mfWriterAccepted = jpegWriter.startUltraHdr(
                            requestId, rendered.pixelData(), rendered.pixelBytes(), renderedDone->width,
                            renderedDone->height, rendered.gainmapPixelData(), rendered.gainmapPixelBytes(),
                            rendered.gainmapWidth(), rendered.gainmapHeight(), std::move(jpegContext.output));
                    } else {
                        if (jpegContext.output.ultraHdr.enabled)
                            LOGI("ULTRAHDR_MAP_MISSING requestId=%llu fallback=legacy_jpeg",
                                 static_cast<unsigned long long>(requestId));
                        mfWriterAccepted =
                            jpegWriter.start(requestId, rendered.pixelData(), rendered.pixelBytes(),
                                             renderedDone->width, renderedDone->height, std::move(jpegContext.output));
                    }
                    if (!mfWriterAccepted) {
                        throw std::runtime_error("merged_jpeg_writer_start_rejected");
                    }
                    std::optional<JpegWriteCompletion> jpegDone;
                    while (!jpegDone) {
                        jpegDone = jpegWriter.pollCompletion();
                        if (!jpegDone) {
                            std::this_thread::sleep_for(std::chrono::milliseconds(5));
                        }
                    }
                    publishJpeg(*jpegDone);
                    jpegPublished = true;
                    rendered.releasePixels();
                }
            } catch (const std::exception& e) {
                mergedJpeg.output.outputFd.reset();
                // Release mapped pixels so a worker exception cannot poison
                // the persistent engine: start() rejects while mapped_ is set.
                rendered.releasePixels();
                failJpeg(std::string("merged_jpeg_failed: ") + e.what());
                jpegPublished = true;
            }
        }
        dumpRzsl();
    } catch (const std::exception& e) {
        mergedDng.outputFd.reset();
        if (!mergedPublished) {
            failDng(mergedDisplayName, std::string("merge_failed: ") + e.what());
            mergedPublished = true;
        }
        mergedJpeg.output.outputFd.reset();
        if (!jpegPublished) {
            failJpeg(std::string("merge_failed: ") + e.what());
            jpegPublished = true;
        }
        rawrcam::diagnostics::RuntimeTraceRecorder::instance().record(
            rawrcam::diagnostics::RuntimeTraceStage::MultiframeFail, 0, 0, -1, 0, 0, 1u, 0);
        LOGE("MULTIFRAME_GPU_FAIL %s", e.what());
    }
    dumpRzsl();

    auto awaitDng = [&](DngCaptureWriter& writer, bool started, bool& published) {
        if (!started || published) return;
        std::optional<DngWriteCompletion> done;
        while (!done) {
            done = writer.pollCompletion();
            if (!done) {
                std::this_thread::sleep_for(std::chrono::milliseconds(5));
            }
        }
        publishDng(*done);
        published = true;
    };
    // The strip JPEG develops while the merged DNG writes (the writer keeps its own reference to the frame).
    if (stripJpegFrame) {
        mergedFrame.reset();
        stitched.reset();
        runStripJpeg();
    }
    gpuWorkDone();  // no JPEG, or it failed: the DNGs are only written from here
    if (startBaseDng) std::exchange(startBaseDng, {})();  // the merge failed before it: the base frame still goes out
    awaitDng(baseWriter, baseStarted, basePublished);
    awaitDng(mergedWriter, mergedStarted, mergedPublished);
    if (!basePublished) failDng(baseDisplayName, "base_dng_not_started");
    if (!mergedPublished) {
        mergedDng.outputFd.reset();
        failDng(mergedDisplayName, "merged_dng_not_started");
    }
    if (!jpegPublished && jpegRequested) {
        mergedJpeg.output.outputFd.reset();
        failJpeg("merged_jpeg_not_started");
    }
    if (!stripJpegPublished) {
        mergedJpeg.output.outputFd.reset();
        failJpeg("strip_jpeg_not_started");
    }
    if (job->pins) job->pins->close();
    job->snapshot.reset();
}

}  // namespace rawrcam::capture::multiframe
