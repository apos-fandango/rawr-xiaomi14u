#include <cassert>
#include <cmath>
#include <iostream>
#include <limits>

#include "camera/CameraFocusControls.h"
#include "camera/FaceOptions.h"
#include "camera/CameraRequestProvenance.h"
#include "camera/CameraResultState.h"
#include "camera/StillFocus.h"

using namespace rawrcam::camera;

CameraControlState controls() {
    CameraControlState state;
    state.capabilities.tapAfSupported = true;
    state.capabilities.manualFocusSupported = true;
    state.capabilities.minimumFocusDistance = 10;
    state.capabilities.faceDetectSupported = true;
    state.capabilities.maxAfRegions = 1;
    state.capabilities.maxAeRegions = 1;
    state.capabilities.priorityAeTargetFpsMin = 5;
    state.capabilities.priorityAeTargetFpsMax = 30;
    state.requestedSensitivity = 100;
    state.requestedExposureTimeNs = 10000000;
    return state;
}

rawrcam::metadata::SensorGeometry geometry() {
    rawrcam::metadata::SensorGeometry geometry;
    geometry.activeArray = {0, 0, 1000, 2000, true};
    geometry.preCorrectionActiveArray = {100, 200, 1100, 2200, true};
    return geometry;
}

void regionGeometry() {
    auto g = geometry();
    const auto tap = tapFocusRegion(g, {0.5f, 0.5f});
    assert(tap && *tap == (CameraMeteringRegion{550, 1100, 650, 1300, 1000}));
    assert(*tapFocusRegion(g, {0, 0}) == (CameraMeteringRegion{100, 200, 150, 300, 1000}));
    assert(*tapFocusRegion(g, {1, 1}) == (CameraMeteringRegion{1049, 2099, 1100, 2200, 1000}));
    assert(tapFocusRegion(g, {-10, 20}) == tapFocusRegion(g, {0, 1}));
    assert(!tapFocusRegion(g, {std::numeric_limits<float>::quiet_NaN(), 0.5f}));
    assert(!tapFocusRegion(g, {0.5f, std::numeric_limits<float>::infinity()}));
    const FaceDetection face{0.4f, 0.4f, 0.2f, 0.2f, 80};
    // Regression: a non-zero array origin must be added for face regions too.
    assert(*faceFocusRegion(g, face) == (CameraMeteringRegion{475, 950, 725, 1450, 1000}));
    g.preCorrectionActiveArray.valid = false;
    assert(*faceFocusRegion(g, face) == (CameraMeteringRegion{375, 750, 625, 1250, 1000}));
    assert(*tapFocusRegion(g, {0.5f, 0.5f}) == (CameraMeteringRegion{450, 900, 550, 1100, 1000}));
    g.activeArray = {10, 20, 11, 21, true};
    assert(*tapFocusRegion(g, {0.5f, 0.5f}) == (CameraMeteringRegion{10, 20, 11, 21, 1000}));
    g.activeArray = {10, 20, 10, 21, true};
    assert(!tapFocusRegion(g, {0.5f, 0.5f}));
    assert(!faceFocusRegion(g, face));
    assert(!faceFocusRegion(geometry(), FaceDetection{0.5f, 0.5f, 0, 0.1f, 80}));
    assert(!faceFocusRegion(geometry(), FaceDetection{0.5f, 0.5f, std::numeric_limits<float>::max(), 0.1f, 80}));
}

