#pragma once

#include <optional>

#include "camera/CameraControlTypes.h"
#include "metadata/FrameMetadataSnapshot.h"

namespace rawrcam::camera {

struct WhiteBalanceEstimate {
    int32_t temperatureK;
    int32_t tint;
    bool calibrated;
};

// Gesture axes are explicit: native requested values can lag the UI readout.
enum WhiteBalanceEditedAxis : int32_t { WbSeedBoth = 0, WbTemperature = 1, WbTint = 2, WbBoth = 3 };

// Pure camera policy. Caller owns locking and Camera2 submission. Estimation runs
// on entry or snapshot publication, never on the CaptureResult callback.
std::optional<WhiteBalanceEstimate> estimateWhiteBalance(const CameraControlState& state);
void observeWhiteBalanceResult(CameraControlState& state, const metadata::FrameMetadataSnapshot& frame);
void publishWhiteBalanceEstimate(CameraControlState& snapshot);
bool requestWhiteBalanceMode(CameraControlState& state, WhiteBalanceControlMode mode, int64_t requestId);
bool requestWhiteBalanceTempTint(CameraControlState& state, int32_t temperatureK, int32_t tint, int32_t editedAxes,
                                 int64_t requestId);
bool requestWhiteBalanceLocked(CameraControlState& state, int32_t temperatureK, int32_t tint, int64_t requestId);
// The gains (RGGB, each 1..4) a manual white balance asks the camera for. Ed's #211: through the device calibration, the
// inverse of the readout's estimate, so a temperature and tint are the same white on every lens and in every session,
// whatever auto white balance said before. Relative to auto's last gains without a calibration, and for a lock that
// holds a running auto white balance (exactly the picture shown).
std::array<float, 4> manualWhiteBalanceGains(const CameraControlState& state);

// X14U (Dec 25, user): a green-magenta / amber-blue shift on top of auto white balance and its presets. One value for
// the process, so it outlives camera restarts. [held]: a manual lock taken from the running auto white balance (a
// bracket, Pano, a timed run, a locked recording) keeps the shift; a white balance set by hand doesn't have it.
void setWhiteBalanceShift(int32_t mg, int32_t ab, bool held);
// Moves an accepted frame's gains and neutral by the shift; everything drawn or saved from the frame follows. Call
// after observeWhiteBalanceResult and after the colour kept for later stills: the 50 MP carry, the manual entry and
// the auto estimate need the camera's own reading, or the shift would count twice. True when it changed the frame.
bool applyWhiteBalanceShift(const CameraControlState& state, metadata::FrameMetadataSnapshot& frame);

}  // namespace rawrcam::camera
