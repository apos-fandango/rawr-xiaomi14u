#include <cassert>
#include <cmath>
#include <iostream>
#include <limits>
#include <string>

#include "camera/CameraControlSerialization.h"
#include "camera/CameraWhiteBalanceControls.h"
#include "camera/ShotHandover.h"
#include "camera/WhiteBalanceMath.h"
#include "color/WbDisplayEstimate.h"

using namespace rawrcam::camera;

CameraControlState autoState() {
    CameraControlState state;
    state.capabilities.manualGainsSupported = true;
    state.capabilities.supportedAwbModes = {1, 5};
    state.lastHalAwbGains = whiteBalanceGainsForTempTint(3200, 10);
    state.hasLastHalAwbGains = true;
    return state;
}

void gainMath() {
    for (const auto point : {std::array<int32_t, 2>{5600, 0}, {3200, 10}, {4200, -5}}) {
        const auto gains = whiteBalanceGainsForTempTint(point[0], point[1]);
        const auto inverse = whiteBalanceTempTintForGains(gains[0], gains[1], gains[3]);
        const auto roundTrip = whiteBalanceGainsForTempTint(inverse[0], inverse[1]);
        for (size_t i = 0; i < gains.size(); ++i) assert(std::abs(gains[i] - roundTrip[i]) < 0.02f);
    }
    for (int temperature : {2000, 3200, 5600, 10000}) {
        const auto positive = whiteBalanceGainsForTempTint(temperature, 50);
        const auto negative = whiteBalanceGainsForTempTint(temperature, -50);
        float shift = 0;
        for (size_t i = 0; i < positive.size(); ++i) {
            assert(positive[i] >= 1 && positive[i] <= 4);
            assert(negative[i] >= 1 && negative[i] <= 4);
            shift += std::abs(positive[i] - negative[i]);
        }
        assert(shift > 0.2f);
    }
    assert(whiteBalanceGainsForTempTint(20000, -100) == whiteBalanceGainsForTempTint(10000, -50));
    const auto exotic = whiteBalanceTempTintForGains(3.5f, 3.5f, 3.5f);
    assert(exotic[0] >= 2000 && exotic[0] <= 10000 && exotic[1] >= -50 && exotic[1] <= 50);
}

void entryPolicy() {
    auto state = autoState();
    const auto estimate = estimateWhiteBalance(state);
    assert(estimate && !estimate->calibrated);
    const auto gains = state.lastHalAwbGains;
    assert(requestWhiteBalanceMode(state, WhiteBalanceControlMode::ManualTempTint, 1));
    assert(state.requestedWhiteBalanceTemperatureK == estimate->temperatureK);
    assert(state.requestedWhiteBalanceTint == estimate->tint);
    assert(state.hasManualWhiteBalanceEntryGains && state.manualWhiteBalanceEntryGains == gains);
    assert(state.whiteBalanceRequestId == 1);
    const auto baseline = state.manualWhiteBalanceEntryGains;
    state.lastHalAwbGains = whiteBalanceGainsForTempTint(5600, 0);
    assert(requestWhiteBalanceTempTint(state, 4000, -12, WbBoth, 2));
    assert(state.manualWhiteBalanceEntryGains == baseline);  // manual drags never reseed
    assert(state.requestedWhiteBalanceTemperatureK == 4000 && state.requestedWhiteBalanceTint == -12);

    state = autoState();
    // Native request values need not equal the displayed AUTO values. Explicit
    // axes ensure a temp gesture cannot accidentally claim the untouched tint.
    state.requestedWhiteBalanceTint = -40;
    assert(requestWhiteBalanceTempTint(state, 4000, 2, WbTemperature, 3));
    assert(state.requestedWhiteBalanceTemperatureK == 4000 && state.requestedWhiteBalanceTint == estimate->tint);
    state = autoState();
    assert(requestWhiteBalanceTempTint(state, 5200, -12, WbTint, 4));
    assert(state.requestedWhiteBalanceTemperatureK == estimate->temperatureK && state.requestedWhiteBalanceTint == -12);
    state = autoState();
    assert(requestWhiteBalanceTempTint(state, 5200, 0, WbSeedBoth, 5));
    assert(state.requestedWhiteBalanceTemperatureK == estimate->temperatureK &&
           state.requestedWhiteBalanceTint == estimate->tint);

    state = autoState();
    assert(requestWhiteBalanceLocked(state, 5475, 3, 6));
    assert(state.requestedWhiteBalanceTemperatureK == 5475 && state.requestedWhiteBalanceTint == 3);
    assert(state.manualWhiteBalanceEntryGains == gains);
    assert(state.manualWhiteBalanceEntryTempK == estimate->temperatureK);
}

