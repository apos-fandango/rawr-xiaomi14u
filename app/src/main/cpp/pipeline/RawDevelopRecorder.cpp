#include "pipeline/RawDevelopRecorder.h"
#include "geometry/HorizonLock.h"
#include "develop/render/DynamicRangeStage.h"

#include <vulkan/vulkan.h>

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstring>
#include <utility>

#include "color/ColorMath.h"
#include "color/ColorCalibration.h"
#include "color/FilmExposure.h"
#include "diagnostics/probes/PipelineDiagnostics.h"
#include "diagnostics/probes/RawIntegrityProbe.h"
#include "diagnostics/probes/RawIntegrityProbePolicy.h"
#include "geometry/OrientationTransform.h"
#include "monitoring/ImageScopesProcessor.h"
#include "monitoring/MonitoringOverlayProcessor.h"
#include "pipeline/RawCpuUploadPool.h"
#include "presentation/SwapchainRenderer.h"
#include "raw_preview/RawPreview.hpp"
#include "tonemap/TonemapEngine.h"
#include "video_pipeline/VideoCrop.h"
#include "vulkan/RawAhbImporter.h"
#include "vulkan/Synchronization.h"

namespace rawrcam::pipeline {

namespace {

VkImageMemoryBarrier generalImageBarrier(VkImage image, VkAccessFlags srcAccess, VkAccessFlags dstAccess) {
    VkImageMemoryBarrier barrier{};
    barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barrier.srcAccessMask = srcAccess;
    barrier.dstAccessMask = dstAccess;
    barrier.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    barrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barrier.image = image;
    barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    return barrier;
}

// Linear-filter blit between GENERAL-layout images, fenced from the compute
// work around it: both images are shader-readable when it returns.
void recordScaledBlit(VkCommandBuffer command, VkImage src, uint32_t srcWidth, uint32_t srcHeight,
                      VkAccessFlags srcAccess, VkImage dst, uint32_t dstWidth, uint32_t dstHeight,
                      VkAccessFlags dstAccess) {
    const VkImageMemoryBarrier before[2] = {generalImageBarrier(src, srcAccess, VK_ACCESS_TRANSFER_READ_BIT),
                                            generalImageBarrier(dst, dstAccess, VK_ACCESS_TRANSFER_WRITE_BIT)};
    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr,
                         0, nullptr, 2, before);
    VkImageBlit blit{};
    blit.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.srcOffsets[1] = {static_cast<int32_t>(srcWidth), static_cast<int32_t>(srcHeight), 1};
    blit.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.dstOffsets[1] = {static_cast<int32_t>(dstWidth), static_cast<int32_t>(dstHeight), 1};
    vkCmdBlitImage(command, src, VK_IMAGE_LAYOUT_GENERAL, dst, VK_IMAGE_LAYOUT_GENERAL, 1, &blit, VK_FILTER_LINEAR);
    const VkImageMemoryBarrier after[2] = {
        generalImageBarrier(dst, VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT),
        generalImageBarrier(src, VK_ACCESS_TRANSFER_READ_BIT, VK_ACCESS_SHADER_READ_BIT)};
    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0, nullptr,
                         0, nullptr, 2, after);
}

}  // namespace

RawDevelopRecorder::RawDevelopRecorder(raw_preview::RawPreview& rawPreview, tonemap::TonemapEngine& tonemap,
                                       std::function<std::shared_ptr<spektrafilm_native::SpektraFilm>()> acquireFilm,
                                       rawrcam::diagnostics::PipelineDiagnostics& diagnostics,
                                       rawrcam::diagnostics::RawIntegrityProbe& integrityProbe,
                                       rawrcam::monitoring::MonitoringOverlayProcessor& monitoringOverlay,
                                       rawrcam::monitoring::ImageScopesProcessor& imageScopes,
                                       rawrcam::presentation::SwapchainRenderer& presentation,
                                       rawrcam::diagnostics::GpuTimingTracker& performance, Audit audit,
                                       rawr::local_tone::ExposureFusionProcessor* localTone,
                                       rawrcam::develop::rendered::DynamicRangeStage* dynamicRange,
                                       std::function<std::optional<tonemap_integration::LookDynamicRange>()> lookDynamicRange,
                                       std::function<void(const color::DcpProfilePtr&)> onDcpProfile)
    : rawPreview_(rawPreview),
      tonemap_(tonemap),
      acquireFilm_(std::move(acquireFilm)),
      diagnostics_(diagnostics),
      integrityProbe_(integrityProbe),
      monitor_(monitoringOverlay, imageScopes, presentation, performance),
      performance_(performance),
      audit_(std::move(audit)),
      localTone_(localTone),
      dynamicRange_(dynamicRange),
      lookDynamicRange_(std::move(lookDynamicRange)),
      onDcpProfile_(std::move(onDcpProfile)) {}

