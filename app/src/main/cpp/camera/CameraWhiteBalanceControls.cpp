#include "camera/CameraWhiteBalanceControls.h"

#include <algorithm>
#include <atomic>
#include <cmath>

#include "camera/ShotHandover.h"
#include "camera/WhiteBalanceMath.h"
#include "color/WbDisplayEstimate.h"

namespace rawrcam::camera {
namespace {

std::atomic<int32_t> gShiftMg{0};
std::atomic<int32_t> gShiftAb{0};
std::atomic<bool> gShiftHeld{false};

bool validGains(const CameraControlState& state) {
    return state.hasLastHalAwbGains && std::all_of(state.lastHalAwbGains.begin(), state.lastHalAwbGains.end(),
                                                   [](float value) { return std::isfinite(value); });
}

std::optional<WhiteBalanceEstimate> captureEntry(CameraControlState& state) {
    state.hasManualWhiteBalanceEntryGains = false;
    if (!validGains(state)) return std::nullopt;
    const auto estimate = estimateWhiteBalance(state);
    if (!estimate) return std::nullopt;
    state.manualWhiteBalanceEntryGains = state.lastHalAwbGains;
    state.hasManualWhiteBalanceEntryGains = true;
    state.manualWhiteBalanceEntryTempK = estimate->temperatureK;
    state.manualWhiteBalanceEntryTint = estimate->tint;
    return estimate;
}

}  // namespace

std::optional<WhiteBalanceEstimate> estimateWhiteBalance(const CameraControlState& state) {
    if (state.hasLastHalNeutral) {
        if (const auto estimate =
                color::estimateWbDisplayTempTint(state.lastHalNeutral, state.capabilities.wbDisplayCalibration)) {
            return WhiteBalanceEstimate{(*estimate)[0], (*estimate)[1], true};
        }
    }
    if (!validGains(state)) return std::nullopt;
    const auto& gains = state.lastHalAwbGains;
    const auto estimate = whiteBalanceTempTintForGains(gains[0], 0.5f * (gains[1] + gains[2]), gains[3]);
    return WhiteBalanceEstimate{estimate[0], estimate[1], false};
}

void observeWhiteBalanceResult(CameraControlState& state, const metadata::FrameMetadataSnapshot& frame) {
    // Seed the manual-gains color transform from live HAL results so
    // AUTO->MANUAL keeps the current rendering and only moves white.
    // Frozen while in manual: the result then echoes our own
    // TRANSFORM_MATRIX seed, and re-seeding from it would feed the
    // manual rendering back into the baseline and drift.
    const bool inManualWb = state.whiteBalanceMode == WhiteBalanceControlMode::ManualTempTint;
    // X14U 50 MP shot: what this frame was developed with, for carrying into the shot's session.
    {
        const auto& g = frame.colorCorrectionGainsRggb;
        if (frame.colorCorrectionTransform.valid && g[0] > 0.0f && g[1] > 0.0f && g[2] > 0.0f && g[3] > 0.0f &&
            std::isfinite(g[0]) && std::isfinite(g[1]) && std::isfinite(g[2]) && std::isfinite(g[3]))
            shotHandover().noteApplied(g, frame.colorCorrectionTransform.rowMajor);
    }
    // A session that starts in manual has no seed (a new camera, e.g. back from a 50 MP shot): its requests fall
    // back to auto until one arrives, so these frames are the HAL's own and may seed it once.
    if ((!inManualWb || !state.hasManualWhiteBalanceTransformSeed) && frame.colorCorrectionTransform.valid) {
        state.manualWhiteBalanceTransformSeed = frame.colorCorrectionTransform.rowMajor;
        state.hasManualWhiteBalanceTransformSeed = true;
    }
    // Seed AUTO->MANUAL temp/tint from live HAL AWB gains. Cheap 4-float
    // copy per frame only; inversion runs once on manual entry, never
    // here. Skip while in manual so our own echoed gains don't overwrite
    // the auto seed. frame.awbMode==0 means AWB OFF (manual).
    // X14U 3x 50 MP: the camera's AWB doesn't run, every frame carries the 12 MP view's gains (AWB off). Those
    // stand in for auto: without them a manual white balance entered there had no baseline and used the generic
    // Kelvin gains (strong green, Nov 27 171839). Only frames that echo the carried gains count, never a manual echo.
    const bool carriedEcho = [&] {
        if (inManualWb || frame.awbMode != 0 || !shotHandover().companionCarry()) return false;
        const auto carried = shotHandover().carried();
        if (!carried) return false;
        for (size_t i = 0; i < 4; ++i) {
            const float want = carried->gains[i];
            const float got = frame.colorCorrectionGainsRggb[i];
            if (!(want > 0.0f) || !std::isfinite(got) || std::fabs(got - want) > 0.02f * want) return false;
        }
        return true;
    }();
    if (!inManualWb && (frame.awbMode != 0 || carriedEcho)) {
        const auto& g = frame.colorCorrectionGainsRggb;
        if (g[0] > 0.0f && g[1] > 0.0f && g[2] > 0.0f && g[3] > 0.0f && std::isfinite(g[0]) &&
            std::isfinite(g[1]) && std::isfinite(g[2]) && std::isfinite(g[3])) {
            state.lastHalAwbGains = g;
            state.hasLastHalAwbGains = true;
        }
        // Neutral for the calibrated display estimate (CCT through the
        // device calibration). Same freeze-in-manual policy as the
        // gains: our own echoed rendering must not overwrite the seed.
        if (frame.hasNeutralColorPoint) {
            const auto& n = frame.neutralColorPoint;
            if (n[0] > 0.0f && n[1] > 0.0f && n[2] > 0.0f && std::isfinite(n[0]) &&
                std::isfinite(n[1]) && std::isfinite(n[2])) {
                state.lastHalNeutral = n;
                state.hasLastHalNeutral = true;
            }
        }
    }
}

void publishWhiteBalanceEstimate(CameraControlState& snapshot) {
    const auto estimate = estimateWhiteBalance(snapshot);
    snapshot.hasAutoWbEstimate = estimate.has_value();
    snapshot.autoWbEstimateCalibrated = estimate && estimate->calibrated;
    snapshot.autoWbTemperatureK = estimate ? estimate->temperatureK : 5200;
    snapshot.autoWbTint = estimate ? estimate->tint : 0;
}

bool requestWhiteBalanceMode(CameraControlState& state, WhiteBalanceControlMode mode, int64_t requestId) {
    state.whiteBalanceRequestId = std::max(state.whiteBalanceRequestId, requestId);
    if (mode == WhiteBalanceControlMode::ManualTempTint) {
        if (!state.capabilities.manualGainsSupported) return false;
        if (state.whiteBalanceMode != mode) {
            if (const auto estimate = captureEntry(state)) {
                state.requestedWhiteBalanceTemperatureK = estimate->temperatureK;
                state.requestedWhiteBalanceTint = estimate->tint;
            }
        }
    } else if (mode != WhiteBalanceControlMode::Auto) {
        const auto& modes = state.capabilities.supportedAwbModes;
        if (std::find(modes.begin(), modes.end(), static_cast<uint8_t>(mode)) == modes.end()) return false;
    }
    state.whiteBalanceMode = mode;
    return true;
}

bool requestWhiteBalanceTempTint(CameraControlState& state, int32_t temperatureK, int32_t tint, int32_t editedAxes,
                                 int64_t requestId) {
    state.whiteBalanceRequestId = std::max(state.whiteBalanceRequestId, requestId);
    if (!state.capabilities.manualGainsSupported || editedAxes < WbSeedBoth || editedAxes > WbBoth) return false;
    auto requestedTemp = std::clamp(temperatureK, 2000, 10000);
    auto requestedTint = std::clamp(tint, -50, 50);
    if (state.whiteBalanceMode != WhiteBalanceControlMode::ManualTempTint) {
        if (const auto estimate = captureEntry(state)) {
            if (!(editedAxes & WbTemperature)) requestedTemp = estimate->temperatureK;
            if (!(editedAxes & WbTint)) requestedTint = estimate->tint;
        }
    }
    state.requestedWhiteBalanceTemperatureK = requestedTemp;
    state.requestedWhiteBalanceTint = requestedTint;
    state.whiteBalanceMode = WhiteBalanceControlMode::ManualTempTint;
    return true;
}

bool requestWhiteBalanceLocked(CameraControlState& state, int32_t temperatureK, int32_t tint, int64_t requestId) {
    state.whiteBalanceRequestId = std::max(state.whiteBalanceRequestId, requestId);
    if (!state.capabilities.manualGainsSupported) return false;
    const auto requestedTemp = std::clamp(temperatureK, 2000, 10000);
    const auto requestedTint = std::clamp(tint, -50, 50);
    state.requestedWhiteBalanceTemperatureK = requestedTemp;
    state.requestedWhiteBalanceTint = requestedTint;
    if (!captureEntry(state)) {
        state.manualWhiteBalanceEntryGains = whiteBalanceGainsForTempTint(requestedTemp, requestedTint);
        state.manualWhiteBalanceEntryTempK = requestedTemp;
        state.manualWhiteBalanceEntryTint = requestedTint;
        state.hasManualWhiteBalanceEntryGains = true;
    }
    state.whiteBalanceMode = WhiteBalanceControlMode::ManualTempTint;
    return true;
}

std::array<float, 4> manualWhiteBalanceGains(const CameraControlState& state) {
    const auto clampGain = [](float value) { return std::clamp(value, 1.0f, 4.0f); };
    if (!gShiftHeld.load(std::memory_order_relaxed)) {
        if (const auto neutral = color::cameraNeutralForWbTempTint(state.requestedWhiteBalanceTemperatureK,
                                                                  state.requestedWhiteBalanceTint,
                                                                  state.capabilities.wbDisplayCalibration)) {
            return {clampGain(1.0f / (*neutral)[0]), 1.0f, 1.0f, clampGain(1.0f / (*neutral)[2])};
        }
    }
    const std::array<float, 4> fwdNew =
        whiteBalanceGainsForTempTint(state.requestedWhiteBalanceTemperatureK, state.requestedWhiteBalanceTint);
    if (!state.hasManualWhiteBalanceEntryGains) return fwdNew;
    const std::array<float, 4> fwdEntry =
        whiteBalanceGainsForTempTint(state.manualWhiteBalanceEntryTempK, state.manualWhiteBalanceEntryTint);
    const float entryR = state.manualWhiteBalanceEntryGains[0];
    const float entryG = 0.5f * (state.manualWhiteBalanceEntryGains[1] + state.manualWhiteBalanceEntryGains[2]);
    const float entryB = state.manualWhiteBalanceEntryGains[3];
    if (!(fwdEntry[0] > 1.0e-6f && fwdEntry[1] > 1.0e-6f && fwdEntry[3] > 1.0e-6f && std::isfinite(entryR) &&
          std::isfinite(entryG) && std::isfinite(entryB))) {
        return fwdNew;
    }
    const float g = clampGain(entryG * fwdNew[1] / fwdEntry[1]);
    return {clampGain(entryR * fwdNew[0] / fwdEntry[0]), g, g, clampGain(entryB * fwdNew[3] / fwdEntry[3])};
}

void setWhiteBalanceShift(int32_t mg, int32_t ab, bool held) {
    gShiftMg.store(std::clamp(mg, -50, 50), std::memory_order_relaxed);
    gShiftAb.store(std::clamp(ab, -50, 50), std::memory_order_relaxed);
    gShiftHeld.store(held, std::memory_order_relaxed);
}

bool applyWhiteBalanceShift(const CameraControlState& state, metadata::FrameMetadataSnapshot& frame) {
    const int32_t mg = gShiftMg.load(std::memory_order_relaxed);
    const int32_t ab = gShiftAb.load(std::memory_order_relaxed);
    if (mg == 0 && ab == 0) return false;
    // By the frame, not only by the mode: frames asked for before a switch still arrive after it. AWB off is a manual
    // white balance (no shift), a held lock, or a 50 MP session running on the 12 MP view's carried gains.
    if (frame.awbMode == 0 && !gShiftHeld.load(std::memory_order_relaxed)) {
        if (state.whiteBalanceMode == WhiteBalanceControlMode::ManualTempTint || !shotHandover().carried()) return false;
    }
    auto gains = frame.colorCorrectionGainsRggb;
    for (const float g : gains)
        if (!(g > 0.0f) || !std::isfinite(g)) return false;
    const auto factor = whiteBalanceShiftFactors(mg, ab);
    gains[0] *= factor[0];
    gains[3] *= factor[2];
    // No gain under 1, as in manual: a clipped highlight would take a colour.
    const float lowest = *std::min_element(gains.begin(), gains.end());
    const float lift = lowest < 1.0f ? 1.0f / lowest : 1.0f;
    for (auto& g : gains) g *= lift;
    frame.colorCorrectionGainsRggb = gains;
    if (frame.hasNeutralColorPoint) {
        for (size_t i = 0; i < 3; ++i) frame.neutralColorPoint[i] /= factor[i] * lift;
    }
    return true;
}

}  // namespace rawrcam::camera