void missingAndRejected() {
    CameraControlState state;
    state.capabilities.manualGainsSupported = true;
    assert(!estimateWhiteBalance(state));
    assert(requestWhiteBalanceTempTint(state, 20000, -100, WbBoth, 1));
    assert(state.requestedWhiteBalanceTemperatureK == 10000 && state.requestedWhiteBalanceTint == -50);
    assert(!state.hasManualWhiteBalanceEntryGains);
    assert(requestWhiteBalanceLocked(state, 4200, -5, 2));
    assert(state.manualWhiteBalanceEntryGains == whiteBalanceGainsForTempTint(4200, -5));
    assert(state.manualWhiteBalanceEntryTempK == 4200 && state.manualWhiteBalanceEntryTint == -5);
    state = autoState();
    state.lastHalAwbGains[2] = std::numeric_limits<float>::quiet_NaN();
    assert(!estimateWhiteBalance(state));
    state = autoState();
    state.capabilities.manualGainsSupported = false;
    assert(!requestWhiteBalanceMode(state, WhiteBalanceControlMode::ManualTempTint, 10));
    assert(!requestWhiteBalanceTempTint(state, 4200, 2, WbBoth, 11));
    assert(!requestWhiteBalanceLocked(state, 4200, 2, 12));
    assert(!requestWhiteBalanceMode(state, WhiteBalanceControlMode::Shade, 13));
    assert(state.whiteBalanceMode == WhiteBalanceControlMode::Auto && state.whiteBalanceRequestId == 13);
    assert(requestWhiteBalanceMode(state, WhiteBalanceControlMode::Daylight, 14));
    assert(state.whiteBalanceRequestId == 14);
    state.capabilities.manualGainsSupported = true;
    assert(!requestWhiteBalanceTempTint(state, 4200, 2, 4, 15));
    assert(state.whiteBalanceMode == WhiteBalanceControlMode::Daylight && state.whiteBalanceRequestId == 15);
}

void calibratedEstimate() {
    auto state = autoState();
    auto& calibration = state.capabilities.wbDisplayCalibration;
    calibration.referenceIlluminant1 = 17;  // standard A
    calibration.referenceIlluminant2 = 21;  // D65
    for (auto* matrix :
         {&calibration.colorTransform1, &calibration.colorTransform2, &calibration.calibrationTransform1,
          &calibration.calibrationTransform2, &calibration.forwardMatrix1, &calibration.forwardMatrix2}) {
        matrix->valid = true;
        matrix->rowMajor = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    }
    state.hasLastHalNeutral = true;
    state.lastHalNeutral = {0.95f, 1, 1.09f};
    const auto calibrated = rawrcam::color::estimateWbDisplayTempTint(state.lastHalNeutral, calibration);
    assert(calibrated);
    const auto estimate = estimateWhiteBalance(state);
    assert(estimate && estimate->calibrated);
    assert(estimate->temperatureK == (*calibrated)[0] && estimate->tint == (*calibrated)[1]);
    publishWhiteBalanceEstimate(state);
    assert(state.hasAutoWbEstimate && state.autoWbEstimateCalibrated);
    assert(requestWhiteBalanceMode(state, WhiteBalanceControlMode::ManualTempTint, 1));
    assert(state.manualWhiteBalanceEntryTempK == state.autoWbTemperatureK);
    assert(state.manualWhiteBalanceEntryTint == state.autoWbTint);
    state.capabilities.wbDisplayCalibration = {};  // incomplete context falls back
    publishWhiteBalanceEstimate(state);
    assert(state.hasAutoWbEstimate && !state.autoWbEstimateCalibrated);
    state.hasLastHalAwbGains = false;
    publishWhiteBalanceEstimate(state);
    assert(!state.hasAutoWbEstimate && !state.autoWbEstimateCalibrated);
}

