// Exposure/focus/spot-AE controls (Camera2-owned).
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <iomanip>
#include <sstream>

#include "camera/NativeCameraController.h"
#include "diagnostics/logging/NativeLog.h"
#include "diagnostics/logging/RuntimeTraceRecorder.h"
#include "session/SessionEngine.h"

namespace rawrcam::session {

void SessionEngine::setExposureMode(int mode) {
    if (!cameraControls_.controller()) return;
    // Camera2 S/I is capability-gated. Do not publish the semantic UI mode
    // until the native camera owner has actually accepted that mode. This
    // prevents an unsupported/rejected S or I tap from looking selected while
    // the repeating request remains ordinary Auto/Manual underneath.
    bool accepted = true;
    const auto cameraMode = mode == 1   ? rawrcam::camera::ExposureControlMode::Manual
                            : mode == 2 ? rawrcam::camera::ExposureControlMode::ShutterPriority
                            : mode == 3 ? rawrcam::camera::ExposureControlMode::IsoPriority
                                        : rawrcam::camera::ExposureControlMode::Auto;
    accepted = cameraControls_.controller()->setExposureMode(cameraMode);
    if (!accepted) return;

    {
        const auto tracedState = cameraControls_.controller()->controlState();
        rawrcam::diagnostics::RuntimeTraceRecorder::instance().record(
            rawrcam::diagnostics::RuntimeTraceStage::ExposureMode, 0, 0, -1, tracedState.requestedExposureTimeNs,
            tracedState.requestedSensitivity, static_cast<std::uint32_t>(mode),
            static_cast<std::int64_t>(tracedState.exposureMode), std::atoi(tracedState.capabilities.cameraId.c_str()));
    }
}
void SessionEngine::setFlashMode(int mode) {
    if (auto* controller = cameraControls_.controller()) controller->setFlashMode(mode);
}
void SessionEngine::setManualExposureTimeNs(int64_t value) {
    if (!cameraControls_.controller()) return;
    const auto exposureMode = cameraControls_.controller()->controlState().exposureMode;
    if (exposureMode == rawrcam::camera::ExposureControlMode::ShutterPriority ||
        exposureMode == rawrcam::camera::ExposureControlMode::Manual) {
        cameraControls_.controller()->setManualExposureTimeNs(value);
    }
}
void SessionEngine::setManualSensitivity(int32_t value) {
    if (!cameraControls_.controller()) return;
    const auto exposureMode = cameraControls_.controller()->controlState().exposureMode;
    if (exposureMode == rawrcam::camera::ExposureControlMode::IsoPriority ||
        exposureMode == rawrcam::camera::ExposureControlMode::Manual) {
        cameraControls_.controller()->setManualSensitivity(value);
    }
}
void SessionEngine::setExposureCompensationSteps(int32_t value) {
    if (!cameraControls_.controller()) return;
    if (cameraControls_.controller()->controlState().exposureMode == rawrcam::camera::ExposureControlMode::Manual) {
        return;
    }
    cameraControls_.controller()->setExposureCompensationSteps(value);
}
void SessionEngine::setFocusMode(int mode, float x, float y, uint64_t requestId) {
    if (!cameraControls_.controller()) return;
    rawrcam::camera::FocusControlMode m = rawrcam::camera::FocusControlMode::Continuous;
    if (mode == 1)
        m = rawrcam::camera::FocusControlMode::LockedAuto;
    else if (mode == 2)
        m = rawrcam::camera::FocusControlMode::Manual;
    if (cameraControls_.controller()->setFocusMode(m, requestId) && m == rawrcam::camera::FocusControlMode::LockedAuto) {
        // X14U: no point (Pro's A button) locks where the lens is now, with no scan.
        if (x < 0.0f || y < 0.0f)
            cameraControls_.controller()->holdFocusHere();
        else
            focusAtDisplay(x, y, requestId);
    }
}
void SessionEngine::setManualFocusNormalized(float value, uint64_t requestId) {
    if (cameraControls_.controller()) cameraControls_.controller()->setManualFocusNormalized(value, requestId);
}
namespace {
// A display point on a mirrored/undistorted viewfinder -> where it sits on the sensor.
std::optional<rawrcam::geometry::NormalizedPoint> throughLensWarp(
    rawrcam::geometry::NormalizedPoint point, uint32_t mirror,
    const std::optional<rawrcam::geometry::LensDistortionModel>& warp) {
    const auto m = rawrcam::geometry::mirroredUv(mirror, point.x, point.y);
    point = {float(m[0]), float(m[1])};
    if (!warp) return point;
    const auto s = rawrcam::geometry::sourceUv(*warp, point.x, point.y);
    if (s[0] < 0.0 || s[0] > 1.0 || s[1] < 0.0 || s[1] > 1.0) return std::nullopt;
    return rawrcam::geometry::NormalizedPoint{float(s[0]), float(s[1])};
}
}  // namespace
void SessionEngine::focusAtDisplay(float x, float y, uint64_t requestId) {
    if (!cameraControls_.controller()) return;
    std::optional<rawrcam::geometry::NormalizedPoint> point;
    {
        std::lock_guard<std::mutex> lock(mu_);
        const int presentationRotation =
            (realtime_.sensorOrientationDegrees() - realtime_.displayRotationDegrees() + 360) % 360;
        point = rawrcam::geometry::displayToSource(
            x, y, realtime_.previewWidth(), realtime_.previewHeight(), swapchainRenderer_.extent().width,
            swapchainRenderer_.extent().height, presentationRotation, previewVideoCropRectLocked());
    }
    if (point) point = throughLensWarp(*point, swapchainRenderer_.presentedLensMirror(),
                            swapchainRenderer_.presentedLensWarp());
    if (point)
        cameraControls_.controller()->focusAtSensorNormalized(point->x, point->y, requestId);
    else
        cameraControls_.controller()->acknowledgeFocusRequest(requestId);
}
void SessionEngine::clearTapAf(uint64_t requestId) {
    if (!cameraControls_.controller()) return;
    cameraControls_.controller()->clearTapAf(requestId);
}
std::string SessionEngine::faceDetectionsDisplaySnapshot() {
    if (!cameraControls_.controller()) return "[]";
    const auto controls = cameraControls_.controller()->controlState();
    const auto& faces = controls.faceDetections;
    const bool faceAf = controls.focusMode == camera::FocusControlMode::Continuous && !controls.tapAfActive &&
                        !controls.singleAf;
    if (faces.empty()) return "[]";
    std::lock_guard<std::mutex> lock(mu_);
    if (!realtime_.configured() || !swapchainRenderer_.ready()) return "[]";
    const int presentationRotation =
        (realtime_.sensorOrientationDegrees() - realtime_.displayRotationDegrees() + 360) % 360;
    const uint32_t srcW = realtime_.previewWidth();
    const uint32_t srcH = realtime_.previewHeight();
    const uint32_t dstW = swapchainRenderer_.extent().width;
    const uint32_t dstH = swapchainRenderer_.extent().height;
    std::ostringstream s;
    s << std::fixed << std::setprecision(4) << '[';
    bool first = true;
    const auto crop = previewVideoCropRectLocked();
    const auto warp = swapchainRenderer_.presentedLensWarp();
    const uint32_t mirror = swapchainRenderer_.presentedLensMirror();
    for (const auto& f : faces) {
        // Sensor corners -> the undistorted, mirrored viewfinder.
        auto corner = [&](float sx, float sy) {
            if (warp) {
                const auto c = rawrcam::geometry::correctedUv(*warp, sx, sy);
                sx = float(c[0]);
                sy = float(c[1]);
            }
            const auto m = rawrcam::geometry::mirroredUv(mirror, sx, sy);
            sx = float(m[0]);
            sy = float(m[1]);
            return rawrcam::geometry::sourceToDisplay(sx, sy, srcW, srcH, dstW, dstH, presentationRotation, crop);
        };
        const auto a = corner(f.x, f.y);
        const auto b = corner(f.x + f.w, f.y + f.h);
        if (!a || !b) continue;
        const float x = std::min(a->x, b->x);
        const float y = std::min(a->y, b->y);
        const float w = std::abs(b->x - a->x);
        const float h = std::abs(b->y - a->y);
        if (!first) s << ',';
        first = false;
        const bool targeted = faceAf && f.afTarget;
        const auto eye = targeted && f.afEye ? corner((*f.afEye)[0], (*f.afEye)[1]) : decltype(a){};
        s << '[' << x << ',' << y << ',' << w << ',' << h << ',' << static_cast<int>(f.score)
          << ',' << (targeted ? 1 : 0) << ',' << (eye ? eye->x : -1.0f) << ',' << (eye ? eye->y : -1.0f) << ']';
    }
    s << ']';
    return s.str();
}
void SessionEngine::setExposureHeld(bool held) {
    if (auto* camera = cameraControls_.controller()) camera->setExposureHeld(held);
}
void SessionEngine::setSpotAeDisplay(bool active, float x, float y) {
    if (!active) {
        if (cameraControls_.controller()) {
            cameraControls_.controller()->setSpotMeteringTargetSensorNormalized(false, 0.5f, 0.5f);
        }
        return;
    }

    std::optional<rawrcam::geometry::NormalizedPoint> point;
    {
        std::lock_guard<std::mutex> lock(mu_);
        if (!realtime_.configured() || !swapchainRenderer_.ready()) {
            return;
        }
        const int presentationRotation =
            (realtime_.sensorOrientationDegrees() - realtime_.displayRotationDegrees() + 360) % 360;
        point = rawrcam::geometry::displayToSource(
            x, y, realtime_.previewWidth(), realtime_.previewHeight(), swapchainRenderer_.extent().width,
            swapchainRenderer_.extent().height, presentationRotation, previewVideoCropRectLocked());
        if (!point) return;
    }
    point = throughLensWarp(*point, swapchainRenderer_.presentedLensMirror(),
                            swapchainRenderer_.presentedLensWarp());

    if (cameraControls_.controller()) {
        cameraControls_.controller()->setSpotMeteringTargetSensorNormalized(true, point->x, point->y);
    }
}

// X14U Night star peaking (Dec 18). The loupe's window (viewfinder fractions) -> the RAW region under it, with room
// around it for a star's aperture at the window's edge.
void SessionEngine::setStarPeak(bool on, float focusD) {
    std::lock_guard<std::mutex> lock(mu_);
    starPeakOn_ = on;
    if (std::isfinite(focusD)) starPeakFocusD_ = focusD;
    updateStarPeakLocked();
}
void SessionEngine::updateStarPeakLocked() {
    const auto off = [&] { starPeak_.configure(false, {}, 0, 0, 0.0f); };
    if (!starPeakOn_ || !loupe_.enabled || !realtime_.configured() || !swapchainRenderer_.ready()) return off();
    const int rotation = (realtime_.sensorOrientationDegrees() - realtime_.displayRotationDegrees() + 360) % 360;
    const uint32_t pw = realtime_.previewWidth(), ph = realtime_.previewHeight();
    const uint32_t ew = swapchainRenderer_.extent().width, eh = swapchainRenderer_.extent().height;
    const uint32_t rawW = realtime_.rawWidth(), rawH = realtime_.rawHeight();
    if (!pw || !ph || !ew || !eh || rawW < 64 || rawH < 64) return off();
    const auto crop = previewVideoCropRectLocked();
    const auto mirror = swapchainRenderer_.presentedLensMirror();
    const auto warp = swapchainRenderer_.presentedLensWarp();
    float x0 = 2, y0 = 2, x1 = -1, y1 = -1;
    for (int j = 0; j <= 2; ++j)
        for (int i = 0; i <= 2; ++i) {
            const float dx = loupe_.wx0 + (loupe_.wx1 - loupe_.wx0) * float(i) / 2.0f;
            const float dy = loupe_.wy0 + (loupe_.wy1 - loupe_.wy0) * float(j) / 2.0f;
            auto p = rawrcam::geometry::displayToSource(dx, dy, pw, ph, ew, eh, rotation, crop);
            if (p) p = throughLensWarp(*p, mirror, warp);
            if (!p) continue;
            x0 = std::min(x0, p->x);
            y0 = std::min(y0, p->y);
            x1 = std::max(x1, p->x);
            y1 = std::max(y1, p->y);
        }
    if (x1 <= x0 || y1 <= y0) return off();
    // The star measure's aperture (10) and background ring (15) past the window's edge.
    constexpr int kMargin = 18;
    constexpr int kMaxSide = 1024;
    auto span = [&](float a, float b, uint32_t size, uint32_t& start, uint32_t& length) {
        int lo = int(std::floor(a * float(size))) - kMargin, hi = int(std::ceil(b * float(size))) + kMargin;
        if (hi - lo > kMaxSide) {
            const int mid = (lo + hi) / 2;
            lo = mid - kMaxSide / 2;
            hi = lo + kMaxSide;
        }
        lo = std::clamp(lo, 0, int(size) - 2) & ~1;
        hi = std::clamp(hi, lo + 2, int(size)) & ~1;
        start = uint32_t(lo);
        length = uint32_t(hi - lo);
    };
    StarPeakSampler::Rect rect;
    span(x0, x1, rawW, rect.x, rect.w);
    span(y0, y1, rawH, rect.y, rect.h);
    starPeak_.configure(true, rect, rawW, rawH, starPeakFocusD_);
}
void SessionEngine::setFocusSweep(int mode, float diopters) {
    if (!cameraControls_.controller()) return;
    cameraControls_.controller()->setFocusSweep(mode != 0, mode == 2 && std::isfinite(diopters)
                                                               ? std::optional<float>{diopters}
                                                               : std::nullopt);
    focusSweep_.setActive(mode != 0);
}
std::string SessionEngine::focusSweepReading(const std::string& label) {
    if (!cameraControls_.controller()) return "{}";
    const auto r = focusSweep_.reading();
    const auto c = cameraControls_.controller()->controlState();
    char line[512];
    std::snprintf(line, sizeof line,
                  "FOCUS_CHECK %s camera=%s asked=%.4f reported=%.4f motor=%lld detail=%.6g spread=%.2f frames=%d "
                  "afMode=%d afState=%d lensState=%d ms=%.2f iso=%d",
                  label.c_str(), c.capabilities.cameraId.c_str(), double(c.focusSweepDiopters.value_or(-9.0f)),
                  double(c.appliedFocusDistance.value_or(-9.0f)), (long long)c.focusMotorPosition.value_or(-1), r.detail,
                  r.spread, r.frames, c.appliedAfMode ? int(*c.appliedAfMode) : -1, c.afState ? int(*c.afState) : -1,
                  c.lensState ? int(*c.lensState) : -1, double(c.appliedExposureTimeNs.value_or(0)) / 1e6,
                  c.appliedSensitivity.value_or(0));
    // Also with Pipeline Diagnostics off: the exported bundle carries the app's own logcat.
    if (!label.empty()) {
        LOGI("%s", line);
        appendDiagnostic(line);
    }
    std::snprintf(line, sizeof line, "{\"camera\":\"%s\",\"detail\":%.6g,\"spread\":%.3f,\"frames\":%d,\"reported\":%.4f}",
                  c.capabilities.cameraId.c_str(), r.detail, r.spread, r.frames,
                  double(c.appliedFocusDistance.value_or(-1.0f)));
    return line;
}
std::string SessionEngine::starPeakSnapshot() {
    const auto snap = starPeak_.snapshot();
    std::lock_guard<std::mutex> lock(mu_);
    if (!starPeakOn_ || !loupe_.enabled || !realtime_.configured() || !swapchainRenderer_.ready() || snap.seq == 0 ||
        !snap.rawWidth || !snap.rawHeight)
        return "{}";
    const int rotation = (realtime_.sensorOrientationDegrees() - realtime_.displayRotationDegrees() + 360) % 360;
    const uint32_t pw = realtime_.previewWidth(), ph = realtime_.previewHeight();
    const uint32_t ew = swapchainRenderer_.extent().width, eh = swapchainRenderer_.extent().height;
    const auto crop = previewVideoCropRectLocked();
    const auto mirror = swapchainRenderer_.presentedLensMirror();
    const auto warp = swapchainRenderer_.presentedLensWarp();
    const float ww = loupe_.wx1 - loupe_.wx0, wh = loupe_.wy1 - loupe_.wy0;
    if (ww <= 0 || wh <= 0) return "{}";
    // RAW pixel -> the viewfinder (as the faces: undistorted, mirrored) -> the loupe window.
    auto toDisplay = [&](float rx, float ry) {
        float sx = rx / float(snap.rawWidth), sy = ry / float(snap.rawHeight);
        if (warp) {
            const auto c = rawrcam::geometry::correctedUv(*warp, sx, sy);
            sx = float(c[0]);
            sy = float(c[1]);
        }
        const auto m = rawrcam::geometry::mirroredUv(mirror, sx, sy);
        return rawrcam::geometry::sourceToDisplay(float(m[0]), float(m[1]), pw, ph, ew, eh, rotation, crop);
    };
    std::string out;
    char buf[160];
    std::snprintf(buf, sizeof buf, "{\"seq\":%llu,\"focusD\":%.4f,\"frames\":%d,\"fit\":%d,\"d0\":%.4f,\"err\":%.4f,\"stars\":[",
                  (unsigned long long)snap.seq, double(snap.focusD), snap.frames, snap.fit.valid ? 1 : 0,
                  double(snap.fit.d0), double(snap.fit.errD));
    out += buf;
    bool first = true;
    for (const auto& s : snap.stars) {
        if (!s.ring) continue;
        const float rx = float(snap.rect.x) + s.x, ry = float(snap.rect.y) + s.y;
        const auto c = toDisplay(rx, ry);
        // The ring's radius: twice the half-flux radius, as a share of the window's width on screen.
        const auto e = toDisplay(rx + 2.0f * std::max(s.hfr, 1.0f), ry);
        if (!c || !e) continue;
        const float u = (c->x - loupe_.wx0) / ww, v = (c->y - loupe_.wy0) / wh;
        if (u < 0 || u > 1 || v < 0 || v > 1) continue;
        const float r = std::hypot((e->x - c->x) * float(ew), (e->y - c->y) * float(eh)) / (ww * float(ew));
        // Dec 19: + the star's SNR and whether it clips (the loupe shows the brightest few that don't).
        std::snprintf(buf, sizeof buf, "%s[%.4f,%.4f,%.4f,%.3f,%d,%.1f,%d]", first ? "" : ",", u, v, r, s.colour,
                      s.compared ? 1 : 0, double(s.snr), s.saturated ? 1 : 0);
        out += buf;
        first = false;
    }
    out += "]}";
    return out;
}

}  // namespace rawrcam::session
