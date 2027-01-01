#include "video/VideoRecorder.h"
#include "video/VideoRate.h"

#include <android/log.h>
#include <android/native_window_jni.h>
#include <vulkan/vulkan_android.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <stdexcept>
#include <string>

#include "develop/render/RenderedStillTypes.h"
#include "raw_highlight/Coloropp.hpp"
#include "tonemap_video_linear.h"
#include "tonemap_video_rgb10a2.h"
#include "tonemap_video_rgba8.h"
#include "geometry/HorizonLock.h"
#include "geometry/Stabilizer.h"
#include "video/VideoOutput.h"
#include "vulkan/VulkanContext.h"
namespace rawrcam::video {
rawr::post::StillDistortionCorrection VideoRecorder::distortionFor(const rawrcam::geometry::LensDistortionModel& lens,
                                                                  uint32_t rawWidth, uint32_t rawHeight) {
    const auto& demosaic = *resources_.demosaic_;
    const float scale = demosaic.frameScale();
    const uint32_t cropX = demosaic.cropX(), cropY = demosaic.cropY();
    const uint32_t cropW = demosaic.sourceWidth(), cropH = demosaic.sourceHeight();
    auto& c = distortionCache_;
    const bool same = c.valid && c.rawWidth == rawWidth && c.rawHeight == rawHeight && c.cropX == cropX &&
                      c.cropY == cropY && c.cropW == cropW && c.cropH == cropH && c.lens.k == lens.k &&
                      c.lens.fx == lens.fx && c.lens.cx == lens.cx && c.lens.outputScale == lens.outputScale &&
                      c.lens.width == lens.width && c.lens.height == lens.height;
    if (same) return c.correction;
    c = {lens, rawWidth, rawHeight, cropX, cropY, cropW, cropH, {}, true};
    const auto model = rawrcam::geometry::scaledTo(lens, rawWidth, rawHeight);
    if (!model) return c.correction;  // another aspect: record as is
    // Only the record crop is demosaiced: zoom just enough that every output
    // pixel samples inside it. The idle video viewfinder uses the same scale.
    const double outputScale = rawrcam::geometry::containedOutputScale(*model, cropX, cropY, cropW, cropH);
    auto& d = c.correction;
    d.enabled = true;
    d.model = rawr::post::StillDistortionCorrection::Model::Rational;
    d.intrinsic = {float(model->fx), float(model->fy), float(model->cx), float(model->cy), 0.0f};
    d.distortion = {float(model->k[0]), float(model->k[1]), float(model->k[2]), float(model->k[3]),
                    float(model->k[4])};
    d.rationalDenominator = {float(model->k[5]), float(model->k[6]), float(model->k[7])};
    d.outputFocal = {float(model->fx * outputScale), float(model->fy * outputScale)};
    d.frameOrigin = {float(cropX), float(cropY)};
    d.frameScale = scale;
    __android_log_print(ANDROID_LOG_INFO, "RawrNativeVideo",
                        "VIDEO_DISTORTION_CORRECTION raw=%ux%u crop=%u,%u %ux%u scale=%.4f outputScale=%.5f", rawWidth,
                        rawHeight, cropX, cropY, cropW, cropH, double(scale), outputScale);
    return c.correction;
}
// Look engine: the look's Dynamic Range stage, as in the viewfinder (the slot's previous frame's plan), measured on
// the first image and applied to it and to the second when there is one. The image is the caller's: the full path's
// post-demosaic image (the second is the SDR copy the tonemap reads, when distinct) or the fast path's small one.
void VideoRecorder::recordDynamicRange(VkCommandBuffer command, uint32_t frameSlot, uint32_t width, uint32_t height,
                                       rawr::local_tone::ImageRef first, rawr::local_tone::ImageRef second,
                                       const std::array<float, 3>& luma) {
    const auto look = resources_.requestedLook();
    const auto dr = look ? tonemap_integration::decodeDynamicRange(*look) : tonemap_integration::LookDynamicRange{};
    if (!look || !dr.active()) {
        if (resources_.dynamicRange_) resources_.dynamicRange_->skip(frameSlot);
        return;
    }
    if (!resources_.dynamicRange_)
        resources_.dynamicRange_ = std::make_unique<develop::rendered::DynamicRangeStage>(
            resources_.context_.gpuContext(), rawrcam::imaging::kRealtimeFramesInFlight, [](const std::string& line) {
                __android_log_print(ANDROID_LOG_WARN, "RawrNativeVideo", "%s", line.c_str());
            });
    develop::rendered::DynamicRangeTargets targets{};
    targets.width = width;
    targets.height = height;
    targets.first = first;
    if (second.image != VK_NULL_HANDLE && second.image != first.image) targets.second = second;
    targets.seed = develop::rendered::viewfinderToneStats.load();
    resources_.dynamicRange_->recordRealtime(command, frameSlot, targets, luma, dr);
}
void VideoRecorder::record(VkCommandBuffer command, uint32_t frameSlot, uint32_t imageIndex, uint32_t rawWidth,
                           uint32_t rawHeight, const VideoDemosaic::Frame& rawFrame,
                           const std::array<float, 9>& cameraToAp1, const tonemap::TonemapParams& params,
                           rawrcam::diagnostics::GpuTimingTracker& timing, const VideoProcessingConfig& activeConfig,
                           bool monitorEnabled, const std::function<VkCommandBuffer(VkCommandBuffer)>& splitSubmit,
                           const std::function<void(VkCommandBuffer, VkImageView, uint32_t, uint32_t)>& sceneMeter,
                           const rawrcam::geometry::LensDistortionModel* lensDistortion,
                           const color::DcpProfilePtr& dcp, float dcpWeight1, uint32_t lensMirror) {
    if (!resources_.tonemap_ || imageIndex >= output_.images_.size() || frameSlot >= resources_.monitor_.size() ||
        rawWidth < output_.extent_.width || rawHeight < output_.extent_.height)
        throw std::runtime_error("video output unavailable or RAW geometry invalid");
    std::array<VkImageMemoryBarrier, 4> begins{};
    uint32_t beginCount = 0;
    auto addBegin = [&](VkImage image, VkImageLayout oldLayout, VkAccessFlags access) {
        auto& b = begins[beginCount++];
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.oldLayout = oldLayout;
        b.newLayout = VK_IMAGE_LAYOUT_GENERAL;
        b.srcAccessMask = access;
        b.dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        b.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = image;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    };
    addBegin(output_.images_[imageIndex],
             output_.initialized_[imageIndex] ? output_.restingLayout() : VK_IMAGE_LAYOUT_UNDEFINED, 0);
    if (monitorEnabled)
        addBegin(resources_.monitor_[frameSlot].image,
                 resources_.monitorInitialized_[frameSlot] ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                                                           : VK_IMAGE_LAYOUT_UNDEFINED,
                 resources_.monitorInitialized_[frameSlot] ? VK_ACCESS_SHADER_READ_BIT : 0);
    else if (!resources_.dummyMonitorInitialized_)
        addBegin(resources_.dummyMonitor_.image, VK_IMAGE_LAYOUT_UNDEFINED, 0);
    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0,
                         nullptr, 0, nullptr, beginCount, begins.data());
    if (!monitorEnabled) resources_.dummyMonitorInitialized_ = true;
    // The slot's previous submission has retired before the slot is reused.
    resources_.collectStageTiming(frameSlot);
    film_.collect(frameSlot, resources_.lastFresh_[frameSlot], resources_.lastToneMs_[frameSlot],
                  resources_.lastTotalMs_[frameSlot]);
    resources_.lastFresh_[frameSlot] = false;
    const VkQueryPool stagePool = resources_.stagePools_[frameSlot];
    vkCmdResetQueryPool(command, stagePool, 0, resources_.kStageQueries);
    vkCmdWriteTimestamp(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, stagePool, 12);
    if (rawFrame.rawBuffer && rawFrame.rawStridePixels < rawWidth)
        throw std::runtime_error("video RAW buffer stride is invalid");
    if (rawFrame.rawBuffer) {
        VkBufferMemoryBarrier barrier{};
        barrier.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
        barrier.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        barrier.buffer = rawFrame.rawBuffer;
        barrier.size = VK_WHOLE_SIZE;
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0,
                             nullptr, 1, &barrier, 0, nullptr);
    }
    auto developedFrame = rawFrame;
    if (!activeConfig.lensShadingEnabled) {
        developedFrame.lensShading = nullptr;
        developedFrame.lensShadingCount = 0;
    }
    const auto finishFrame = [&] {
        if (monitorEnabled) {
            VkImageMemoryBarrier monitorReady{};
            monitorReady.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            monitorReady.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
            monitorReady.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            monitorReady.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
            monitorReady.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
            monitorReady.image = resources_.monitor_[frameSlot].image;
            monitorReady.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                                 0, 0, nullptr, 0, nullptr, 1, &monitorReady);
            resources_.monitorInitialized_[frameSlot] = true;
        }
        output_.initialized_[imageIndex] = true;
    };
    // utalpt's fast path (see VideoProcessingResources::prepare): RAW -> encoder YUV in one pass (~11 ms at 4K). It
    // runs for frames wider than 2560 px (4K, Open Gate) that need none of the full path's features, i.e. while the
    // mode's real-time profile has every switch off (Settings → Video Encoder → Real-time profiles), so a mode the
    // full path can't keep up with records without drops: 4K60 (~28 ms of 16.7) and Open Gate 4096x2304 at 30 fps
    // (~34 ms of 33.3, every feature off: diagnostics 20261125_132305). Switching a feature on there sends the mode
    // through the full path, to test. Narrower sizes run it only with debug.rawr.enc_fast 1. The reason is logged
    // once per take (VIDEO_FAST_PATH). The scopes don't update on fast-path frames.
    // Rawr AE meters a small camera-colour image this pass writes (Dec 21).
    const bool fastRate =
        rawrcam::video::videoModeFps().load(std::memory_order_relaxed) > 30 && output_.extent_.width > 2560u;
    const bool fastSize = output_.extent_.width > 2560u;
    const bool dcpOn = dcp && rawrcam::video::videoProfileDcp().load(std::memory_order_relaxed);
    // X14U (Jan 1): film is a display look, so LOG keeps its own picture.
    const bool filmAsked = film_.on() && params.renderTransform != tonemap::RenderTransform::Log;
    // The look's Local tone runs inside the fast pass (VideoFastPath's LocalTonePass); until then Range and Shadows were
    // in the viewfinder and missing from the file. Dehaze moves each colour on its own, which a gain can't carry: 4K at
    // up to 30 fps takes the full path for it, 4K60 and Open Gate (no time for that path) leave it out as before. With
    // film it runs on the film's small image.
    const auto fastLook = resources_.fastBake_ && resources_.fastBake_->lookEngine()
                              ? resources_.requestedLook()
                              : std::optional<tonemap_integration::LookSpec>{};
    const auto fastRange =
        fastLook ? tonemap_integration::decodeDynamicRange(*fastLook) : tonemap_integration::LookDynamicRange{};
    const bool fastTone = fastLook && fastRange.localLaplacian();
    const char* fastReason = nullptr;
    if (!resources_.fast_ || !resources_.fastBake_)
        fastReason = "unavailable";
    else if (!fastSize && !resources_.fastForced_)
        fastReason = "full_path_size";
    else if (!output_.yuv() || imageIndex >= VideoOutput::kYuvImages || !output_.yuvFrames_[imageIndex].buffer)
        fastReason = "no_yuv";
    else if (activeConfig.highlightEnabled)
        fastReason = "highlight";
    else if (rawFrame.noiseProfileValid && activeConfig.waveletDenoiseStrength > 0.0f)
        fastReason = "denoise";
    else if (resources_.processingKey_.fccSteps != 0u || resources_.processingKey_.defringeStrength > 0.0f)
        fastReason = "fcc_defringe";
    else if (dcpOn && !filmAsked)  // with film the profile runs on the film's small image
        fastReason = "dcp";
    // The fast path can't mirror; at 4K60 a front lens records unmirrored rather than through the full path.
    else if (lensDistortion || (!fastRate && lensMirror != 0u))
        fastReason = "geometry";
    else if (rawrcam::geometry::horizonSampling().active ||
             rawrcam::geometry::stabilizerEnabled().load(std::memory_order_relaxed))
        fastReason = "horizon_or_stabilise";
    else if (fastLook && fastRange.dehaze() && !filmAsked && !fastRate && output_.extent_.width <= 3840u)
        fastReason = "dehaze";
    else if (fastTone && !resources_.fast_->localToneAvailable())
        fastReason = "local_tone";
    else if (filmAsked && !resources_.fast_->filmAvailable())
        fastReason = "film";
    // Film: inside the fast pass, or after the full path's stages at 1080p. A 4K frame has no room for the full path and
    // the film (~27 of 33 ms without it), so there the film stays out rather than drop frames.
    const bool film = filmAsked && (!fastReason || !fastSize);
    if (!resources_.fastLogged_) {
        resources_.fastLogged_ = true;
        __android_log_print(ANDROID_LOG_INFO, "RawrNativeVideo", "VIDEO_FAST_PATH active=%d reason=%s rate60=%d localTone=%d shadows=%.0f range=%.1f",
                            fastReason ? 0 : 1, fastReason ? fastReason : "none", fastRate ? 1 : 0, fastTone ? 1 : 0,
                            double(fastRange.shadows), double(fastRange.target));
    }
    if (film_.on() && !filmLogged_) {
        filmLogged_ = true;
        const VkExtent2D size = film_.size(output_.extent_);
        __android_log_print(ANDROID_LOG_INFO, "RawrNativeVideo",
                            "VIDEO_FILM state=%s film=%d paper=%d out=%ux%u filmed=%ux%u path=%s dcp=%d",
                            film ? "on" : "off_for_this_recording", film_.look().film, film_.look().paper,
                            output_.extent_.width, output_.extent_.height, size.width, size.height,
                            fastReason ? "full" : "fast", dcpOn ? 1 : 0);
    }
    const auto toneLuma =
        develop::rendered::dynamicRangeLuma(cameraToAp1, params.aePostGain * std::exp2(params.exposureEV));
    const auto recordDcp = [&](VkCommandBuffer cmd, uint32_t width, uint32_t height, VkImageView first,
                               VkImageView second, bool profileCurve) {
        auto& processor = resources_.dcp_[frameSlot];
        if (!processor) processor = std::make_unique<develop::rendered::DcpRenderStage>(
            resources_.context_.physicalDevice(), resources_.context_.device(), true);
        processor->record(cmd, dcp, rawFrame.cameraToLinearSrgb, dcpWeight1, width, height, first, second, profileCurve);
    };
    if (!fastReason) {
        if (fastLook && resources_.fastLookSync_) resources_.fastLookSync_->sync(*fastLook);
        VideoFastPath::LocalTonePass tonePass{};
        const bool filmDehaze = film && fastLook && fastRange.dehaze();
        const bool smallTone = fastTone || filmDehaze;
        if (smallTone) {
            tonePass.luma = toneLuma;
            tonePass.run = [&](VkCommandBuffer cmd, VkImage image, VkImageView view, uint32_t width, uint32_t height) {
                recordDynamicRange(cmd, frameSlot, width, height, {image, view}, {}, toneLuma);
            };
        } else if (resources_.dynamicRange_) {
            resources_.dynamicRange_->skip(frameSlot);
        }
        VideoFastPath::FilmPass filmPass{};
        if (film) {
            const VkExtent2D size = film_.size(output_.extent_);
            filmPass.width = size.width;
            filmPass.height = size.height;
            filmPass.recoloured = dcpOn || filmDehaze;
            if (dcpOn)
                filmPass.edit = [&](VkCommandBuffer cmd, VkImageView view, uint32_t width, uint32_t height) {
                    recordDcp(cmd, width, height, view, VK_NULL_HANDLE, !resources_.tonemap_->lookEngine());
                };
            filmPass.run = [&, size](VkCommandBuffer cmd, uint32_t slot, VkImageView input, VkImageView filmed) {
                return film_.run(cmd, slot, input, filmed, size, rawFrame.cameraToLinearSrgb, params);
            };
        }
        tonemap::TonemapRecordInfo bakeTone{};
        bakeTone.cameraToWorkingColumnMajor3x3 = cameraToAp1.data();
        bakeTone.params = params;
        const auto& buffer = *output_.yuvFrames_[imageIndex].buffer;
        const VideoFastPath::EncoderTarget target{buffer.buffer,       buffer.yOffsetWords, buffer.yStrideWords,
                                                  buffer.cOffsetWords, buffer.cStrideWords, buffer.swapUV};
        resources_.fast_->record(command, frameSlot, developedFrame, *resources_.demosaic_, *resources_.fastBake_,
                                 bakeTone, target, output_.context_.queueFamily(),
                                 monitorEnabled ? resources_.monitor_[frameSlot].view : resources_.dummyMonitor_.view,
                                 monitorEnabled, stagePool, 0, 0, bool(sceneMeter), smallTone ? &tonePass : nullptr,
                                 film ? &filmPass : nullptr);
        // Dec 21 (user: AE stood still while recording): the fast path hands the meter its small image.
        if (sceneMeter) {
            const auto meterImage = resources_.fast_->meterImage(frameSlot);
            if (meterImage.view != VK_NULL_HANDLE) sceneMeter(command, meterImage.view, meterImage.width, meterImage.height);
        }
        timing.markVideoDemosaicDone(command, frameSlot);
        timing.markVideoPostDone(command, frameSlot);
        resources_.stagePending_[frameSlot] = true;
        finishFrame();
        return;
    }
    resources_.demosaic_->record(command, frameSlot, developedFrame);
    if (sceneMeter)
        sceneMeter(command, resources_.demosaic_->outputView(frameSlot), output_.extent_.width, output_.extent_.height);
    timing.markVideoDemosaicDone(command, frameSlot);
    vkCmdWriteTimestamp(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, stagePool, 13);
    // Submitting the frame in parts lets the GPU run the encoder's own
    // input conversion between them instead of queueing it behind one long
    // command buffer.
    if (splitSubmit) command = splitSubmit(command);
    const std::array<float, 3> gains{rawFrame.wb[0], 0.5f * (rawFrame.wb[1] + rawFrame.wb[2]), rawFrame.wb[3]};
    auto& stage = *resources_.post_[frameSlot];
    rawr::post::DenoiseRequest denoise{};
    if (activeConfig.waveletDenoiseStrength > 0.0f && develop::rendered::videoChromaRequested()) {
        // Chroma denoise: the level is measured from the frames themselves and smoothed over time. The device noise profile is
        // not used (it is far off), so the first frame of a slot passes through nearly untouched.
        denoise.chroma = true;
        denoise.chromaTemporal = true;
    } else if (rawFrame.noiseProfileValid) {
        denoise.strength = activeConfig.waveletDenoiseStrength;
        denoise.detail = activeConfig.waveletDenoiseDetail;
        denoise.forceY = activeConfig.waveletDenoiseForceY;
        denoise.maxScale = activeConfig.waveletDenoiseScales;
        denoise.noiseA = rawFrame.noiseA;
        denoise.noiseB = rawFrame.noiseB;
    }
    rawr::shading::LensShadingMapView shading{};
    if (developedFrame.lensShading) {
        shading = {developedFrame.lensShadingWidth, developedFrame.lensShadingHeight, developedFrame.lensShading,
                   developedFrame.lensShadingCount};
    }
    const rawr::highlight::ColoroppSensorGeometry geometry{rawWidth, rawHeight, resources_.demosaic_->cropX(),
                                                           resources_.demosaic_->cropY(),
                                                           resources_.demosaic_->frameScale()};
    auto lensCorrection =
        lensDistortion ? distortionFor(*lensDistortion, rawWidth, rawHeight) : rawr::post::StillDistortionCorrection{};
    // X14U horizon lock: rotate the output about the centre and zoom in by the lock's fixed crop. Without a lens
    // profile (or with correction off) a plain pinhole model carries it; its focal length cancels out.
    // Stabilisation rides on the same remap: the frame's shake (from the gyro track, at its capture time) turns the
    // sampling back by its roll and shifts it by its pitch and yaw, inside the same fixed crop.
    if (const auto lock = rawrcam::geometry::horizonSampling(); lock.active) {
        const bool profiled = lensCorrection.enabled;
        if (!lensCorrection.enabled) {
            rawrcam::geometry::LensDistortionModel pinhole;
            pinhole.width = rawWidth;
            pinhole.height = rawHeight;
            pinhole.fx = pinhole.fy = double(rawWidth);
            pinhole.cx = (double(rawWidth) - 1.0) * 0.5;
            pinhole.cy = (double(rawHeight) - 1.0) * 0.5;
            lensCorrection = distortionFor(pinhole, rawWidth, rawHeight);
        }
        if (lensCorrection.enabled) {
            lensCorrection.outputFocal[0] *= lock.scale;
            lensCorrection.outputFocal[1] *= lock.scale;
            lensCorrection.rollCos = lock.cosA;
            lensCorrection.rollSin = lock.sinA;
            rawrcam::geometry::StabilizerSample shake;
            if (rawrcam::geometry::stabilizerEnabled().load(std::memory_order_relaxed) &&
                rawrcam::geometry::stabilizerTrack().at(
                    rawrcam::geometry::stabilizerFrameTimeNs().load(std::memory_order_relaxed), shake)) {
                // A lens profile's normalized units are the ray's tangent (radians for small turns); the pinhole's
                // focal is the frame width, so scale by the lens's real focal over the sensor width.
                const float unit = profiled ? 1.0f : rawrcam::geometry::stabilizerFocalNorm().load(std::memory_order_relaxed);
                const float angle = std::atan2(lock.sinA, lock.cosA) - shake.roll;
                lensCorrection.rollCos = std::cos(angle);
                lensCorrection.rollSin = std::sin(angle);
                // A camera turn about y moves the scene left in the image; about x, down.
                lensCorrection.shiftX = -shake.yaw * unit;
                lensCorrection.shiftY = shake.pitch * unit;
            }
        }
    }
    lensCorrection.mirror = lensMirror;
    stage.record(command, resources_.demosaic_->outputImage(frameSlot), resources_.demosaic_->outputView(frameSlot),
                 resources_.demosaic_->clipStateImage(frameSlot), resources_.demosaic_->clipStateView(frameSlot), gains,
                 activeConfig.highlightEnabled, lensCorrection, stagePool, false, activeConfig.highlightMethod,
                 activeConfig.highlightThreshold, activeConfig.highlightCompression,
                 std::max(params.aePostGain * std::exp2(params.exposureEV), 1.0e-6f), shading, rawFrame.cfa, denoise,
                 geometry, rawFrame.cameraToLinearSrgb.data());
    // X14U: DCP only where the real-time profile allows it.
    if (dcpOn)
        recordDcp(command, output_.extent_.width, output_.extent_.height, stage.outputView(), stage.sdrOutputView(),
                  !resources_.tonemap_->lookEngine());
    if (resources_.tonemap_->lookEngine())
        recordDynamicRange(command, frameSlot, output_.extent_.width, output_.extent_.height,
                           {stage.outputImage(), stage.outputView()}, {stage.sdrOutputImage(), stage.sdrOutputView()},
                           toneLuma);
    timing.markVideoPostDone(command, frameSlot);
    vkCmdWriteTimestamp(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, stagePool, 14);
    if (splitSubmit) command = splitSubmit(command);
    VkImageMemoryBarrier postReady{};
    postReady.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    postReady.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    postReady.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    postReady.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    postReady.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    postReady.image = stage.sdrOutputImage();
    postReady.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0,
                         nullptr, 0, nullptr, 1, &postReady);
    tonemap::TonemapRecordInfo tone{};
    tone.commandBuffer = command;
    tone.input = {stage.sdrOutputView(), VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_GENERAL, output_.extent_.width,
                  output_.extent_.height};
    tone.output = {output_.views_[imageIndex], output_.outputFormat_, VK_IMAGE_LAYOUT_GENERAL, output_.extent_.width,
                   output_.extent_.height};
    tone.monitor = {monitorEnabled ? resources_.monitor_[frameSlot].view : resources_.dummyMonitor_.view,
                    VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_LAYOUT_GENERAL,
                    videoMonitorExtent(output_.extent_.width, output_.extent_.height).width,
                    videoMonitorExtent(output_.extent_.width, output_.extent_.height).height};
    tone.monitorEnabled = monitorEnabled;
    if (stage.coloroppToneRequired() && params.renderTransform == tonemap::RenderTransform::Existing) {
        tone.highlightCompression = rawr::highlight::coloroppToneCompression(activeConfig.highlightCompression);
        tone.highlightExposureGain = rawr::highlight::coloroppToneExposureGain(
            std::max(params.aePostGain * std::exp2(params.exposureEV), 1.0e-6f));
    }
    tone.frameSlot = frameSlot;
    tone.cameraToWorkingColumnMajor3x3 = cameraToAp1.data();
    tone.params = params;
    if (resources_.lookSync_)
        if (auto look = resources_.requestedLook()) {
            // The camera profile's own tone curve is what the Profile curve tonemap uses.
            if (dcp) look->profileToneCurve = dcp->toneCurve;
            resources_.lookSync_->sync(*look);
        }
    // Film in the tonemap's place; the tonemap when the film can't run this frame.
    VideoFilm::Target filmTarget{output_.images_[imageIndex], output_.views_[imageIndex], output_.outputFormat_,
                                 output_.extent_, VK_NULL_HANDLE, {tone.monitor.width, tone.monitor.height}};
    if (monitorEnabled) filmTarget.monitor = resources_.monitor_[frameSlot].image;
    if (!film || !film_.recordFull(command, frameSlot, stage.sdrOutputView(), filmTarget, rawFrame.cameraToLinearSrgb,
                                   params))
        resources_.tonemap_->record(tone);
    vkCmdWriteTimestamp(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, stagePool, 15);
    resources_.stagePending_[frameSlot] = true;
    if (output_.yuv()) {
        // YUV encoder input: pack the tonemapped frame into the encoder buffer.
        output_.recordYuvPack(command, imageIndex);
    } else {
        VkImageMemoryBarrier end{};
        end.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        end.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
        end.newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        end.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        end.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        end.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        end.image = output_.images_[imageIndex];
        end.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0,
                             nullptr, 0, nullptr, 1, &end);
    }
    finishFrame();
}
}  // namespace rawrcam::video