// Dec 30: Astro's 4200 K came out strongly green under warm lamps (1.39 / 1.74): it hung on what auto white balance said
// when Astro was opened. The matrices are the 14 Ultra's 1x (its DNG's ColorMatrix1/2 and ForwardMatrix1/2).
void kelvinIsTheSameWhiteEverywhere() {
    auto state = autoState();
    auto& c = state.capabilities.wbDisplayCalibration;
    c.referenceIlluminant1 = 17;
    c.referenceIlluminant2 = 21;
    c.colorTransform1.rowMajor = {1.1745f, -.5346f, -.0112f, -.5196f, 1.5383f, .3716f, -.0659f, .1693f, .7863f};
    c.colorTransform2.rowMajor = {.7323f, -.2462f, -.0637f, -.4052f, 1.1793f, .2617f, -.0486f, .134f, .6028f};
    c.calibrationTransform1.rowMajor = c.calibrationTransform2.rowMajor = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    c.forwardMatrix1.rowMajor = {.6587f, .1256f, .18f, .2625f, .6828f, .0547f, .0001f, .0432f, .7817f};
    c.forwardMatrix2.rowMajor = {.6312f, .1483f, .1848f, .2772f, .667f, .0557f, .0001f, .0088f, .8162f};
    for (auto* m : {&c.colorTransform1, &c.colorTransform2, &c.calibrationTransform1, &c.calibrationTransform2,
                    &c.forwardMatrix1, &c.forwardMatrix2})
        m->valid = true;
    state.hasLastHalNeutral = true;
    const auto autoOf = [&](int32_t kelvin, int32_t tint) {
        const auto n = *rawrcam::color::cameraNeutralForWbTempTint(kelvin, tint, c);
        state.whiteBalanceMode = WhiteBalanceControlMode::Auto;
        state.lastHalNeutral = n;
        state.lastHalAwbGains = {1 / n[0], 1, 1, 1 / n[2]};
    };
    setWhiteBalanceShift(0, 0, false);
    for (const auto before : {std::array<int32_t, 2>{2600, 14}, {2800, 0}, {4000, 0}, {5000, 20}}) {
        autoOf(before[0], before[1]);
        // Entering at auto's own reading keeps the picture.
        assert(requestWhiteBalanceMode(state, WhiteBalanceControlMode::ManualTempTint, 1));
        const auto kept = manualWhiteBalanceGains(state);
        for (size_t i = 0; i < 4; ++i) assert(std::abs(kept[i] / state.lastHalAwbGains[i] - 1.0f) < 0.01f);
        // Astro's Dark sky is the same white after any of them.
        autoOf(before[0], before[1]);
        assert(requestWhiteBalanceLocked(state, 4200, 0, 2));
        const auto sky = manualWhiteBalanceGains(state);
        std::cout << "4200 K after " << before[0] << "/" << before[1] << ": " << sky[0] << " " << sky[3] << "\n";
        assert(std::abs(sky[0] - 2.08f) < 0.04f && sky[1] == 1.0f && std::abs(sky[3] - 1.93f) < 0.04f);
    }
    // A lock that holds the running auto white balance keeps its very gains, also where the readout stops (tint 50).
    autoOf(4000, 0);
    state.lastHalAwbGains = {1.5f, 1, 1, 1.4f};
    state.lastHalNeutral = {1 / 1.5f, 1, 1 / 1.4f};
    const auto reading = estimateWhiteBalance(state);
    setWhiteBalanceShift(0, 0, true);
    assert(requestWhiteBalanceLocked(state, reading->temperatureK, reading->tint, 3));
    const auto held = manualWhiteBalanceGains(state);
    for (size_t i = 0; i < 4; ++i) assert(std::abs(held[i] - state.lastHalAwbGains[i]) < 1e-4f);
    setWhiteBalanceShift(0, 0, false);
    // No calibration: relative to auto, as before.
    c = {};
    state.whiteBalanceMode = WhiteBalanceControlMode::Auto;
    assert(requestWhiteBalanceMode(state, WhiteBalanceControlMode::ManualTempTint, 4));
    const auto relative = manualWhiteBalanceGains(state);
    for (size_t i = 0; i < 4; ++i) assert(std::abs(relative[i] - state.lastHalAwbGains[i]) < 1e-4f);
}