void modeAndManualFocus() {
    CameraFocusControls focus;
    auto state = controls();
    state.capabilities.manualFocusSupported = false;
    assert(!focus.requestMode(state, FocusControlMode::Manual, 1));
    assert(state.focusMode == FocusControlMode::Continuous && state.focusRequestId == 1);
    state.capabilities.tapAfSupported = false;
    assert(!focus.requestMode(state, FocusControlMode::LockedAuto, 2));
    assert(state.focusRequestId == 2);
    state.capabilities.manualFocusSupported = true;
    state.appliedFocusDistance = 4;
    assert(focus.requestMode(state, FocusControlMode::Manual, 3));
    assert(std::abs(state.requestedManualFocusNormalized - 0.6f) < 1e-6f);
    // AF off ends AF; a cancel would go out as a continuous-AF frame and refocus.
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle);
    assert(!focus.request(std::nullopt).afRegion && !state.tapAfActive);
    assert(focus.requestManualFocus(state, 2, 4));
    assert(state.requestedManualFocusNormalized == 1);
    assert(focus.requestManualFocus(state, -2, 5));
    assert(state.requestedManualFocusNormalized == 0);
    assert(!focus.requestManualFocus(state, std::numeric_limits<float>::quiet_NaN(), 6));
    assert(state.focusRequestId == 6 && state.requestedManualFocusNormalized == 0);
    assert(!focus.finishTrigger());
    // Scrubbing MF right after a tap: one cancel releases the scan's lens
    // position, then no more (each would be its own frame).
    state.focusMode = FocusControlMode::Continuous;
    const auto tap = focus.planTap(state, geometry(), {0.5f, 0.5f});
    focus.acceptTap(state, *tap, 100);
    assert(focus.finishTrigger());
    assert(focus.requestManualFocus(state, 0.2f, 7));
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Cancel);
    assert(focus.finishTrigger());
    for (float n : {0.3f, 0.4f}) {
        assert(focus.requestManualFocus(state, n, 8));
        assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle);
    }
}

void tapSequenceAndExpiry() {
    CameraFocusControls focus;
    auto state = controls();
    const auto first = focus.planTap(state, geometry(), {0.2f, 0.2f});
    assert(first && !first->cancelFirst);
    focus.acceptTap(state, *first, 100);
    assert(state.tapAfActive && focus.request(std::nullopt).trigger == CameraFocusTrigger::Start);
    assert(focus.request(std::nullopt).afRegion == first->region);
    assert(focus.tapHoldEndMs(state) == 4100);  // the FOCUS cell's countdown
    assert(!focus.expireTap(state, 4099));
    const auto retap = focus.planTap(state, geometry(), {0.8f, 0.8f});
    assert(retap && retap->cancelFirst);
    focus.cancelTrigger();
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Cancel);
    assert(focus.request(std::nullopt).afRegion == first->region);  // CANCEL retains old region until START commit.
    focus.acceptTap(state, *retap, 3000);
    assert(focus.request(std::nullopt).afRegion == retap->region);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Start);
    assert(focus.finishTrigger() && focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle);
    assert(focus.tapHoldEndMs(state) == 7000);
    assert(!focus.expireTap(state, 6999));
    assert(focus.expireTap(state, 7000));
    assert(focus.tapHoldEndMs(state) == 0);
    faceOptions().tapHoldMs = 0;  // "Until next tap"
    focus.acceptTap(state, *retap, 7100);
    assert(focus.tapHoldEndMs(state) == -1 && !focus.expireTap(state, 1000000));
    focus.clearTap(state);
    assert(focus.tapHoldEndMs(state) == 0);
    faceOptions().tapHoldMs = 4000;
    assert(!state.tapAfActive && !focus.request(std::nullopt).afRegion);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Cancel);
    assert(!focus.expireTap(state, 8000));
    const auto afterCancel = focus.planTap(state, geometry(), {0.5f, 0.5f});
    assert(afterCancel && afterCancel->cancelFirst);  // Pending CANCEL still needs an ordered new START.
    focus.reset(state);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle);
    assert(!focus.request(std::nullopt).afRegion && !focus.expireTap(state, 100000));
    state.capabilities.tapAfSupported = false;
    assert(!focus.planTap(state, geometry(), {0.5f, 0.5f}));
}

