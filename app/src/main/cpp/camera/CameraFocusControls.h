#pragma once

#include "camera/CameraMeteringRegions.h"
#include "camera/TapFocusPolicy.h"

namespace rawrcam::camera {

enum class CameraFocusTrigger { Idle, Start, Cancel };
struct CameraMeteringRequest {
    std::optional<CameraMeteringRegion> afRegion;
    std::optional<CameraMeteringRegion> aeRegion;
    CameraFocusTrigger trigger = CameraFocusTrigger::Idle;
};
struct CameraTapFocusPlan {
    CameraMeteringRegion region;
    bool cancelFirst;
    SensorPoint point{};
};
enum class FaceFocusChange { None, Updated, Cleared };

// Native focus intent, region ownership and trigger/dwell policy. Caller holds
// the controller mutex and applies/submits requests; this owner has no NDK handles.
class CameraFocusControls {
   public:
    void reset(CameraControlState& state);
    bool requestMode(CameraControlState& state, FocusControlMode mode, uint64_t requestId);
    bool requestManualFocus(CameraControlState& state, float normalized, uint64_t requestId);
    std::optional<CameraTapFocusPlan> planTap(const CameraControlState& state, const metadata::SensorGeometry& geometry,
                                              SensorPoint point) const;
    void acceptTap(CameraControlState& state, const CameraTapFocusPlan& plan, int64_t nowMs);
    void cancelTrigger() { trigger_ = CameraFocusTrigger::Cancel; }
    // X14U (Dec 28, user: distant low-contrast scenes at dusk on the 3.2x): a tap whose scan failed scans once more over
    // a larger area around the same point. mayWiden first (then cancelTrigger, submitted), then widen.
    bool mayWiden(const CameraControlState& state) const {
        return state.tapAfActive && !widened_ && region_ && !state.capabilities.tapAfHoldsUntilNextTap;
    }
    bool widen(CameraControlState& state, const metadata::SensorGeometry& geometry);
    bool widened() const { return widened_; }
    // Ends a tap; an AF cancel goes out only if a tap scan may be in play.
    void clearTap(CameraControlState& state, bool cancelScan = true);
    bool expireTap(CameraControlState& state, int64_t nowMs);
    // X14U (Dec 28), Continuous AF off: the lens stays where it is. No AF cancel (that runs continuous AF for a frame).
    void rest(CameraControlState& state);
    // Continuous AF has the lens again (switched on, or Video).
    void leaveRest(CameraControlState& state);
    bool finishTrigger();
    // X14U (user, Dec 29): how long the tap in play still holds focus, for the FOCUS cell's countdown: the end in
    // acceptTap's clock, -1 = until the next tap, 0 = nothing is held.
    int64_t tapHoldEndMs(const CameraControlState& state) const {
        if (!state.tapAfActive || state.focusMode != FocusControlMode::Continuous) return 0;
        return tapPolicy_.deadline().value_or(-1);
    }
    FaceFocusChange steerFaces(CameraControlState& state, const metadata::SensorGeometry* geometry,
                               bool requestReady);
    CameraMeteringRequest request(std::optional<CameraMeteringRegion> aeRegion) const {
        return {region_, aeRegion, trigger_};
    }
    // The current tap or face autofocus area (sensor coordinates), if any.
    const std::optional<CameraMeteringRegion>& afRegion() const { return region_; }
    /** The AF region is a face's (continuous AF steered to it), not a tap's. */
    bool steeringFaces() const { return faceSteering_; }

   private:
    TapFocusPolicy tapPolicy_;
    std::optional<CameraMeteringRegion> region_;
    CameraFocusTrigger trigger_ = CameraFocusTrigger::Idle;
    bool faceSteering_ = false;
    SensorPoint tapPoint_{};
    bool widened_ = false;
    FaceDetection lastFace_;
    size_t selectedEye_ = 0;
};

}  // namespace rawrcam::camera
