#pragma once
#include <media/NdkImage.h>

#include <android/native_window.h>

#include <cstdint>
#include <functional>
#include <memory>
#include <array>
#include <optional>
#include <string>
#include <vector>

#include "camera/CameraControlTypes.h"
#include "camera/CameraRouting.h"
#include "metadata/CameraContextMetadata.h"
#include "metadata/FrameMetadataSnapshot.h"

namespace rawrcam::camera {

struct PreviewCallbacks {
    std::function<bool(uint64_t, const metadata::CameraContextMetadata&, const CameraControlCapabilities&)>
        configurePreview;
    std::function<ANativeWindow*(uint64_t, uint32_t, uint32_t, geometry::RawPixelFormat)> createRawWindow;
    std::function<void(uint64_t)> destroyRawWindow;
    // Full-size still reader of a LensRoute::photoStream route (same
    // generation lifecycle as the RAW window).
    std::function<ANativeWindow*(uint64_t, uint32_t, uint32_t, geometry::RawPixelFormat)> createCaptureWindow;
    std::function<void(uint64_t)> destroyCaptureWindow;
    std::function<void(uint64_t)> captureFailed;
    std::function<void(uint64_t, uint64_t)> acquisitionFailed;  // tag 0 = device failure
    std::function<bool(const metadata::FrameMetadataSnapshot&)> submitMetadata;
    // 3x 50 MP probe viewfinder (CameraDeviceSession::setCompanionSink): a companion frame to draw (ownership
    // passes), and "the companion reader is going: let go of its frames".
    std::function<void(AImage*)> companionFrame;
    std::function<void()> companionReleased;
    std::function<void(const std::string&)> diagnostic;
};

// Owns Camera2 NDK lifecycle and request/result acquisition only.
// It does not interpret color calibration and it does not own Vulkan/UI state.
class NativeCameraController {
   public:
    explicit NativeCameraController(PreviewCallbacks callbacks);
    ~NativeCameraController();

    NativeCameraController(const NativeCameraController&) = delete;
    NativeCameraController& operator=(const NativeCameraController&) = delete;

    void setActive(bool active);
    /** True when the lens changed (the camera restarts on it). */
    bool setLensId(const std::string& lensId);
    // Replaces the lens profile (user configuration). Returns false when a
    // debug setprop pins a built-in profile.
    bool setProfile(CameraProfile profile);
    // Records why a profile was refused (log and control state); the running profile is kept.
    void rejectProfile(const std::string& error);
    void setPreferredCameraId(const std::string& cameraId);
    void setAccessRoute(const std::string& route);