// X14U (Dec 28): a failed scan is tried once more over a larger area around the same point.
void failedScanWidensOnce() {
    CameraFocusControls focus;
    auto state = controls();
    assert(!focus.mayWiden(state) && !focus.widen(state, geometry()));
    focus.acceptTap(state, *focus.planTap(state, geometry(), {0.5f, 0.5f}), 100);
    assert(focus.finishTrigger() && focus.mayWiden(state));
    const auto epoch = state.focusEpoch;
    focus.cancelTrigger();
    assert(focus.widen(state, geometry()));
    assert(state.focusEpoch == epoch + 1 && !state.afState && state.tapAfActive && focus.widened());
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Start);
    assert(*focus.request(std::nullopt).afRegion == (CameraMeteringRegion{434, 867, 766, 1533, 1000}));
    assert(!focus.mayWiden(state) && !focus.widen(state, geometry()));  // once
    assert(!focus.expireTap(state, 4099) && focus.expireTap(state, 4100));  // the tap's hold time still counts from the tap
    focus.acceptTap(state, *focus.planTap(state, geometry(), {0.2f, 0.2f}), 5000);
    assert(focus.mayWiden(state) && !focus.widened());  // the next tap has its own second try
    state.capabilities.tapAfHoldsUntilNextTap = true;
    assert(!focus.mayWiden(state));
}

// X14U (Dec 28): Continuous AF off: after a tap, the half press (AF-L and back) or a retap the lens rests.
void singleFocusRests() {
    CameraFocusControls focus;
    auto state = controls();
    state.singleAf = true;
    // Nothing focused yet: continuous AF still runs, and AF-L and back is the plain way.
    focus.clearTap(state);
    assert(!state.focusRests);
    // A tap, its hold time over: rests, no cancel, the observation and a held distance stay.
    focus.acceptTap(state, *focus.planTap(state, geometry(), {0.5f, 0.5f}), 100);
    assert(focus.finishTrigger() && state.tapAfActive && !state.focusRests);
    state.afState = uint8_t(4);
    state.focusTriggerTimestampNs = 7;
    state.afLockHoldDiopters = 1.5f;
    const auto epoch = state.focusEpoch;
    assert(focus.expireTap(state, 4100));
    const auto rests = [&] {
        return !state.tapAfActive && state.focusRests && state.focusMode == FocusControlMode::Continuous &&
               state.focusEpoch == epoch && state.afState == uint8_t(4) && state.afLockHoldDiopters == 1.5f &&
               focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle && !focus.request(std::nullopt).afRegion;
    };
    assert(rests());
    // Locked in place and let go again: the lens is told nothing.
    assert(focus.requestMode(state, FocusControlMode::LockedAuto, 1));
    assert(state.tapAfActive && !state.focusRests && state.focusEpoch == epoch && state.afLockHoldDiopters == 1.5f);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle);
    assert(focus.requestMode(state, FocusControlMode::Continuous, 2) && rests());
    focus.clearTap(state);
    assert(rests());
    // A failed still keeps it.
    invalidateFocusKeepingAfLock(state);
    assert(state.focusRests && state.afLockHoldDiopters == 1.5f && state.afState == uint8_t(4));
    // The next half press scans anew (after an ordered cancel), and letting go before it ends lets the scan finish.
    assert(focus.requestMode(state, FocusControlMode::LockedAuto, 3));
    const auto next = focus.planTap(state, geometry(), {0.2f, 0.2f});
    assert(next && next->cancelFirst);
    focus.acceptTap(state, *next, 5000);
    assert(!state.afLockHoldDiopters && !state.focusRests);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Start);
    assert(focus.requestMode(state, FocusControlMode::Continuous, 4) && state.focusRests);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Start);
    focus.finishTrigger();
    // MF and back: continuous AF focuses once again.
    assert(focus.requestMode(state, FocusControlMode::Manual, 5) && !state.focusRests);
    assert(focus.requestMode(state, FocusControlMode::Continuous, 6) && !state.focusRests);
    // Faces don't steer; continuous AF back on (or Video) lets the lens go.
    focus.rest(state);
    state.faceDetectionEnabled = true;
    state.faceDetections = {FaceDetection{0.4f, 0.4f, 0.2f, 0.2f, 80}};
    const auto g = geometry();
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None && !focus.request(std::nullopt).afRegion);
    state.singleAf = false;
    focus.leaveRest(state);
    assert(!state.focusRests && focus.request(std::nullopt).trigger == CameraFocusTrigger::Cancel);
}