RawDevelopRecordResult RawDevelopRecorder::record(const RawDevelopRecordInput& in, uint32_t auditSubmitCount) const {
    auto& slot = in.slot;
    const MonitorFrame monitorFrame{slot.command,
                                    in.slotIndex,
                                    in.swapImageIndex,
                                    in.previewWidth,
                                    in.previewHeight,
                                    slot.linear.image,
                                    slot.tonemapped.image,
                                    slot.linear.view,
                                    slot.tonemapped.view,
                                    in.diagnosticMode,
                                    in.sensorOrientationDegrees,
                                    in.displayRotationDegrees,
                                    in.scopeDeviceRotationDegrees,
                                    in.renderedExposureFeedbackEnabled,
                                    in.tonemapParams.shadowLiftEV,
                                    in.tonemapParams.blackPointEV};

    const bool rawStorageViz = in.diagnosticMode == 7u;
    const bool rawSampledViz = in.diagnosticMode == 8u;
    const bool zeroCopySweep = in.diagnosticMode >= 11u && in.diagnosticMode <= 15u;
    const bool separateTransferReference = zeroCopySweep && in.raw.referenceTransferAvailable;
    // Mode 16 runs the production bridge path plus a byte-addressed
    // buffer-view parity probe of the same camera AHB (no sampler involved).
    const bool bufferImportParity = in.diagnosticMode == 16u;
    // The multiframe ring consumes the owned bridge copy, so the bridge must
    // be filled even when experimentalZeroCopy would otherwise skip the
    // transfer path entirely. Preview keeps reading the import buffer
    // (useBufferDirect) while the bridge feeds the ring.
    // X14U (Dec 23): with pushToRing the ring copies straight from the camera buffer below and nothing reads a bridge.
    const bool ringDirect = in.diagnosticMode == 0u && in.multiframeEnabled && in.experimentalZeroCopy &&
                            static_cast<bool>(in.pushToRing);
    const bool multiframeBridgeFill =
        in.diagnosticMode == 0u && in.multiframeEnabled && in.experimentalZeroCopy && !ringDirect;
    const bool rawTransferCopy = (in.diagnosticMode == 0u && !in.experimentalZeroCopy) || in.diagnosticMode == 9u ||
                                 zeroCopySweep || bufferImportParity || multiframeBridgeFill;
    const VkPipelineStageFlags rawReadStage =
        (separateTransferReference
             ? VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
             : (rawTransferCopy ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT)) |
        (ringDirect ? VK_PIPELINE_STAGE_TRANSFER_BIT : 0u);
    const VkAccessFlags rawReadAccess =
        (separateTransferReference ? VK_ACCESS_SHADER_READ_BIT
                                   : (rawTransferCopy ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_SHADER_READ_BIT)) |
        (ringDirect ? VK_ACCESS_TRANSFER_READ_BIT : 0u);

    acquireRawInputImage(slot.command, in.raw, in.queueFamily, rawReadStage, rawReadAccess);
    if (separateTransferReference) {
        rawrcam::vulkan::acquireForeignImage(slot.command, in.raw.referenceTransferImage, in.queueFamily,
                                             VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
    }
    if (zeroCopySweep && in.raw.linearCandidateAvailable) {
        rawrcam::vulkan::acquireForeignImage(slot.command, in.raw.linearImage, in.queueFamily,
                                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }
    if (in.diagnosticMode == 15u && in.raw.externalFormatCandidateAvailable) {
        rawrcam::vulkan::acquireForeignImage(slot.command, in.raw.externalFormatImage, in.queueFamily,
                                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }
    if (in.diagnosticMode == 15u && in.raw.drmCandidateAvailable) {
        rawrcam::vulkan::acquireForeignImage(slot.command, in.raw.drmImage, in.queueFamily,
                                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }
    const bool repeatProbe = (auditSubmitCount < 6u) && in.diagnosticMode == 0u;
    performance_.beginFrame(slot.command, in.slotIndex, repeatProbe);

    if (rawStorageViz || rawSampledViz) {
        performance_.markRawInputReady(slot.command, in.slotIndex);
        performance_.markVideoProcessBegin(slot.command, in.slotIndex, false);
        performance_.markVideoProcessDone(slot.command, in.slotIndex);
        diagnostics_.recordRawVisualization(slot.command, in.slotIndex, in.raw.view, rawSampledViz, in.black, in.white);
        performance_.markRawDone(slot.command, in.slotIndex);
        performance_.markTonemapInputReady(slot.command, in.slotIndex);
        performance_.markTonemapDone(slot.command, in.slotIndex);
        performance_.markTonemapRepeatInputReady(slot.command, in.slotIndex);
        performance_.markTonemapRepeatDone(slot.command, in.slotIndex);
        releaseRawInputImage(slot.command, in.raw, in.queueFamily, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             VK_ACCESS_SHADER_READ_BIT);
        auto diagnosticMonitor = monitorFrame;
        diagnosticMonitor.overlayPresentationEnabled = false;
        monitor_.present(diagnosticMonitor);
        performance_.markScopesDone(slot.command, in.slotIndex);
        performance_.markOverlayDone(slot.command, in.slotIndex);
        performance_.markPresentationDone(slot.command, in.slotIndex);
        performance_.markFrameDone(slot.command, in.slotIndex);
        return {rawReadStage};
    }

    VkImageView rawPreviewInputView = in.raw.view;
    const VkImage transferOracleImage = separateTransferReference ? in.raw.referenceTransferImage : in.raw.image;
    // Buffer-direct ingress: demosaic reads the imported AHB words
    // (exact on every stride); the bridge copy is then redundant. Active in
    // production and in the mode-16 parity harness whenever the buffer import
    // succeeded; otherwise the legacy bridge path runs unchanged.
    const bool useBufferDirect = (in.diagnosticMode == 0u || in.diagnosticMode == 16u) && in.raw.importBufferAvailable;
    // The multiframe ring consumes the owned copy, so the bridge must run
    // whenever multiframe is enabled even though compute reads the buffer.
    const bool skipBridgeCopy = in.diagnosticMode == 0u && in.raw.importBufferAvailable && !in.multiframeEnabled;
    // Bridge was released at configure time (e.g. multiframe enabled
    // mid-session without reconfigure) but preview can still use the import
    // buffer: keep preview alive and let the ring starve into a single-frame
    // fallback (coordinator logs MULTIFRAME_RING_STARVED) instead of dropping
    // every frame until the next reconfigure.
    const bool bridgeMissingPreviewOnly =
        in.diagnosticMode == 0u && useBufferDirect && !skipBridgeCopy && slot.rawCopy.image == VK_NULL_HANDLE;
    // In production the bridge copies from the import buffer, addressed by the
    // AHB row stride: the R16 image import can bind yet sample with the
    // driver's own pitch (e.g. 4096 for 4080-px rows), striping the ring.
    const bool bridgeFromBuffer = in.diagnosticMode == 0u && useBufferDirect;
    if (useBufferDirect) {
        // Imported camera memory was written externally; make it visible to
        // the bridge copy and the compute stages that read it below. Covers
        // demosaic and (in mode 16) the parity probe's own dispatch as well.
        VkBufferMemoryBarrier importBarrier{};
        importBarrier.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
        importBarrier.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
        importBarrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT;
        importBarrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        importBarrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        importBarrier.buffer = in.raw.importBuffer;
        importBarrier.offset = 0;
        importBarrier.size = VK_WHOLE_SIZE;
        vkCmdPipelineBarrier(slot.command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 1,
                             &importBarrier, 0, nullptr);
    }
    if (ringDirect) {
        // The ring's copy of this frame, straight from the camera buffer (by its row stride when imported as a
        // buffer, as the bridge did). Read-after-read with the stages below; the ring orders its own image.
        const bool fromBuffer = useBufferDirect;
        in.pushToRing(slot.command, [&in, fromBuffer](VkCommandBuffer cmd, VkImage dst) {
            if (fromBuffer) {
                VkBufferImageCopy region{};
                region.bufferRowLength = in.raw.importBufferStridePixels;
                region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
                region.imageExtent = {in.rawWidth, in.rawHeight, 1};
                vkCmdCopyBufferToImage(cmd, in.raw.importBuffer, dst, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1,
                                       &region);
            } else {
                VkImageCopy cp{};
                cp.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
                cp.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
                cp.extent = {in.rawWidth, in.rawHeight, 1};
                vkCmdCopyImage(cmd, in.raw.image, VK_IMAGE_LAYOUT_GENERAL, dst, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                               1, &cp);
            }
        });
        if (auditSubmitCount < 3u && audit_)
            audit_("MULTIFRAME_RING_DIRECT generation=" + std::to_string(in.generation) +
                   " source=" + (fromBuffer ? "import_buffer" : "import_image"));
    }
    if (in.diagnosticMode == 6u) {
        if (slot.rawCopy.image == VK_NULL_HANDLE)
            throw std::runtime_error(
                "raw_copy visualization requested without owned image (relaunch in this diagnostic mode)");
        diagnostics_.recordRawCopy(slot.command, in.slotIndex, in.raw.view);
        rawrcam::vulkan::computeWriteToComputeRead(slot.command, slot.rawCopy.image);
        releaseRawInputImage(slot.command, in.raw, in.queueFamily, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             VK_ACCESS_SHADER_READ_BIT);
        rawPreviewInputView = slot.rawCopy.view;
    } else if (rawTransferCopy) {
        if (auditSubmitCount < kPipelineAuditFrames && audit_) {
            audit_("PIPELINE_RAW_TRANSFER_RECORDED generation=" + std::to_string(in.generation) +
                   " timestampNs=" + std::to_string(in.timestampNs) + " raw=" + std::to_string(in.rawWidth) + "x" +
                   std::to_string(in.rawHeight));
        }
        if (in.diagnosticMode == 15u && in.raw.copyBufferAvailable)
            integrityProbe_.beginProductionRawBenchmark(slot.command, in.slotIndex);
        if (skipBridgeCopy || bridgeMissingPreviewOnly) {
            if (auditSubmitCount < 3u && audit_) {
                if (bridgeMissingPreviewOnly) {
                    audit_("MULTIFRAME_BRIDGE_MISSING generation=" + std::to_string(in.generation) +
                           " timestampNs=" + std::to_string(in.timestampNs) + " fallback=preview_only_single_frame");
                } else {
                    audit_("RAW_INGRESS_BUFFER_DIRECT generation=" + std::to_string(in.generation) +
                           " stridePixels=" + std::to_string(in.raw.importBufferStridePixels) + " bridgeSkipped=true");
                }
            }
        } else {
            if (slot.rawCopy.image == VK_NULL_HANDLE)
                throw std::runtime_error(
                    "bridge copy requested without owned image (bridge image "
                    "released; relaunch/reconfigure the session with multiframe enabled "
                    "so FRAME_SLOTS_BRIDGE_COPY is retained)");
            if (multiframeBridgeFill && auditSubmitCount < 3u && audit_) {
                audit_("MULTIFRAME_BRIDGE_FILL generation=" + std::to_string(in.generation) +
                       " timestampNs=" + std::to_string(in.timestampNs) + " zeroCopyBackground=true" +
                       " source=" + (bridgeFromBuffer ? "import_buffer" : "import_image"));
            }
            if (bridgeFromBuffer) {
                VkBufferImageCopy region{};
                region.bufferRowLength = in.raw.importBufferStridePixels;
                region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
                region.imageExtent = {in.rawWidth, in.rawHeight, 1};
                vkCmdCopyBufferToImage(slot.command, in.raw.importBuffer, slot.rawCopy.image, VK_IMAGE_LAYOUT_GENERAL,
                                       1, &region);
            } else {
                rawrcam::vulkan::recordImageCopy(slot.command, transferOracleImage, slot.rawCopy.image, in.rawWidth,
                                                 in.rawHeight);
            }
            rawrcam::vulkan::transferWriteToComputeRead(slot.command, slot.rawCopy.image);
        }
        if (zeroCopySweep) {
            if (!separateTransferReference) {
                VkImageMemoryBarrier directRead{};
                directRead.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                directRead.srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
                directRead.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
                directRead.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
                directRead.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                directRead.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                directRead.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                directRead.image = in.raw.image;
                directRead.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                vkCmdPipelineBarrier(slot.command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                     0, 0, nullptr, 0, nullptr, 1, &directRead);
            }
        } else {
            releaseRawInputImage(slot.command, in.raw, in.queueFamily, VK_PIPELINE_STAGE_TRANSFER_BIT,
                                 VK_ACCESS_TRANSFER_READ_BIT);
        }
        // Without the bridge the owned copy is stale; point image consumers
        // at the fresh import (compute stages read the buffer instead).
        rawPreviewInputView = (skipBridgeCopy || bridgeMissingPreviewOnly) ? in.raw.view : slot.rawCopy.view;
    }
    if (bufferImportParity && in.raw.importBufferAvailable) {
        integrityProbe_.recordBufferImportParity(slot.command, slot.rawCopy.view, in.raw.importBuffer,
                                                 in.raw.importBufferStridePixels, in.slotIndex, in.timestampNs);
    }

    performance_.markRawInputReady(slot.command, in.slotIndex);

    performance_.markVideoProcessBegin(slot.command, in.slotIndex, static_cast<bool>(in.recordPrimaryVideo));
    if (in.recordPrimaryVideo) in.recordPrimaryVideo();
    performance_.markVideoProcessDone(slot.command, in.slotIndex);

    if (!in.presentationEnabled && in.diagnosticMode == 0u) {
        // A temporarily unavailable viewfinder must not consume the rest of
        // this frame's GPU budget. The encoder work above is already recorded.
        if (!rawTransferCopy) {
            releaseRawInputImage(slot.command, in.raw, in.queueFamily, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                 VK_ACCESS_SHADER_READ_BIT);
        }
        performance_.markRawDone(slot.command, in.slotIndex);
        performance_.markTonemapInputReady(slot.command, in.slotIndex);
        performance_.markTonemapDone(slot.command, in.slotIndex);
        performance_.markTonemapRepeatInputReady(slot.command, in.slotIndex);
        performance_.markTonemapRepeatDone(slot.command, in.slotIndex);
        performance_.markScopesDone(slot.command, in.slotIndex);
        performance_.markOverlayDone(slot.command, in.slotIndex);
        performance_.markPresentationDone(slot.command, in.slotIndex);
        performance_.markFrameDone(slot.command, in.slotIndex);
        return {rawReadStage};
    }

    raw_preview::RawFrameParameters params{};
    for (size_t i = 0; i < 4; ++i) {
        params.blackLevel[i] = in.black[i];
        params.whiteBalance[i] = in.whiteBalance[i];
    }
    params.whiteLevel = in.white;
    params.pattern = static_cast<raw_preview::BayerPattern>(in.cfa);
    params.highlightReconstructionEnabled = in.highlightReconstructionEnabled;
    params.highlightMethod = in.highlightMethod;
    params.highlightThreshold = in.highlightThreshold;
    params.highlightCompression = in.highlightCompression;
    params.bypassHighlightTone = in.tonemapParams.renderTransform != tonemap::RenderTransform::Existing;
    // The tone tap must see the exposure of the render that follows it: film
    // folds render exposure into its own exposure EV.
    const std::shared_ptr<spektrafilm_native::SpektraFilm> film = acquireFilm_();
    const bool useFilm = in.diagnosticMode == 0u && in.filmEnabled && film != nullptr;
    params.highlightExposureGain =
        useFilm ? std::exp2(rawrcam::color::filmExposureEv(in.filmLook, in.tonemapParams.aePostGain, in.tonemapParams.exposureEV))
                : std::max(in.tonemapParams.aePostGain * std::exp2(in.tonemapParams.exposureEV), 1.0e-6f);
    raw_preview::RawPreviewRecordInfo rawRecord{};
    rawRecord.commandBuffer = slot.command;
    if (const auto pool = performance_.rawCfaQueryPool(); pool != VK_NULL_HANDLE) {
        rawRecord.cfaTimingPool = pool;
        rawRecord.cfaTimingQuery = performance_.rawCfaQueryIndex(in.slotIndex);
        rawRecord.highlightPrepareTimingQuery = performance_.rawHighlightPrepareQueryIndex(in.slotIndex);
        rawRecord.guideSeedTimingQuery = performance_.rawGuideSeedQueryIndex(in.slotIndex);
        rawRecord.guidePropagationTimingQuery = performance_.rawGuidePropagationQueryIndex(in.slotIndex);
    }
    rawRecord.inputRawR16UintView = rawPreviewInputView;
    rawRecord.inputRawImportBuffer = useBufferDirect ? in.raw.importBuffer : VK_NULL_HANDLE;
    rawRecord.inputRawStridePixels = useBufferDirect ? in.raw.importBufferStridePixels : 0u;
    rawRecord.outputLinearRgba16fView = slot.linear.view;
    // Always retain sensor-domain clipping provenance. RAW overlays and the
    // post-RGB recovery share this classification; the reconstruction toggle
    // does not alter what the sensor reported as clipped.
    rawRecord.outputCfaStateR16UintView = monitor_.rawStateView(in.slotIndex);
    rawRecord.width = in.rawWidth;
    rawRecord.height = in.rawHeight;
    // The preview is the RAW binned by 2 * cellScale (RealtimePipeline picks it).
    rawRecord.cellScale = std::max(1u, in.rawWidth / std::max(1u, 2u * in.previewWidth));
    rawRecord.parameters = params;
    if (in.lensShadingCorrectionEnabled && !in.metadata.lensShadingMap.empty()) {
        if (auditSubmitCount < 3u && audit_) {
            const auto mm = std::minmax_element(in.metadata.lensShadingMap.begin(), in.metadata.lensShadingMap.end());
            audit_("LENS_SHADING_GPU_ACTIVE map=" + std::to_string(in.metadata.lensShadingMapWidth) + "x" +
                   std::to_string(in.metadata.lensShadingMapHeight) + " gainMin=" + std::to_string(*mm.first) +
                   " gainMax=" + std::to_string(*mm.second) + " domain=post_black_pre_wb fused=true");
        }
        rawRecord.lensShadingMapWidth = in.metadata.lensShadingMapWidth;
        rawRecord.lensShadingMapHeight = in.metadata.lensShadingMapHeight;
        rawRecord.lensShadingMap = in.metadata.lensShadingMap.data();
        rawRecord.lensShadingMapFloatCount = in.metadata.lensShadingMap.size();
    }
    const raw_preview::RawPreviewRecordResult previewResult = rawPreview_.record(rawRecord);
    // Display input: the linear image, or its SDR highlight-compressed copy
    // under Inpaint Opposed. RAW-domain consumers keep reading slot.linear.
    // The linear test pattern (diagnostic mode 3) replaces the preview content.
    const bool displaySdr = previewResult.sdrImage != VK_NULL_HANDLE && in.diagnosticMode != 3u;
    const VkImage displayImage = displaySdr ? previewResult.sdrImage : slot.linear.image;
    const VkImageView displayView = displaySdr ? previewResult.sdrView : slot.linear.view;
    if (in.diagnosticMode == 15u && in.raw.copyBufferAvailable) {
        integrityProbe_.endProductionRawBenchmark(slot.command, in.slotIndex);
        rawrcam::diagnostics::RawIntegrityProbe::BufferPreviewParams bufferParams{};
        for (size_t i = 0; i < 4; ++i) {
            bufferParams.black[i] = params.blackLevel[i];
            bufferParams.whiteBalance[i] = params.whiteBalance[i];
        }
        bufferParams.whiteLevel = params.whiteLevel;
        bufferParams.clipThreshold = params.clipThreshold;
        bufferParams.edgeStrength = params.edgeStrength;
        bufferParams.chromaBlend = params.chromaBlend;
        bufferParams.highlightWarningThreshold = params.highlightWarningThreshold;
        bufferParams.shadowWarningThreshold = params.shadowWarningThreshold;
        bufferParams.pattern = static_cast<uint32_t>(params.pattern);
        integrityProbe_.recordBufferPreviewBenchmark(slot.command, in.slotIndex, transferOracleImage, in.raw.copyBuffer,
                                                     bufferParams);
    }
    if (auditSubmitCount < kPipelineAuditFrames && audit_) {
        audit_("PIPELINE_RAW_PREVIEW_RECORDED generation=" + std::to_string(in.generation) +
               " timestampNs=" + std::to_string(in.timestampNs) + " input=" + std::to_string(rawRecord.width) + "x" +
               std::to_string(rawRecord.height) + " whiteLevel=" + std::to_string(params.whiteLevel));
    }
    performance_.markRawDone(slot.command, in.slotIndex);

    if (in.diagnosticMode == 3u) {
        rawrcam::vulkan::computeWriteToComputeWrite(slot.command, slot.linear.image);
        diagnostics_.recordLinearPattern(slot.command, in.slotIndex);
    }

    VkImageMemoryBarrier linearBarrier{};
    linearBarrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    linearBarrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    linearBarrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    linearBarrier.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    linearBarrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    linearBarrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    linearBarrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    linearBarrier.image = slot.linear.image;
    linearBarrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    VkImageMemoryBarrier displayBarrier = linearBarrier;
    displayBarrier.image = displayImage;
    const VkImageMemoryBarrier linearBarriers[2] = {linearBarrier, displayBarrier};
    vkCmdPipelineBarrier(slot.command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0,
                         nullptr, 0, nullptr, displayImage == slot.linear.image ? 1u : 2u, linearBarriers);

    if (in.sceneExposureEnabled && in.diagnosticMode == 0u) {
        recordSceneExposure(slot.command, in.slotIndex, slot.linear.view, in.previewWidth, in.previewHeight,
                            in.sensorToLinearSrgb, in.whiteBalance, in.sceneSpot, in.sceneWeighting, in.sceneFocus);
    }

    if (onDcpProfile_) onDcpProfile_(in.metadata.cameraContext ? in.metadata.cameraContext->dcpProfile : nullptr);
    if (in.diagnosticMode == 0u && in.metadata.cameraContext && in.metadata.cameraContext->dcpProfile) {
        if (!slot.dcpStage) slot.dcpStage = std::make_unique<develop::rendered::DcpRenderStage>(slot.physicalDevice, slot.device, true);
        const auto color = color::deriveFrameColorTransform(in.metadata, color::PreviewColorMode::Auto);
        slot.dcpStage->record(slot.command, in.metadata.cameraContext->dcpProfile, in.sensorToLinearSrgb,
                              color.calibrationWeight1, in.previewWidth, in.previewHeight, slot.linear.view, displayView,
                              !tonemap_.lookEngine());
    }

    // Look engine: the look's Dynamic Range stage (dehaze + local Laplacian) in fusion's place, on the same two
    // images, applied with the slot's previous frame's plan (stills plan from the image itself).
    if (tonemap_.lookEngine()) {
        const auto look = lookDynamicRange_ ? lookDynamicRange_() : std::nullopt;
        if (dynamicRange_ && in.diagnosticMode == 0u && look && look->active()) {
            develop::rendered::DynamicRangeTargets targets{};
            targets.width = in.previewWidth;
            targets.height = in.previewHeight;
            targets.first = {slot.linear.image, slot.linear.view};
            if (displayImage != slot.linear.image) targets.second = {displayImage, displayView};
            const auto luma = develop::rendered::dynamicRangeLuma(
                composeCameraToAp1(in.sensorToLinearSrgb),
                in.tonemapParams.aePostGain * std::exp2(in.tonemapParams.exposureEV));
            const auto dr = dynamicRange_->recordRealtime(slot.command, in.slotIndex, targets, luma, *look);
            if (auditSubmitCount < kPipelineAuditFrames && audit_) {
                audit_("PIPELINE_DYNAMIC_RANGE slot=" + std::to_string(in.slotIndex) +
                       " target=" + std::to_string(look->target) + " shadows=" + std::to_string(look->shadows) +
                       " highlights=" + std::to_string(look->highlights) + " detail=" + std::to_string(look->detail) +
                       " dehaze=" + std::to_string(look->dehazeStrength) + " recorded=" + (dr.dehaze ? "dehaze," : "") +
                       (dr.analysed ? "analyse," : "") + (dr.applied ? "apply" : "") + (dr.identity ? "identity" : "") +
                       " baseRange=" + std::to_string(dr.stats.baseRange) + " beta=" + std::to_string(dr.plan.beta) +
                       " anchors=" + std::to_string(dr.plan.anchors) +
                       " targets=" + (targets.second.view ? "2" : "1"));
            }
        } else if (dynamicRange_) {
            dynamicRange_->skip(in.slotIndex);
        }
    }

    // Local tone mapping (exposure fusion): after the scene meter read the
    // unlifted linear image, before film/tonemap; in place on the display
    // input and the linear image (stills apply it to both copies too).
    const auto& localTone = in.tonemapParams.localTone;
    if (localTone_ && in.diagnosticMode == 0u && !tonemap_.lookEngine() &&
        rawr::local_tone::fusionActive(localTone.shadowsEv)) {
        VkMemoryBarrier readDone{};
        readDone.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
        readDone.srcAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        readDone.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        vkCmdPipelineBarrier(slot.command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                             1, &readDone, 0, nullptr, 0, nullptr);
        rawr::local_tone::FusionRecordInfo lt{};
        lt.commandBuffer = slot.command;
        lt.width = in.previewWidth;
        lt.height = in.previewHeight;
        lt.measure = {slot.linear.image, slot.linear.view};
        lt.targets[0] = lt.measure;
        lt.targetCount = 1;
        if (displayImage != slot.linear.image) {
            lt.targets[1] = {displayImage, displayView};
            lt.targetCount = 2;
        }
        lt.cameraToWorking = composeCameraToAp1(in.sensorToLinearSrgb);
        lt.renderGain = in.tonemapParams.aePostGain * std::exp2(in.tonemapParams.exposureEV);
        lt.params = rawr::local_tone::fusionParams(localTone.shadowsEv, localTone.highlightsEv, localTone.sigma, localTone.coarsestMip, localTone.boostLocalContrast != 0,
                                                       localTone.shadowDetail);
        lt.slot = in.slotIndex;
        localTone_->record(lt);
    }

    performance_.markTonemapInputReady(slot.command, in.slotIndex);

    // The look stage (film or tonemap) runs at the preview size divided by
    // the viewfinder divisor, then upscales into slot.tonemapped so every
    // downstream consumer (scopes, overlay, probe, presentation) works
    // unchanged. slot.linear stays at preview size: peaking and RAW-domain
    // overlays keep full detail. Film never runs above half preview size
    // (2 = its quarter-res default; the scaled images are sized for that).
    // `film` (snapshotted above, before the RAW record) keeps the engine alive
    // for this frame even if it is retired on another thread mid-record.
    const uint32_t lookDivisor = std::clamp(in.viewfinderDivisor, useFilm ? 2u : 1u, 4u);
    const uint32_t lookWidth = std::max(1u, in.previewWidth / lookDivisor);
    const uint32_t lookHeight = std::max(1u, in.previewHeight / lookDivisor);
    if (useFilm) {
        // Linear -> film input (linear filter blit at the divisor scale).
        recordScaledBlit(slot.command, displayImage, in.previewWidth, in.previewHeight, VK_ACCESS_SHADER_WRITE_BIT,
                         slot.lookScaledLinear.image, lookWidth, lookHeight, 0);

        spektrafilm_native::SpektraFilmRecordInfo filmRecord{};
        filmRecord.commandBuffer = slot.command;
        filmRecord.input = {slot.lookScaledLinear.view, VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_GENERAL,
                            lookWidth, lookHeight};
        filmRecord.output = {slot.lookScaledOut.view, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_LAYOUT_GENERAL, lookWidth,
                             lookHeight};
        filmRecord.frameSlot = in.slotIndex;
        filmRecord.look = in.filmLook;
        filmRecord.timeSec = static_cast<double>(in.timestampNs) / 1e9;
        // Realtime only: diffusion components move to the reduced-resolution
        // blur 4x sooner (-27% frame time on the heavy look, <=2/255 change).
        // Stills keep the exact path (bias 1).
        filmRecord.diffusionDownsampleBias = 4.0f;
        filmRecord.look.filmExposureEv = rawrcam::color::filmExposureEv(in.filmLook, in.tonemapParams.aePostGain,
                                                                in.tonemapParams.exposureEV);
        filmRecord.adaptiveTone = {in.tonemapParams.adaptiveTone.liftEv, in.tonemapParams.adaptiveTone.keyEv,
                                   in.tonemapParams.adaptiveTone.highlightEv, in.tonemapParams.aePostGain};
        // The film input buffer holds sensor-native linear; the film model
        // declares LinearRec709 input, so convert on load (same matrix the
        // tonemap path uses in-shader).
        static_assert(sizeof(filmRecord.sensorToLinearSrgb) == sizeof(in.sensorToLinearSrgb),
                      "sensor matrix size mismatch");
        std::memcpy(filmRecord.sensorToLinearSrgb, in.sensorToLinearSrgb.data(), sizeof(filmRecord.sensorToLinearSrgb));
        // False only when the fallback below ran instead of the film chain.
        bool filmOk = true;
        try {
            film->record(filmRecord);
        } catch (const std::exception& e) {
            // Never let a bad look kill preview: fall back to tonemap for
            // this frame at full preview size, straight into slot.tonemapped.
            if (audit_) audit_(std::string("PIPELINE_FILM_SIM_FALLBACK error=") + e.what());
            const auto cameraToAp1 = composeCameraToAp1(in.sensorToLinearSrgb);
            tonemap::TonemapRecordInfo toneRecord{};
            toneRecord.commandBuffer = slot.command;
            toneRecord.input = {displayView, VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_GENERAL, in.previewWidth,
                                in.previewHeight};
            toneRecord.output = {slot.tonemapped.view, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_LAYOUT_GENERAL,
                                 in.previewWidth, in.previewHeight};
            toneRecord.frameSlot = in.slotIndex;
            toneRecord.cameraToWorkingColumnMajor3x3 = cameraToAp1.data();
            toneRecord.params = in.tonemapParams;
            tonemap_.record(toneRecord);
            performance_.markTonemapDone(slot.command, in.slotIndex);
            performance_.markTonemapRepeatInputReady(slot.command, in.slotIndex);
            performance_.markTonemapRepeatDone(slot.command, in.slotIndex);
            filmOk = false;
        }
        if (filmOk) {
            recordScaledBlit(slot.command, slot.lookScaledOut.image, lookWidth, lookHeight, VK_ACCESS_SHADER_WRITE_BIT,
                             slot.tonemapped.image, in.previewWidth, in.previewHeight,
                             VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT);
            performance_.markTonemapDone(slot.command, in.slotIndex);
            performance_.markTonemapRepeatInputReady(slot.command, in.slotIndex);
            performance_.markTonemapRepeatDone(slot.command, in.slotIndex);
            if (filmOk && auditSubmitCount < kPipelineAuditFrames && audit_) {
                audit_("PIPELINE_FILM_SIM_RECORDED generation=" + std::to_string(in.generation) +
                       " timestampNs=" + std::to_string(in.timestampNs) + " input=" + std::to_string(lookWidth) + "x" +
                       std::to_string(lookHeight));
            }
        }  // end if (filmOk): upscale film output, else fallback already ran
    } else {
        const bool scaled = lookDivisor > 1u;
        if (scaled) {
            recordScaledBlit(slot.command, displayImage, in.previewWidth, in.previewHeight, VK_ACCESS_SHADER_WRITE_BIT,
                             slot.lookScaledLinear.image, lookWidth, lookHeight, 0);
        }
        const VkImage toneTarget = scaled ? slot.lookScaledOut.image : slot.tonemapped.image;
        const auto cameraToAp1 = composeCameraToAp1(in.sensorToLinearSrgb);
        tonemap::TonemapRecordInfo toneRecord{};
        toneRecord.commandBuffer = slot.command;
        toneRecord.input = {scaled ? slot.lookScaledLinear.view : displayView, VK_FORMAT_R16G16B16A16_SFLOAT,
                            VK_IMAGE_LAYOUT_GENERAL, lookWidth, lookHeight};
        toneRecord.output = {scaled ? slot.lookScaledOut.view : slot.tonemapped.view, VK_FORMAT_R8G8B8A8_UNORM,
                             VK_IMAGE_LAYOUT_GENERAL, lookWidth, lookHeight};
        toneRecord.frameSlot = in.slotIndex;
        toneRecord.cameraToWorkingColumnMajor3x3 = cameraToAp1.data();
        toneRecord.params = in.tonemapParams;
        tonemap_.record(toneRecord);
        if (scaled) {
            recordScaledBlit(slot.command, slot.lookScaledOut.image, lookWidth, lookHeight, VK_ACCESS_SHADER_WRITE_BIT,
                             slot.tonemapped.image, in.previewWidth, in.previewHeight,
                             VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT);
        }
        performance_.markTonemapDone(slot.command, in.slotIndex);
        if (repeatProbe) {
            // Timing probe: repeats the tonemap dispatch only.
            rawrcam::vulkan::computeWriteToComputeWrite(slot.command, toneTarget);
            performance_.markTonemapRepeatInputReady(slot.command, in.slotIndex);
            tonemap_.record(toneRecord);
            performance_.markTonemapRepeatDone(slot.command, in.slotIndex);
        } else {
            performance_.markTonemapRepeatInputReady(slot.command, in.slotIndex);
            performance_.markTonemapRepeatDone(slot.command, in.slotIndex);
        }
    }  // else: tonemap path

    {
        // X14U (Dec 2): peaking reads the look image, which ran at 1/lookDivisor and was upscaled: tell it how much.
        auto overlayFrame = monitorFrame;
        overlayFrame.focusDetailScale = static_cast<float>(lookDivisor);
        monitor_.recordOverlays(overlayFrame);
    }

    if (in.diagnosticMode == 2u) {
        rawrcam::vulkan::computeWriteToComputeWrite(slot.command, slot.tonemapped.image);
        diagnostics_.recordTonePattern(slot.command, in.slotIndex);
    }

    if (integrityProbe_.readyForCapture() &&
        rawrcam::diagnostics::RawIntegrityProbePolicy::shouldCapture(in.diagnosticMode)) {
        rawrcam::diagnostics::RawIntegrityProbe::AdvancedCandidates advanced{};
        if (in.diagnosticMode == 15u) {
            advanced.drmImage = in.raw.drmImage;
            advanced.drmView = in.raw.drmView;
            advanced.drmUsage = in.raw.drmUsage;
            advanced.drmAvailable = in.raw.drmCandidateAvailable;
            advanced.copyBuffer = in.raw.copyBuffer;
            advanced.copyBufferAvailable = in.raw.copyBufferAvailable;
            advanced.externalFormatImage = in.raw.externalFormatImage;
            advanced.externalFormatAvailable = in.raw.externalFormatCandidateAvailable;
            advanced.externalFormat = in.raw.externalFormat;
            advanced.externalFormatFeatures = in.raw.externalFormatFeatures;
            advanced.externalComponents = in.raw.externalComponents;
            advanced.externalModel = in.raw.externalSuggestedModel;
            advanced.externalRange = in.raw.externalSuggestedRange;
            advanced.externalX = in.raw.externalSuggestedX;
            advanced.externalY = in.raw.externalSuggestedY;
        }
        integrityProbe_.record(slot.command, zeroCopySweep ? in.raw.view : rawPreviewInputView, rawPreviewInputView,
                               zeroCopySweep, in.raw.linearCandidateAvailable ? in.raw.linearView : rawPreviewInputView,
                               zeroCopySweep && in.raw.linearCandidateAvailable, advanced, slot.linear.view,
                               slot.tonemapped.view, slot.linear.image, slot.tonemapped.image, in.slotIndex,
                               in.timestampNs);
    }

    if (zeroCopySweep) {
        if (separateTransferReference) {
            rawrcam::vulkan::releaseForeignImage(slot.command, in.raw.referenceTransferImage, in.queueFamily,
                                                 VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
        }
        if (in.raw.linearCandidateAvailable) {
            rawrcam::vulkan::releaseForeignImage(slot.command, in.raw.linearImage, in.queueFamily,
                                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        }
        if (in.diagnosticMode == 15u && in.raw.externalFormatCandidateAvailable) {
            rawrcam::vulkan::releaseForeignImage(slot.command, in.raw.externalFormatImage, in.queueFamily,
                                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        }
        if (in.diagnosticMode == 15u && in.raw.drmCandidateAvailable) {
            rawrcam::vulkan::releaseForeignImage(slot.command, in.raw.drmImage, in.queueFamily,
                                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        }
        releaseRawInputImage(slot.command, in.raw, in.queueFamily, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             VK_ACCESS_SHADER_READ_BIT);
    } else if (in.diagnosticMode != 6u && !rawTransferCopy) {
        releaseRawInputImage(slot.command, in.raw, in.queueFamily, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             VK_ACCESS_SHADER_READ_BIT);
    }
    // Idle video-mode crop window in preview-source pixels. Shares the exact
    // record rect (VideoCrop.h), so the idle preview frames what the recorder
    // will write and focus/face mapping can track it. Diagnostic
    // visualizations always show the full frame.
    rawrcam::video::VideoSourceRect previewCrop{};
    if (in.diagnosticMode == 0u && in.videoCropOutWidth != 0 && in.videoCropOutHeight != 0) {
        const auto full =
            rawrcam::video::videoSourceRect(in.rawWidth, in.rawHeight, in.videoCropOutWidth, in.videoCropOutHeight);
        if (full.width != 0) {
            previewCrop = rawrcam::video::scaleVideoSourceRect(full, in.rawWidth, in.rawHeight, in.previewWidth,
                                                               in.previewHeight);
        }
    } else if (in.diagnosticMode == 0u && in.viewfinderZoom > 1.001f && in.previewWidth >= 4 && in.previewHeight >= 4) {
        // Digital zoom: the same centred window SessionEngine maps taps through.
        const auto w = static_cast<uint32_t>(in.previewWidth / in.viewfinderZoom) & ~1u;
        const auto h = static_cast<uint32_t>(in.previewHeight / in.viewfinderZoom) & ~1u;
        if (w >= 2 && h >= 2) {
            previewCrop.x = ((in.previewWidth - w) / 2u) & ~1u;
            previewCrop.y = ((in.previewHeight - h) / 2u) & ~1u;
            previewCrop.width = w;
            previewCrop.height = h;
        }
    }
    // Framing matches the undistorted photo or recording (Kotlin sends the
    // current mode's setting); diagnostics show the sensor image as is. The
    // idle video crop zooms like the recorder, which only demosaics the crop.
    auto presented = monitorFrame;
    // The mirror applies regardless of the distortion setting, like the recorder and stills.
    if (in.diagnosticMode == 0u && in.metadata.cameraContext)
        presented.lensMirror = in.metadata.cameraContext->profileMirror;
    std::optional<rawrcam::geometry::LensDistortionModel> cropWarp;
    if (in.distortionCorrectionEnabled && in.diagnosticMode == 0u && in.metadata.cameraContext &&
        in.metadata.cameraContext->profileDistortion) {
        const auto& lens = *in.metadata.cameraContext->profileDistortion;
        if (previewCrop.width == 0) {
            presented.lensWarp = &lens;
        } else if ((cropWarp = rawrcam::geometry::scaledTo(lens, in.previewWidth, in.previewHeight))) {
            cropWarp->outputScale = rawrcam::geometry::containedOutputScale(*cropWarp, previewCrop.x, previewCrop.y,
                                                                            previewCrop.width, previewCrop.height);
            presented.lensWarp = &*cropWarp;
        }
    }
    // X14U video horizon lock, zoomed by the recording's fixed crop: Lock keeps the viewfinder natural (unturned,
    // like a stock camera); Follow shows the recorded frame itself, turned like the recording.
    std::optional<rawrcam::geometry::LensDistortionModel> horizonWarp;
    if (in.diagnosticMode == 0u && in.previewWidth >= 2 && in.previewHeight >= 2) {
        const bool natural = rawrcam::geometry::horizonNaturalView().load(std::memory_order_relaxed);
        if (const auto lock = rawrcam::geometry::horizonSampling(); lock.active) {
            rawrcam::geometry::LensDistortionModel m;
            if (presented.lensWarp) {
                m = *presented.lensWarp;
            } else {
                m.width = in.previewWidth;
                m.height = in.previewHeight;
                m.fx = m.fy = double(in.previewWidth);
                m.cx = (double(in.previewWidth) - 1.0) * 0.5;
                m.cy = (double(in.previewHeight) - 1.0) * 0.5;
            }
            m.rollCos = natural ? 1.0 : lock.cosA;
            m.rollSin = natural ? 0.0 : lock.sinA;
            m.rollScale = lock.scale;
            horizonWarp = m;
            presented.lensWarp = &*horizonWarp;
        }
    }
    monitor_.present(presented, previewCrop.x, previewCrop.y, previewCrop.width, previewCrop.height);
    performance_.markPresentationDone(slot.command, in.slotIndex);
    performance_.markFrameDone(slot.command, in.slotIndex);
    return {rawReadStage};
}

std::array<float, 9> RawDevelopRecorder::composeCameraToAp1(const std::array<float, 9>& matrix) {
    return rawrcam::color::math::toColumnMajor(
        rawrcam::color::math::multiply(rawrcam::color::math::kLinearSrgbToAcesAp1, matrix));
}

void RawDevelopRecorder::recordSceneExposure(VkCommandBuffer command, uint32_t frameSlot, VkImageView view,
                                             uint32_t width, uint32_t height, const std::array<float, 9>& sensorToSrgb,
                                             const std::array<float, 4>& wb,
                                             const std::array<float, 4>& spot, uint32_t weighting,
                                             const std::array<float, 4>& focus) const {
    // Luma row = AP1 luma . camera->AP1 (column-major), the same working
    // space the render applies its gain in. White is the WB ceiling.
    constexpr std::array<float, 3> ap1Luma{0.2722287168f, 0.6740817658f, 0.0536895174f};
    const auto cameraToAp1 = composeCameraToAp1(sensorToSrgb);
    std::array<float, 3> lumaRow{};
    for (size_t c = 0; c < 3; ++c)
        for (size_t r = 0; r < 3; ++r) lumaRow[c] += ap1Luma[r] * cameraToAp1[c * 3 + r];
    const std::array<float, 3> ceilings{wb[0], 0.5f * (wb[1] + wb[2]), wb[3]};
    float whiteLuma = 0.0f;
    for (size_t c = 0; c < 3; ++c) whiteLuma += lumaRow[c] * ceilings[c];
    // X14U (Dec 22): the tone editor's histograms are of AP1 R, G, B, the space the look's curves work in.
    std::array<float, 9> display{};
    for (size_t r = 0; r < 3; ++r)
        for (size_t c = 0; c < 3; ++c) display[r * 3 + c] = cameraToAp1[c * 3 + r];
    monitor_.recordSceneExposure(command, frameSlot, view, width, height, lumaRow, 0.9f * whiteLuma, spot, weighting,
                                 ceilings, focus, display);
}

void RawDevelopRecorder::recordVideoScopes(VkCommandBuffer command, uint32_t slot, VkImageView view, VkImage image,
                                           uint32_t width, uint32_t height, int sensor, int rotation) const {
    monitor_.recordVideoScopes(command, slot, view, image, width, height, sensor, rotation);
}
void RawDevelopRecorder::showVideoScopes(VkCommandBuffer command, uint32_t slot) const {
    monitor_.showVideoScopes(command, slot);
}
void RawDevelopRecorder::restoreVideoScopes(VkCommandBuffer command, uint32_t slot) const {
    monitor_.restoreVideoScopes(command, slot);
}
}  // namespace rawrcam::pipeline