void autoShift() {
    // Dec 25: the MG scale is the tint's; amber raises red and lowers blue; green stays.
    const auto magenta = whiteBalanceShiftFactors(50, 0);
    assert(std::abs(magenta[0] - std::sqrt(2.0f)) < 1e-4f && magenta[1] == 1.0f && magenta[0] == magenta[2]);
    const auto amber = whiteBalanceShiftFactors(0, 30);
    assert(amber[0] > 1.0f && amber[2] < 1.0f && std::abs(amber[0] * amber[2] - 1.0f) < 1e-4f);
    assert(whiteBalanceShiftFactors(-90, 90) == whiteBalanceShiftFactors(-50, 50));

    rawrcam::metadata::FrameMetadataSnapshot frame;
    frame.awbMode = 1;
    frame.colorCorrectionGainsRggb = {2.0f, 1.0f, 1.0f, 1.6f};
    frame.neutralColorPoint = {0.5f, 1.0f, 0.625f};
    frame.hasNeutralColorPoint = true;
    CameraControlState state;
    auto same = frame;
    assert(!applyWhiteBalanceShift(state, same) && same.colorCorrectionGainsRggb == frame.colorCorrectionGainsRggb);

    // Gains and neutral stay each other's inverse, also when a gain under 1 lifts all of them.
    for (const auto shift : {std::array<int32_t, 2>{-5, 0}, {20, -30}, {-50, -50}}) {
        setWhiteBalanceShift(shift[0], shift[1], false);
        auto moved = frame;
        assert(applyWhiteBalanceShift(state, moved));
        const auto& g = moved.colorCorrectionGainsRggb;
        const auto& n = moved.neutralColorPoint;
        assert(std::abs(g[0] * n[0] - 1.0f) < 1e-4f && std::abs(g[1] * n[1] - 1.0f) < 1e-4f &&
               std::abs(g[3] * n[2] - 1.0f) < 1e-4f);
        for (const float value : g) assert(value >= 0.9999f);
        const auto factor = whiteBalanceShiftFactors(shift[0], shift[1]);
        assert(std::abs(g[0] / g[1] - 2.0f * factor[0]) < 1e-4f && std::abs(g[3] / g[1] - 1.6f * factor[2]) < 1e-4f);
    }

    // Presets shift, a manual white balance doesn't, a held lock does, and so does a frame asked for before the switch.
    setWhiteBalanceShift(-5, 0, false);
    state.whiteBalanceMode = WhiteBalanceControlMode::Daylight;
    auto preset = frame;
    preset.awbMode = 5;
    assert(applyWhiteBalanceShift(state, preset));
    state.whiteBalanceMode = WhiteBalanceControlMode::ManualTempTint;
    auto late = frame;
    assert(applyWhiteBalanceShift(state, late));
    auto manual = frame;
    manual.awbMode = 0;
    assert(!applyWhiteBalanceShift(state, manual));
    setWhiteBalanceShift(-5, 0, true);
    assert(applyWhiteBalanceShift(state, manual));

    // A 50 MP shot's session: AWB off on the carried gains, the mode still auto. The carry keeps the camera's reading.
    setWhiteBalanceShift(-5, 0, false);
    state.whiteBalanceMode = WhiteBalanceControlMode::Auto;
    auto shot = frame;
    shot.awbMode = 0;
    assert(!applyWhiteBalanceShift(state, shot));
    shotHandover().noteApplied(frame.colorCorrectionGainsRggb, {1, 0, 0, 0, 1, 0, 0, 0, 1});
    shotHandover().setCarry(true);
    assert(applyWhiteBalanceShift(state, shot));
    assert(shotHandover().carried()->gains == frame.colorCorrectionGainsRggb);
    shotHandover().setCarry(false);
    setWhiteBalanceShift(0, 0, false);
}

int main(int argc, char** argv) {
    if (argc > 1 && std::string(argv[1]) == "--snapshot") {
        auto state = autoState();
        state.capabilities.cameraId = "0";
        state.capabilities.lensId = "main";
        state.lastHalAwbGains = {1, 1, 1, 1};
        publishWhiteBalanceEstimate(state);
        requestWhiteBalanceMode(state, WhiteBalanceControlMode::ManualTempTint, 42);
        std::cout << serializeCameraControlState(state) << '\n';
        return 0;
    }
    gainMath();
    entryPolicy();
    missingAndRejected();
    calibratedEstimate();
    kelvinIsTheSameWhiteEverywhere();
    autoShift();
    std::cout << "CAMERA_WHITE_BALANCE_PASS\n";
}