// X14U (Dec 29): locking a tap in place (the half press after a tap) tells the lens nothing, Continuous AF on or off.
void tapLockedInPlaceIsLeftAlone() {
    CameraFocusControls focus;
    auto state = controls();
    focus.acceptTap(state, *focus.planTap(state, geometry(), {0.5f, 0.5f}), 100);
    focus.finishTrigger();
    state.afState = uint8_t(4);
    state.focusTriggerTimestampNs = 7;
    const auto epoch = state.focusEpoch;
    assert(focus.requestMode(state, FocusControlMode::LockedAuto, 1));
    assert(state.focusEpoch == epoch && state.afState == uint8_t(4) && state.focusTriggerTimestampNs == 7);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle && focus.request(std::nullopt).afRegion);
    assert(!focus.expireTap(state, 1000000));
    // A failed still wipes the scan's record, not the lock.
    invalidateFocusKeepingAfLock(state);
    assert(state.afLockInPlace && state.afState == uint8_t(4) && !state.afLockHoldDiopters);
    // Let go: continuous AF again, and the lock is over.
    assert(focus.requestMode(state, FocusControlMode::Continuous, 2));
    assert(!state.tapAfActive && !state.afLockInPlace && !state.afState);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Cancel);
}

void lockedTapAndModeCleanup() {
    CameraFocusControls focus;
    auto state = controls();
    assert(focus.requestMode(state, FocusControlMode::LockedAuto, 1));
    // No tap scan ran: nothing to cancel before the first locked tap.
    auto locked = focus.planTap(state, geometry(), {0.5f, 0.5f});
    assert(locked && !locked->cancelFirst);
    focus.acceptTap(state, *locked, 100);
    assert(!focus.expireTap(state, 1000000));
    assert(focus.requestMode(state, FocusControlMode::Manual, 2));
    assert(!state.tapAfActive && !focus.request(std::nullopt).afRegion && !focus.expireTap(state, 1000000));
    // Leaving the live tap for MF cancels its scan once (the HAL holds its lens position until then).
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Cancel);
    assert(focus.finishTrigger());
    assert(focus.requestMode(state, FocusControlMode::Continuous, 3));
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle);
    // Leaving a live tap for AF-C cancels its scan.
    assert(focus.requestMode(state, FocusControlMode::LockedAuto, 4));
    focus.acceptTap(state, *focus.planTap(state, geometry(), {0.5f, 0.5f}), 100);
    assert(focus.requestMode(state, FocusControlMode::Continuous, 5));
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Cancel);
    focus.finishTrigger();
    const auto tap = focus.planTap(state, geometry(), {0.5f, 0.5f});
    focus.acceptTap(state, *tap, 100);
    focus.clearTap(state);
    assert(!state.tapAfActive && !focus.expireTap(state, 1000000));
}

void tapLeavesManualFocus() {
    CameraFocusControls focus;
    auto state = controls();
    assert(focus.requestManualFocus(state, 1.0f, 1));
    assert(state.focusMode == FocusControlMode::Manual);
    const auto tap = focus.planTap(state, geometry(), {0.3f, 0.6f});
    assert(tap);
    focus.acceptTap(state, *tap, 100);
    assert(state.focusMode == FocusControlMode::Continuous && state.tapAfActive);
    assert(focus.request(std::nullopt).afRegion == tap->region);
    assert(focus.expireTap(state, 4100) && !state.tapAfActive);
}

// vivo-gated routes: leaving a tap for MF or AF-C neither cancels AF nor drops
// the tap's region (either crashes the provider after a tap scan).
void heldTapRegionOutlivesTheTap() {
    CameraFocusControls focus;
    auto state = controls();
    state.capabilities.tapAfHoldsUntilNextTap = true;
    const auto tap = focus.planTap(state, geometry(), {0.3f, 0.6f});
    assert(tap);
    focus.acceptTap(state, *tap, 100);
    assert(focus.finishTrigger());
    assert(focus.requestManualFocus(state, 0.5f, 2));
    assert(state.focusMode == FocusControlMode::Manual && !state.tapAfActive);
    auto request = focus.request(std::nullopt);
    assert(request.trigger == CameraFocusTrigger::Idle && request.afRegion == tap->region);
    assert(focus.requestMode(state, FocusControlMode::Continuous, 3));
    request = focus.request(std::nullopt);
    assert(request.trigger == CameraFocusTrigger::Idle && request.afRegion == tap->region);
}

