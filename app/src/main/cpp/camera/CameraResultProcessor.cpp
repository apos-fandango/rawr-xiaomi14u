#include "camera/CameraResultProcessor.h"
#include <sys/system_properties.h>

#include <cstdlib>
#include <utility>

#include "camera/CameraResultReader.h"
#include "camera/CameraWhiteBalanceControls.h"
#include "diagnostics/logging/RuntimeTraceRecorder.h"
#include "metadata/CameraMetadataReader.h"
#include "metadata/MetadataDiagnostics.h"

#ifdef __ANDROID__
#include "video/RawVideoWriter.h"
#endif

namespace rawrcam::camera {
void CameraResultProcessor::reset() {
    resultState_.reset();
    metadataLogCount_ = frameOrdinal_ = 0;
    callbackAuditCount_ = rejectAuditCount_ = acceptAuditCount_ = 0;
}
void CameraResultProcessor::auditCallback(uint64_t callbackGeneration, uint64_t generation, bool active,
                                          bool hasContext, bool hasResult) {
    if (callbackAuditCount_++ >= 6) return;
    diag("PIPELINE_CAPTURE_RESULT_CALLBACK callbackGeneration=" + std::to_string(callbackGeneration) +
         " currentGeneration=" + std::to_string(generation) + " active=" + (active ? "true" : "false") +
         " hasCameraContext=" + (hasContext ? "true" : "false") + " hasResult=" + (hasResult ? "true" : "false"));
}
namespace {
bool photoStreamUsesViewfinderWb() {
    char value[PROP_VALUE_MAX] = {};
    return !(__system_property_get("debug.rawr.photo_stream_vf_wb", value) > 0 && value[0] == '0');
}
// debug.rawr.photo_stream_vf_lsc 1 = a photo-stream still uses the viewfinder's lens shading map (test switch).
bool photoStreamUsesViewfinderLsc() {
    char value[PROP_VALUE_MAX] = {};
    return __system_property_get("debug.rawr.photo_stream_vf_lsc", value) > 0 && value[0] == '1';
}
// Corner / centre gain per channel (R, Gr, Gb, B) of a lens shading map, for the log.
std::string shadingSummary(const std::vector<float>& map, uint32_t w, uint32_t h) {
    if (map.empty() || w < 3 || h < 3 || map.size() != size_t(w) * h * 4u) return "none";
    const auto at = [&](uint32_t x, uint32_t y, int c) { return map[(size_t(y) * w + x) * 4u + c]; };
    std::string out = std::to_string(w) + "x" + std::to_string(h);
    for (int c = 0; c < 4; ++c) {
        const float centre = at(w / 2, h / 2, c);
        const float corner = 0.25f * (at(0, 0, c) + at(w - 1, 0, c) + at(0, h - 1, c) + at(w - 1, h - 1, c));
        out += (c == 0 ? " cornerOverCentre=" : ",") + std::to_string(centre > 0 ? corner / centre : 0.0f);
    }
    return out;
}
}  // namespace
CameraResultActions CameraResultProcessor::process(const CameraRequest* requestCopy, const ACameraMetadata* result,
                                                   CameraControlState& control,
                                                   const metadata::CameraContextMetadataPtr& cameraContext,
                                                   const std::optional<LevelOverride>& viewfinderLevels,
                                                   const std::optional<LevelOverride>& photoLevels, bool photoStream,
                                                   bool sensorModeOverridden, uint64_t latestSubmittedRequestSerial) {
    CameraResultActions actions{};
    const auto requestObservation = readCameraRequestObservation(requestCopy);
    const auto* provenance = requestObservation.provenance ? &*requestObservation.provenance : nullptr;

    std::string error;
    // Colour from the last valid frame of this camera context when the result has none.
    const bool fallbackUsable = lastColor_ && lastColor_->cameraContext == cameraContext;
    auto frame = metadata::readFrameMetadataSnapshot(result, cameraContext, frameOrdinal_ + 1, &error,
                                                     fallbackUsable ? &*lastColor_ : nullptr);
    const auto& staticLevels = metadata::isCaptureStreamStill(photoStream, provenance ? provenance->optimizedStillRequestId : 0)
                                   ? photoLevels : viewfinderLevels;
    if (frame && staticLevels) {
        frame->blackLevelPhysicalRggb = staticLevels->blackRggb;
        frame->effectiveWhiteLevel = staticLevels->white;
        frame->effectiveWhiteLevelSource = metadata::EffectiveWhiteLevelSource::ProfileStatic;
    }
    // Dec 16 (user: 3x 50 MP warm next to 12 MP; seen live when the preview restores after the shot): a still from
    // the separate photo stream (50 MP in opMode 33011) carries the HAL's own white balance for that stream, which
    // differs from the viewfinder's (log, 3x: still gains R 1.50 / B 1.82 vs 12 MP 1.16 / 2.74; 0.5x red 1.14 vs
    // 1.28). With auto white balance the still now takes the viewfinder's latest colour (gains, transform, neutral),
    // so it matches what was framed. adb debug.rawr.photo_stream_vf_wb 0 = the still's own.
    if (frame && photoStream && frame->awbMode != 0 && fallbackUsable &&
        metadata::isCaptureStreamStill(photoStream, provenance ? provenance->optimizedStillRequestId : 0) &&
        photoStreamUsesViewfinderWb()) {
        frame->colorCorrectionGainsRggb = lastColor_->colorCorrectionGainsRggb;
        frame->colorCorrectionTransform = lastColor_->colorCorrectionTransform;
        frame->colorCorrectionMode = lastColor_->colorCorrectionMode;
        frame->neutralColorPoint = lastColor_->neutralColorPoint;
        frame->hasNeutralColorPoint = lastColor_->hasNeutralColorPoint;
        if (photoWbLogs_ < 4) {
            ++photoWbLogs_;
            diag("PHOTO_STREAM_VIEWFINDER_WB gains=" + std::to_string(frame->colorCorrectionGainsRggb[0]) + "," +
                 std::to_string(frame->colorCorrectionGainsRggb[3]));
        }
    }
    // Dec 16 (user: 50 MP greenish in the middle, pinker at the edges next to 12 MP; 3x centre B/G 0.81 vs corners
    // 0.87, 12 MP flat): the photo stream's still carries its own lens shading map. Log both maps; test switch
    // debug.rawr.photo_stream_vf_lsc 1 = the still uses the viewfinder's map (same normalized active-array grid).
    if (frame && photoStream && fallbackUsable &&
        metadata::isCaptureStreamStill(photoStream, provenance ? provenance->optimizedStillRequestId : 0)) {
        const bool useVf = photoStreamUsesViewfinderLsc() && !lastColor_->lensShadingMap.empty() &&
                           lastColor_->lensShadingMapWidth == frame->lensShadingMapWidth &&
                           lastColor_->lensShadingMapHeight == frame->lensShadingMapHeight;
        if (photoLscLogs_ < 6) {
            ++photoLscLogs_;
            diag("PHOTO_STREAM_LSC still=" +
                 shadingSummary(frame->lensShadingMap, frame->lensShadingMapWidth, frame->lensShadingMapHeight) +
                 " viewfinder=" +
                 shadingSummary(lastColor_->lensShadingMap, lastColor_->lensShadingMapWidth,
                                lastColor_->lensShadingMapHeight) +
                 " use=" + (useVf ? "viewfinder" : "still"));
        }
        if (useVf) frame->lensShadingMap = lastColor_->lensShadingMap;
    }
    if (frame) {
        frame->requestedExposureTimeNs = requestObservation.exposureTimeNs;
        frame->requestedSensitivity = requestObservation.sensitivity;
        frame->beforeTakeRate = control.recordingFps > 0 && requestObservation.targetFpsMax.value_or(0) > control.recordingFps;
        if (provenance && provenance->optimizedStillRequestId != 0) {
            frame->optimizedStillRequestId = provenance->optimizedStillRequestId;
            frame->stillKeepsExposure = provenance->keepsOwnExposure;
            actions.expectedStillFocus = provenance->stillFocusDistance;
        }
    }
    if (!frame) {
        if (rejectAuditCount_ < 6) {
            ++rejectAuditCount_;
            diag("PIPELINE_FRAME_METADATA_REJECT generation=" + std::to_string(cameraContext->cameraContextGeneration) +
                 " error=" + error);
        }
        if (metadataLogCount_ < 3) diag("FRAME_METADATA_REJECT error=" + error);
        return actions;
    }
#ifdef __ANDROID__
    // X14U (Jan 2, from Paulo's 17U fork): RAW video keeps each frame's levels and colour with the frame (the DNGs' tags).
    if (video::RawVideoWriter::instance().active()) {
        std::array<float, 3> neutral = frame->neutralColorPoint;
        if (!frame->hasNeutralColorPoint) {
            const auto& g = frame->colorCorrectionGainsRggb;
            const float green = 0.5f * (g[1] + g[2]);
            neutral = {g[0] > 0 ? green / g[0] : 0.0f, 1.0f, g[3] > 0 ? green / g[3] : 0.0f};
        }
        video::RawVideoWriter::instance().offerMeta(int64_t(frame->timestampNs), frame->blackLevelPhysicalRggb,
                                                    frame->effectiveWhiteLevel, neutral, frame->sensitivity,
                                                    frame->exposureTimeNs, &frame->lensShadingMap,
                                                    frame->lensShadingMapWidth, frame->lensShadingMapHeight);
    }
#endif
    // Viewfinder results only: a still that borrowed colour must not seed it.
    if (!provenance || provenance->optimizedStillRequestId == 0) lastColor_ = *frame;
    if (acceptAuditCount_ < 6) {
        ++acceptAuditCount_;
        diag("PIPELINE_FRAME_METADATA_ACCEPTED generation=" + std::to_string(cameraContext->cameraContextGeneration) +
             " timestampNs=" + std::to_string(frame->timestampNs));
    }
    ++frameOrdinal_;
    auto observation = readCameraControlResult(result, control.capabilities, cameraContext->geometry);
    actions.requestAfMode = requestObservation.afMode;
    actions.resultAfMode = observation.afMode;
    actions.resultLensState = observation.lensState;
    const auto audit = resultState_.observe(control, *frame, std::move(observation), provenance,
                                            latestSubmittedRequestSerial, sensorModeOverridden);
    if (audit) {
        if (audit->shouldLog) diag(describeCameraPriorityAudit(*audit));
        if (audit->fallbackToAuto) {
            const auto failedMode = control.exposureMode;
            diag("CAMERA_AE_PRIORITY_FALLBACK_TO_AUTO mode=" + std::to_string(static_cast<int>(failedMode)) +
                 " serial=" + std::to_string(provenance->requestSerial) +
                 " reason=" + (audit->priorityMismatch ? std::string("priority,") : std::string()) +
                 (audit->ownedAxisMismatch ? std::string("owned_axis,") : std::string()));
            actions.fallbackToAuto = true;
            rawrcam::diagnostics::RuntimeTraceRecorder::instance().record(
                rawrcam::diagnostics::RuntimeTraceStage::ExposureMode, frame->timestampNs, frame->frameOrdinal, -1,
                frame->exposureTimeNs, frame->sensitivity, 0x80000000u | static_cast<std::uint32_t>(failedMode),
                static_cast<std::int64_t>(ExposureControlMode::Auto), std::atoi(control.capabilities.cameraId.c_str()));
        }
    }
    if (metadataLogCount_ < 3) {
        diag(metadata::describe(*frame));
        ++metadataLogCount_;
    }
    actions.optimizedStill = provenance && provenance->optimizedStillRequestId != 0;
    // X14U (Dec 25): last, once every reader of the camera's own white balance above has had it.
    const auto cameraGains = frame->colorCorrectionGainsRggb;
    const bool shifted = applyWhiteBalanceShift(control, *frame);
    if (shifted != wbShiftLogged_ || (shifted && actions.optimizedStill)) {
        wbShiftLogged_ = shifted;
        const auto& g = frame->colorCorrectionGainsRggb;
        diag(std::string("WB_SHIFT ") + (shifted ? "on" : "off") + " still=" + (actions.optimizedStill ? "1" : "0") +
             " awbMode=" + std::to_string(frame->awbMode) + " gains=" + std::to_string(cameraGains[0]) + "," +
             std::to_string(cameraGains[1]) + "," + std::to_string(cameraGains[3]) + "->" + std::to_string(g[0]) + "," +
             std::to_string(g[1]) + "," + std::to_string(g[3]));
    }
    actions.frame = std::move(frame);
    return actions;
}
}  // namespace rawrcam::camera
