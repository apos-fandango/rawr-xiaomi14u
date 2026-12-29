#include "camera/CameraFocusControls.h"
#include "camera/FaceOptions.h"

#include <algorithm>
#include <cmath>

#include "camera/StillFocus.h"

namespace rawrcam::camera {

void CameraFocusControls::reset(CameraControlState& state) {
    *this = CameraFocusControls{};
    state.tapAfActive = false;
    state.focusRests = false;
}

bool CameraFocusControls::requestMode(CameraControlState& state, FocusControlMode mode, uint64_t requestId) {
    state.focusRequestId = std::max(state.focusRequestId, requestId);
    if (mode == FocusControlMode::Manual && !state.capabilities.manualFocusSupported) return false;
    if (mode == FocusControlMode::LockedAuto && !state.capabilities.tapAfSupported) return false;
    if (mode == FocusControlMode::Manual && state.focusMode != mode && state.appliedFocusDistance &&
        state.capabilities.minimumFocusDistance > 0 && std::isfinite(state.capabilities.minimumFocusDistance) &&
        std::isfinite(*state.appliedFocusDistance)) {
        state.requestedManualFocusNormalized =
            std::clamp(1.0f - *state.appliedFocusDistance / state.capabilities.minimumFocusDistance, 0.0f, 1.0f);
    }
    // A tap locked where it is (the half press after a tap): nothing is sent to the lens. Dec 29: the cancel that went
    // out here ran continuous AF for a frame. With Continuous AF off the same goes for every way between AF and AF-L.
    if ((mode == FocusControlMode::LockedAuto && state.tapAfActive) ||
        (state.singleAf && mode != FocusControlMode::Manual &&
         (state.tapAfActive || state.focusRests || state.focusMode == FocusControlMode::LockedAuto))) {
        if (mode == FocusControlMode::LockedAuto) {
            state.tapAfActive = state.tapAfActive || state.focusRests;
            state.focusRests = false;
            tapPolicy_.clear();
        }
        state.focusMode = mode;
        if (mode == FocusControlMode::Continuous) rest(state);
        return true;
    }
    state.focusMode = mode;
    clearTap(state);
    return true;
}

bool CameraFocusControls::requestManualFocus(CameraControlState& state, float normalized, uint64_t requestId) {
    state.focusRequestId = std::max(state.focusRequestId, requestId);
    if (!std::isfinite(normalized) || !state.capabilities.manualFocusSupported) return false;
    state.requestedManualFocusNormalized = std::clamp(normalized, 0.0f, 1.0f);
    state.focusMode = FocusControlMode::Manual;
    // Every scrub step lands here; only the first, leaving a live tap, cancels
    // its scan (the HAL holds a finished AUTO scan's lens position until then).
    clearTap(state);
    return true;
}

std::optional<CameraTapFocusPlan> CameraFocusControls::planTap(const CameraControlState& state,
                                                               const metadata::SensorGeometry& geometry,
                                                               SensorPoint point) const {
    if (!state.capabilities.tapAfSupported) return std::nullopt;
    const auto region = tapFocusRegion(geometry, point);
    if (!region) return std::nullopt;
    return CameraTapFocusPlan{*region, state.tapAfActive || state.focusRests || trigger_ != CameraFocusTrigger::Idle,
                              point};
}

bool CameraFocusControls::widen(CameraControlState& state, const metadata::SensorGeometry& geometry) {
    if (!mayWiden(state)) return false;
    const auto region = wideFocusRegion(geometry, tapPoint_);
    if (!region) return false;
    invalidateFocus(state);
    region_ = region;
    widened_ = true;
    trigger_ = CameraFocusTrigger::Start;
    return true;
}

void CameraFocusControls::acceptTap(CameraControlState& state, const CameraTapFocusPlan& plan, int64_t nowMs) {
    invalidateFocus(state);
    // A viewfinder tap is an AF request: leave MF (AF_MODE_OFF would ignore it)
    // for continuous AF steered to the tap, exactly like a tap from AF.
    if (state.focusMode == FocusControlMode::Manual) state.focusMode = FocusControlMode::Continuous;
    region_ = plan.region;
    tapPoint_ = plan.point;
    widened_ = false;
    state.focusRests = false;
    state.tapAfActive = true;
    tapPolicy_.acceptedTap(state.focusMode == FocusControlMode::Continuous && !state.capabilities.tapAfHoldsUntilNextTap,
                           nowMs, faceOptions().tapHoldMs.load(std::memory_order_relaxed));
    faceSteering_ = false;
    trigger_ = CameraFocusTrigger::Start;
}

void CameraFocusControls::rest(CameraControlState& state) {
    state.tapAfActive = false;
    state.focusRests = true;
    state.afLockInPlace = false;
    widened_ = false;
    tapPolicy_.clear();
    faceSteering_ = false;
    // As in clearTap: these routes keep a tap's region.
    if (!state.capabilities.tapAfHoldsUntilNextTap) region_.reset();
}

void CameraFocusControls::leaveRest(CameraControlState& state) {
    if (!state.focusRests) return;
    invalidateFocus(state);
    state.focusRests = false;
    trigger_ = state.capabilities.tapAfHoldsUntilNextTap ? CameraFocusTrigger::Idle : CameraFocusTrigger::Cancel;
}

void CameraFocusControls::clearTap(CameraControlState& state, bool cancelScan) {
    if (state.singleAf && state.focusMode == FocusControlMode::Continuous &&
        (state.tapAfActive || state.focusRests)) {
        rest(state);
        return;
    }
    state.focusRests = false;
    invalidateFocus(state);
    // Only a tap still in play has a scan to cancel.
    cancelScan = cancelScan && (state.tapAfActive || trigger_ == CameraFocusTrigger::Start);
    state.tapAfActive = false;
    widened_ = false;
    tapPolicy_.clear();
    faceSteering_ = false;
    // vivo-gated routes: after a tap scan, an AF cancel or dropping the tap's
    // AF region crashes the provider (leaving a tap for MF or AF-C does both).
    // Keep the region on every later request; the mode change alone ends the tap.
    if (state.capabilities.tapAfHoldsUntilNextTap) {
        trigger_ = CameraFocusTrigger::Idle;
        return;
    }
    region_.reset();
    trigger_ = cancelScan ? CameraFocusTrigger::Cancel : CameraFocusTrigger::Idle;
}

bool CameraFocusControls::expireTap(CameraControlState& state, int64_t nowMs) {
    if (!tapPolicy_.shouldClear(nowMs)) return false;
    clearTap(state);
    return true;
}

bool CameraFocusControls::finishTrigger() {
    if (trigger_ == CameraFocusTrigger::Idle) return false;
    trigger_ = CameraFocusTrigger::Idle;
    return true;
}

FaceFocusChange CameraFocusControls::steerFaces(CameraControlState& state,
                                                const metadata::SensorGeometry* geometry, bool requestReady) {
    for (auto& face : state.faceDetections) {
        face.afTarget = false;
        face.afEye.reset();
    }
    if (state.singleAf && faceSteering_ && !state.tapAfActive) {
        faceSteering_ = false;
        region_.reset();
        return FaceFocusChange::Cleared;
    }
    if (state.focusMode != FocusControlMode::Continuous || state.tapAfActive || state.singleAf ||
        !state.faceDetectionEnabled || !state.capabilities.faceDetectSupported || !state.capabilities.faceAfSteering ||
        !faceOptions().focus.load(std::memory_order_relaxed) ||
        state.capabilities.maxAfRegions <= 0 || !geometry || !requestReady) {
        faceSteering_ = false;
        return FaceFocusChange::None;
    }
    if (state.faceDetections.empty()) {
        if (!faceSteering_) return FaceFocusChange::None;
        faceSteering_ = false;
        region_.reset();
        return FaceFocusChange::Cleared;
    }
    auto selected = state.faceDetections.begin();
    if (faceSteering_ && lastFace_.id >= 0) {
        const auto same = std::find_if(selected, state.faceDetections.end(),
                                      [&](const auto& f) { return f.id == lastFace_.id; });
        if (same != state.faceDetections.end()) selected = same;
    }
    auto& face = *selected;
    const auto previousEye = selectedEye_;
    if (!faceSteering_ || face.id != lastFace_.id) selectedEye_ = 0;
    if (!face.eyes[selectedEye_] && face.eyes[1 - selectedEye_]) selectedEye_ = 1 - selectedEye_;
    const auto eye = face.eyes[selectedEye_];
    face.afTarget = true;
    face.afEye = eye;
    const bool sameTarget = faceSteering_ && face.id == lastFace_.id &&
                            eye.has_value() == lastFace_.afEye.has_value() && (!eye || selectedEye_ == previousEye);
    const bool sameSize = lastFace_.w > 0 && lastFace_.h > 0 &&
                          std::abs(face.w / lastFace_.w - 1.0f) < 0.20f &&
                          std::abs(face.h / lastFace_.h - 1.0f) < 0.20f;
    // Stay well inside even a small eye region before suppressing motion.
    const float eyeMotionThreshold = std::min({0.005f, face.w * 0.045f, face.h * 0.03f});
    if (sameTarget && sameSize && eye && std::hypot((*eye)[0] - (*lastFace_.afEye)[0],
                                       (*eye)[1] - (*lastFace_.afEye)[1]) < eyeMotionThreshold) {
        face.afEye = lastFace_.afEye;
        return FaceFocusChange::None;
    }
    if (sameTarget && !eye) {
        const float dx = std::abs(face.x + face.w * 0.5f - (lastFace_.x + lastFace_.w * 0.5f));
        const float dy = std::abs(face.y + face.h * 0.5f - (lastFace_.y + lastFace_.h * 0.5f));
        const float dw = lastFace_.w > 1e-6f ? std::abs(face.w - lastFace_.w) / lastFace_.w : 1.0f;
        const float dh = lastFace_.h > 1e-6f ? std::abs(face.h - lastFace_.h) / lastFace_.h : 1.0f;
        if (dx < 0.02f && dy < 0.02f && dw < 0.20f && dh < 0.20f) return FaceFocusChange::None;
    }
    // Use a small face-relative area around the eye, retaining the sensor's
    // minimum metering footprint and the existing coordinate conversion.
    auto target = face;
    if (eye) {
        target.w = face.w * 0.18f;
        target.h = face.h * 0.12f;
        target.x = std::max(0.0f, (*eye)[0] - target.w * 0.5f);
        target.y = std::max(0.0f, (*eye)[1] - target.h * 0.5f);
    }
    const auto region = faceFocusRegion(*geometry, target);
    if (!region) {
        face.afTarget = false;
        face.afEye.reset();
        return FaceFocusChange::None;
    }
    region_ = region;
    faceSteering_ = true;
    lastFace_ = face;
    return FaceFocusChange::Updated;
}

}  // namespace rawrcam::camera