void faceHysteresisAndTapOwnership() {
    CameraFocusControls focus;
    auto state = controls();
    auto g = geometry();
    state.faceDetections = {FaceDetection{0.4f, 0.4f, 0.2f, 0.2f, 80}};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    assert(focus.request(std::nullopt).trigger == CameraFocusTrigger::Idle);  // Face tracking never starts a trigger.
    const auto initial = focus.request(std::nullopt).afRegion;
    state.faceDetections.front().x += 0.01f;
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None);
    assert(focus.request(std::nullopt).afRegion == initial);
    state.faceDetections.front().x += 0.03f;
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    state.faceDetections.clear();
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Cleared);
    assert(!focus.request(std::nullopt).afRegion);
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None);
    state.faceDetections = {FaceDetection{0.4f, 0.4f, 0.2f, 0.2f, 80}};
    const auto tap = focus.planTap(state, g, {0.2f, 0.2f});
    focus.acceptTap(state, *tap, 100);
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None);
    assert(focus.request(std::nullopt).afRegion == tap->region);
    focus.expireTap(state, 4100);
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    assert(focus.requestMode(state, FocusControlMode::Manual, 1));
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None);
    assert(!focus.request(std::nullopt).afRegion);
    focus.reset(state);
    state.focusMode = FocusControlMode::Continuous;
    assert(focus.steerFaces(state, nullptr, true) == FaceFocusChange::None);
    assert(focus.steerFaces(state, &g, false) == FaceFocusChange::None);
    state.capabilities.maxAfRegions = 0;
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None);
    // vivo-gated routes keep tap AF but never steer to faces (provider crash).
    state.capabilities.maxAfRegions = 1;
    state.capabilities.faceAfSteering = false;
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None);
    assert(!focus.request(std::nullopt).afRegion);
}

void eyeTargetAndFallback() {
    CameraFocusControls focus;
    auto state = controls();
    auto g = geometry();
    FaceDetection face{0.4f, 0.4f, 0.2f, 0.2f, 80};
    face.id = 7;
    face.eyes[0] = std::array<float, 2>{0.45f, 0.46f};
    face.eyes[1] = std::array<float, 2>{0.55f, 0.46f};
    state.faceDetections = {face};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    assert(state.faceDetections[0].afTarget && state.faceDetections[0].afEye == face.eyes[0]);
    const auto eyeRegion = *focus.afRegion();
    const auto faceRegion = *faceFocusRegion(g, face);
    assert(eyeRegion[2] - eyeRegion[0] < faceRegion[2] - faceRegion[0]);
    // Ranking changes do not switch identities.
    auto other = face;
    other.id = 8;
    other.score = 99;
    state.faceDetections = {other, face};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::None);
    assert(!state.faceDetections[0].afTarget && state.faceDetections[1].afTarget);
    // Eye movement must update even when the face rectangle stays still.
    state.faceDetections[1].eyes[0] = std::array<float, 2>{0.47f, 0.46f};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    state.faceDetections[1].eyes[0].reset();
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    assert(state.faceDetections[1].afEye == face.eyes[1]);
    state.faceDetections[1].eyes = {};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    assert(!state.faceDetections[1].afEye && state.faceDetections[1].afTarget);
    assert(focus.afRegion() == faceRegion);
    const auto tap = focus.planTap(state, g, {0.2f, 0.2f});
    focus.acceptTap(state, *tap, 100);
    focus.steerFaces(state, &g, true);
    assert(!state.faceDetections[1].afTarget && !state.faceDetections[1].afEye);
    assert(focus.afRegion() == tap->region);
}