    CameraControlState controlState() const;
    // -1 while no selected camera context is available.
    int videoRotationDegrees(int deviceRotationDegrees) const;
    bool setExposureMode(ExposureControlMode mode);
    void setManualExposureTimeNs(int64_t exposureTimeNs);
    void setManualSensitivity(int32_t sensitivity);
    // Long exposure: the (shutter, ISO) a capture needs when M or rawr S asks
    // for a shutter past the viewfinder cap (ViewfinderExposure.h); nullopt
    // when the viewfinder frames are the capture.
    struct LongExposure {
        int64_t exposureTimeNs = 0;
        int32_t sensitivity = 0;
    };
    std::optional<LongExposure> deferredCaptureExposure() const;
    // Submits that exposure as `count` AE-off one-shot requests tagged with
    // requestId; the viewfinder stalls until the last returns. False when not
    // needed or not submitted.
    bool captureLongExposure(uint64_t requestId, LongExposure* submitted, uint32_t count = 1);
    // X14U Night (Dec 4): drops a long-exposure burst's frames still to come (stop and merge).
    bool abortLongExposure();
    // X14U exposure bracket (Dec 13): the next still's own (shutter, ISO), one shot; <= 0 clears. Taken by the still
    // request, which then submits it with captureBracketStill (its JPEG keeps that exposure).
    void setStillExposureOverride(int64_t exposureTimeNs, int32_t sensitivity);
    std::optional<LongExposure> takeStillExposureOverride();
    // X14U bracket set (Dec 13): the viewfinder on a short frame with the meter's light; 0 = back to normal.
    void setBracketViewfinder(int64_t meterExposureNs, int32_t meterSensitivity);
    bool captureBracketStill(uint64_t requestId, LongExposure exposure);
    // X14U bracket set as one burst (Dec 14): begin (false = switched off), the queued stills' extra wait, submit
    // (frames sent, 0 none queued, -1 failed: those ids in `failed`).
    bool beginBracketBurst(int64_t setExposureNs);
    int64_t bracketBurstWaitMs() const;
    int submitBracketBurst(std::vector<uint64_t>& failed);
    // X14U flash (Dec 5): 0 off, 1 auto, 2 on, 3 torch; whether a still fires it; the flash still itself.
    void setFlashMode(int mode);
    bool flashStillArmed() const;
    bool captureFlash(uint64_t requestId);
    // A tagged same-ISO burst on the preview RAW stream, based on a frozen ZSL frame.
    bool captureRextureLongFrames(uint64_t requestId, const metadata::FrameMetadataSnapshot& base, uint32_t count);
    // Capture-stream routes (LensRoute::photoStream): `count` full-size
    // stills at the viewfinder's exposure, tagged requestId.
    bool captureFullSize(uint64_t requestId, uint32_t count, bool retainFocus = false, bool moreExposures = false);
    bool waitFullSizeIdle(int64_t timeoutMs);
    void releaseFullSizeFocus();
    bool hasFullSizeCapture() const;
    // LensRoute::mergeFrameLimit of the open route (0 = no profile limit).
    uint32_t fullSizeBurstLimit() const;
    // LensRoute::mergeFramesOneByOne of the open route.
    bool fullSizeBurstSequential() const;
    // Most a positive-EV long frame can gain over the current repeating
    // exposure (EV); nullopt when unknown.
    std::optional<double> longFrameRoomEv() const;
    // The reported/requested ISO ratio is measured during startup when lens session keys change the sensor mode (rawr AE
    // needs it), never during video. File keeping measured calibrations across launches (once per camera).
    void setSensitivityCalibrationStore(const std::string& path);
    void setExposureCompensationSteps(int32_t steps);
    // rawr auto exposure (opt-in, color/RawrAutoExposure.h). When enabled
    // and eligible (A/S/I mode, manual sensor control, stills, no spot AE,
    // known ISO coordinate) the repeating request runs AE OFF with the pair
    // the frame lane solves; S and I are then available on any camera with
    // manual sensor control. Lock-free for the frame lane: rawrAeContext and
    // setRawrAeRequest never wait on camera calls; the camera lane applies
    // requests on its tick.
    using RawrAeConfig = camera::RawrAeConfig;
    struct RawrAeContext {
        bool engaged = false;
        RawrAeConfig config;
        // 0 Auto, 1 shutter priority, 2 ISO priority (rawr_ae::Mode).
        int mode = 0;
        int64_t lockedShutterNs = 0;
        int32_t lockedIso = 0;
        // Effective solver limits, request ISO coordinate.
        int32_t isoMin = 0, isoMax = 0, isoAnalogMax = 0;
        int64_t shutterMinNs = 0, shutterMaxNs = 0, shutterStartNs = 0;
        // Sensor's longest exposure: bounds a user-locked S shutter, which the
        // handheld shutterMaxNs (Auto/I only) must not shorten.
        int64_t sensorShutterMaxNs = 0;
        int64_t flickerPeriodNs = 0;
        float userEv = 0.0f;
        // CaptureResult ISO / request ISO; 0 when unknown (taken as 1 without
        // sensor-mode keys; with them rawr AE waits for the probe).
        double reportedPerRequest = 0.0;
        // M's requested (capture) pair; the viewfinder may run a shorter one.
        bool manualActive = false;
        int64_t manualExposureNs = 0;
        int32_t manualIso = 0;
        // Video mode or recording: shutter bound to the frame, slower filter.
        bool video = false;
        // Spot AE target (source-normalized centre) rawr meters instead of the frame.
        bool spotActive = false;
        float spotX = 0.5f, spotY = 0.5f;
        // Tap or face autofocus area (source-normalized x0,y0,x1,y1); Matrix
        // leans its key toward it.
        std::optional<std::array<float, 4>> focusArea;
        // X14U: the session of this camera generation started on a carried-over exposure (0 = none); until rawr AE has
        // metered it, its frames are shown at this log2(shutter ns x ISO).
        uint64_t seedGeneration = 0;
        // X14U: rawr AE runs in this mode, or will once the session has started (engaged = it does now).
        bool expected = false;
        double seedShownLog = 0.0;
    };
    void setRawrAeConfig(const RawrAeConfig& config);
    [[nodiscard]] RawrAeContext rawrAeContext() const;
    // X14U (Dec 25): holds the exposure as it is until let go (the grip's half press).
    void setExposureHeld(bool held);
    [[nodiscard]] bool exposureHeld() const noexcept;
    // X14U (Dec 24): the lens route in use reads the sensor in DCG (Xiaomi sensor mode 7).
    [[nodiscard]] bool dcgActive() const;
    /** [shownEv]: how far the shown exposure is over the pair (digital gain and highlight headroom). */
    void setRawrAeRequest(int64_t exposureTimeNs, int32_t sensitivity, float digitalGainEv = 0.0f, float shownEv = 0.0f);
    // X14U (Dec 26): whether auto exposure (rawr AE, or the camera's own) has arrived, for the spot ring.
    void setRawrAeSettled(bool settled) noexcept;
    [[nodiscard]] bool exposureSettled() const;
    // White balance. setWhiteBalanceMode returns false when the requested
    // preset/manual mode is not advertised (caller keeps previous UI state;
    // the snapshot confirms accepted values). setWhiteBalanceTempTint clamps
    // into range and enters manual-gains mode.
    bool setWhiteBalanceMode(WhiteBalanceControlMode mode, int64_t requestId);
    void setWhiteBalanceTempTint(int32_t temperatureK, int32_t tint, int32_t editedAxes, int64_t requestId);
    // Locked entry preserves the displayed coordinates while capturing the
    // live HAL gains baseline. Uses absolute gains when no HAL seed exists.
    void setWhiteBalanceLocked(int32_t temperatureK, int32_t tint, int64_t requestId);
    void setOisEnabled(bool enabled);
    // NDK antibanding values OFF=0, 50HZ=1, 60HZ=2, AUTO=3. Out-of-range clamps to AUTO.
    void setAntibandingMode(uint8_t mode);
    void setAutoMinFps(int fps);
    // Hides the HAL's shutter/ISO priority modes so S/I locks fall back to Manual.
    void setAePriorityDisabled(bool disabled);
    void setFaceDetectionEnabled(bool enabled);
    void setVideoMode(bool video, int fps);
    void setShutterAngleDegrees(double degrees);
    bool setRecordingFps(int fps);
    // Diagnostic mirror of the SessionEngine ingress toggle so SELECTION logs
    // the effective per-session value. CameraSessionPolicy owns restarts.
    void setExperimentalZeroCopyEnabled(bool enabled);
    // The pipeline reports each accepted image+metadata pair. The first one of a generation marks the
    // start as proven and drops an automatic companion from the repeating request; a buffer that
    // arrives without usable results does neither.
    void framePaired(uint64_t generation);
    void observePreviewBlackFloor(const metadata::FrameMetadataSnapshot& frame,
                                   const std::optional<std::array<float, 4>>& floor);
    // Camera2-native spot metering used only when ordinary Camera2 Auto AE owns
    // exposure. Coordinates are normalized in sensor/source space.
    void setSpotMeteringTargetSensorNormalized(bool active, float x, float y);
    bool setFocusMode(FocusControlMode mode, uint64_t requestId);
    /** X14U: AF-L at the lens's current distance (no scan); needs a calibrated distance readout. */
    void holdFocusHere();
    void focusAtSensorNormalized(float x, float y, uint64_t requestId);
    void acknowledgeFocusRequest(uint64_t requestId);
    void clearTapAf(uint64_t requestId);
    void setFocusSweep(bool on, std::optional<float> diopters);
    void setManualFocusNormalized(float normalized, uint64_t requestId);
    // Called on the serial camera lane; independent of UI snapshot polling.
    void tickControls(int64_t nowMs);
    // X14U: sends rawr AE's latest pair without waiting for the tick (any thread but the frame thread).
    void applyRawrAeNow();
    // True once the repeating request (which always carries the lens-shading
    // map when supported) is running, so a still can claim upcoming results.
    bool stillCaptureMetadataReady();

    void shutdown();

   private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

// This device's built-in lens profile (system-property match, or the
// debug.rawr.camera_profile override); the Lens settings start from it.
[[nodiscard]] const CameraProfile& deviceBuiltInCameraProfile();

}  // namespace rawrcam::camera