void smallEyeMotionAndSwitch() {
    CameraFocusControls focus;
    auto state = controls();
    auto g = geometry();
    g.activeArray = g.preCorrectionActiveArray = {0, 0, 8000, 6000, true};
    FaceDetection face{.4f, .4f, .02f, .03f, 90};
    face.id = 1;
    face.eyes[0] = std::array<float, 2>{.405f, .41f};
    state.faceDetections = {face};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    state.faceDetections[0].eyes[0] = std::array<float, 2>{.409f, .41f};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    assert((*focus.afRegion())[2] >= 3272);
    // A nearby replacement eye must bypass motion hysteresis.
    state.faceDetections[0].eyes[0].reset();
    state.faceDetections[0].eyes[1] = std::array<float, 2>{.4091f, .41f};
    assert(focus.steerFaces(state, &g, true) == FaceFocusChange::Updated);
    assert(state.faceDetections[0].afEye == state.faceDetections[0].eyes[1]);
}

void spotMeteringOwnership() {
    CameraSpotMeteringControls spot;
    auto state = controls();
    auto g = geometry();
    assert(!spot.region(state, &g));
    assert(spot.requestTarget(state, true, {0.5f, 0.5f}));
    assert(*spot.region(state, &g) == (CameraMeteringRegion{538, 1075, 662, 1325, 1000}));
    assert(!spot.region(state, nullptr));
    state.capabilities.maxAeRegions = 0;
    assert(!spot.region(state, &g));
    state.capabilities.maxAeRegions = 1;
    state.exposureMode = ExposureControlMode::ShutterPriority;
    assert(!spot.region(state, &g));
    assert(!spot.requestTarget(state, true, {0, 0}));
    assert(spot.point().x == 0.5f);
    assert(spot.requestTarget(state, false, {std::numeric_limits<float>::quiet_NaN(), 0}));
    assert(!state.spotAeActive);
    state.exposureMode = ExposureControlMode::Auto;
    assert(!spot.requestTarget(state, true, {std::numeric_limits<float>::infinity(), 0}));
    assert(!state.spotAeActive);
    assert(spot.requestTarget(state, true, {-2, 2}));
    assert(spot.point().x == 0 && spot.point().y == 1);
}

// X14U: a session that starts for video runs at the video rate from its first request (videoMode follows later).
void videoCadenceFromTheStart() {
    auto state = controls();
    state.capabilities.aeTargetFpsRanges = {{15, 30}, {30, 30}};
    state.autoMinFps = 30;
    assert(!cameraTargetFpsRange(state, false));
    state.videoCadence = true;
    assert(cameraTargetFpsRange(state, false) == (std::array<int32_t, 2>{30, 30}));
    const auto first = cameraTargetFpsRange(state, false);
    state.videoMode = true;
    assert(cameraTargetFpsRange(state, false) == first);  // the first control tick changes nothing
    state.videoPreviewFps = 24;
    assert(!cameraTargetFpsRange(state, false));  // idle video at a fixed 24 killed the camera
}

void sharedRequestCadence() {
    auto state = controls();
    assert(cameraTargetFpsRange(state, false) == (std::array<int32_t, 2>{15, 30}));
    state.autoMinFps = 30;
    assert(!cameraTargetFpsRange(state, false));
    state.exposureMode = ExposureControlMode::ShutterPriority;
    assert(cameraTargetFpsRange(state, true) == (std::array<int32_t, 2>{5, 30}));
    state.autoMinFps = 15;
    assert(cameraTargetFpsRange(state, true) == (std::array<int32_t, 2>{15, 30}));
    auto request = CameraRequestProvenance::from(state, 1);
    assert(request.targetFpsMin == 15 && request.targetFpsMax == 30);  // Actual floor, not raw capability minimum.
    state.capabilities.priorityAeTargetFpsMax = 10;
    assert(cameraTargetFpsRange(state, true) == (std::array<int32_t, 2>{10, 10}));
    state.recordingFps = 24;
    assert(cameraTargetFpsRange(state, true) == (std::array<int32_t, 2>{24, 24}));
    request = CameraRequestProvenance::from(state, 2);
    assert(request.targetFpsMin == 24 && request.targetFpsMax == 24);
    CameraResultState results;
    rawrcam::metadata::FrameMetadataSnapshot frame;
    frame.exposureTimeNs = request.requestedExposureTimeNs;
    frame.sensitivity = request.requestedSensitivity;
    CameraControlResult result;
    result.targetFpsRange = cameraTargetFpsRange(state, true);
    const auto audit = results.observe(state, frame, result, &request, 2, false);
    assert(audit && !audit->fpsMismatch && !audit->fallbackToAuto);
    const auto oldMaxDuration = state.capabilities.maxFrameDurationNs;
    state.capabilities.maxFrameDurationNs = 0;
    assert(cameraBracketFrameDuration(state, 10000000) == 33333333);
    state.capabilities.frameRate = 24;
    assert(cameraBracketFrameDuration(state, 10000000) == 41666666);
    assert(cameraBracketFrameDuration(state, 100000000) == 100000000);
    state.capabilities.maxFrameDurationNs = 50000000;
    assert(cameraBracketFrameDuration(state, 100000000) == 50000000);
    state.capabilities.maxFrameDurationNs = oldMaxDuration;
    state.capabilities.frameRate = 30;
    assert(cameraTargetFpsRange(state, true) == (std::array<int32_t, 2>{30, 30}));
    request = CameraRequestProvenance::from(state, 3);
    assert(request.targetFpsMin == 30 && request.targetFpsMax == 30);
    state.capabilities.frameRate = 0;
    state.recordingFps = 0;
    state.exposureMode = ExposureControlMode::Manual;
    assert(!cameraTargetFpsRange(state, false));
    state.exposureMode = ExposureControlMode::Auto;
    state.capabilities.priorityAeTargetFpsMax = 0;
    assert(cameraTargetFpsRange(state, false) == (std::array<int32_t, 2>{15, 30}));
}

// X14U (Dec 29, user: "the focus box turns orange blinking from green" after a 50 MP photo): the photo's frames carry no
// AF state and the driver is INACTIVE after it. The lock stays; a new tap or a new scan still counts.
void lockSurvivesTheFullSizePhoto() {
    CameraFocusControls focus;
    auto state = controls();
    focus.acceptTap(state, *focus.planTap(state, geometry(), {0.5f, 0.5f}), 100);
    CameraResultState results;
    uint64_t ts = 1'000'000;
    const auto frame = [&](std::optional<uint8_t> afState, bool start = false) {
        auto request = CameraRequestProvenance::from(state, 1);
        request.focusTriggerStart = start;
        rawrcam::metadata::FrameMetadataSnapshot f;
        f.timestampNs = ts += 33'000'000;
        CameraControlResult r;
        r.afState = afState;
        if (afState) r.focusDistance = 2.76f, r.lensState = 0, r.afMode = 1;
        results.observe(state, f, r, &request, 2, false);
    };
    frame(uint8_t(0), true);
    assert(state.afState == uint8_t(0) && !focusLockFinal(state));  // no scan has ended yet
    frame(uint8_t(3));
    frame(uint8_t(4));
    assert(focusLockFinal(state));
    frame(std::nullopt);  // the photo's own frame
    assert(state.afState == uint8_t(4));
    frame(uint8_t(0));  // the viewfinder after it
    assert(state.afState == uint8_t(4) && state.appliedFocusDistance == 2.76f);
    frame(uint8_t(3));  // the driver scans after all: shown
    assert(state.afState == uint8_t(3) && !focusLockFinal(state));
    frame(uint8_t(5));
    frame(uint8_t(0));
    assert(state.afState == uint8_t(5));  // a failed one stays failed
    focus.clearTap(state);
    assert(!state.afState && !focusLockFinal(state));
    frame(uint8_t(0));
    assert(state.afState == uint8_t(0));  // continuous AF: as reported
}

int main() {
    regionGeometry();
    modeAndManualFocus();
    tapLeavesManualFocus();
    heldTapRegionOutlivesTheTap();
    tapSequenceAndExpiry();
    failedScanWidensOnce();
    singleFocusRests();
    tapLockedInPlaceIsLeftAlone();
    lockedTapAndModeCleanup();
    lockSurvivesTheFullSizePhoto();
    faceHysteresisAndTapOwnership();
    eyeTargetAndFallback();
    smallEyeMotionAndSwitch();
    spotMeteringOwnership();
    sharedRequestCadence();
    videoCadenceFromTheStart();
    std::cout << "CAMERA_FOCUS_CONTROLS_PASS\n";
}
