package com.rawr.camera.integration

import android.view.Surface
import com.rawr.camera.location.CaptureGps

/**
 * Thin JNI boundary for the application imaging engine.
 *
 * Native C++ owns Camera2 NDK, AImageReader/AHardwareBuffer, Vulkan, raw_preview,
 * TonemapEngine, synchronization and presentation. Kotlin passes only lifecycle,
 * semantic lens-selection and diagnostic intent.
 */
class NativePreviewEngine {
    companion object {
        init {
            System.loadLibrary("rawrcam_native")
        }
    }

    external fun installCameraTagResolver(resolver: CameraTagResolver)

    /** Installed once per process, before any camera opens. */
    external fun installVendorCameraGate(gate: VendorCameraGate)

    /** Installed once per process, before any camera opens: runs lenses that need Camera2-only features. */
    external fun installJavaCameraBackend(backend: JavaCameraBackend)

    external fun create(filesDir: String, nativeLibraryDir: String, customDriverPath: String): Long

    /** X14U digital zoom crop (1 = none) for the viewfinder, metering and next captures; upscale zoomed JPEGs. */
    external fun setDigitalZoom(handle: Long, crop: Float, upscale: Boolean)

    /** X14U 50 MP chip at "25MP": the next full-size stills' JPEGs at half the area (DNGs unchanged). */
    external fun setFullSizeJpegHalf(on: Boolean)

    /** X14U video horizon lock: roll past the kept framing (radians, clockwise in the camera's image) and crop (1 = off). */
    external fun setHorizonLock(roll: Float, scale: Float, natural: Boolean, viewRoll: Float, fit: Boolean)
    external fun setVideoCropSource(width: Int, height: Int)

    /** X14U 50 MP shot: carry the viewfinder's white balance into the shot's session (true) or let go (false). */
    external fun setCarryWhiteBalance(on: Boolean)
    /**
     * X14U: continuous AF follows the main face / exposure is set for it (Settings → Capture), and how long a tap's
     * focus holds in continuous AF (ms; 0 = until the next tap).
     */
    external fun setFaceOptions(focus: Boolean, exposure: Boolean, tapHoldMs: Int, continuousAf: Boolean)

    /** X14U 50 MP shot: hold the viewfinder on its last frame (frames are developed, not shown). */
    external fun setViewfinderHold(on: Boolean)

    /** Frames from camera sessions started since the hold was set. */
    external fun heldNewFrames(): Long

    /** Of those, full-size (50 MP) frames. */
    external fun heldNewFullSizeFrames(): Long

    /** X14U "Rawr view" 50 MP: the shot's session is a companion-viewfinder one (AF at the shot, frames held off screen). */
    external fun setCompanionShot(on: Boolean)

    /** Camera-processed preview frames since the hold was set (the companion shot session is up). */
    external fun heldNewCompanionFrames(): Long

    /** X14U video stabilisation on/off, with the lens's focal length over the sensor width. */
    external fun setStabilizer(enabled: Boolean, focalNorm: Float)

    /** X14U real-time video profile: DCP on/off for the current video mode (the recorder reads it each frame). */
    external fun setVideoProfileDcp(on: Boolean)

    /** X14U video stabilisation: the shake to take out at [timeNs] (CLOCK_BOOTTIME), camera axes, radians. */
    external fun pushStabilizerSample(timeNs: Long, pitch: Float, yaw: Float, roll: Float)

    /** X14U photo aspect ratio (long:short; 0 = the sensor's own) for the next captures. */
    external fun setOutputAspect(aspect: Float)

    external fun destroy(handle: Long)

    external fun setSurface(handle: Long, surface: Surface?, displayRotationDegrees: Int): Boolean
    external fun setVideoSurface(handle: Long, surface: Surface?, width: Int, height: Int, bitDepth: Int): Boolean
    external fun setVideoPreviewCrop(handle: Long, width: Int, height: Int)
    /** JPEG output primaries for the next shutters: false = sRGB, true = Display P3. Thread-safe. */
    external fun setPhotoDisplayP3(enabled: Boolean)
    external fun prewarmVideo(handle: Long, width: Int, height: Int, bitDepth: Int)
    external fun releaseVideoProcessing(handle: Long)
    external fun videoStats(handle: Long): String
    /** Night Astro's probe (Dec 9): the latest viewfinder frame's exposure and scene median, as JSON. */
    external fun nightProbe(handle: Long): String
    external fun setNightProbeActive(handle: Long, on: Boolean)
    /** X14U Rextone (Dec 22): the tone editor's histograms (L, R, G, B in stops from mid-grey; see LookHistogram). */
    external fun setLookHistogramActive(handle: Long, on: Boolean)
    /** X14U power readout (Dec 22): viewfinder frames finished so far, for the whole process. */
    external fun viewfinderFrames(): Long
    /** X14U (Dec 27): those of them on the exposure that stays (Rawr's own, once it has taken over from the camera's). */
    external fun viewfinderFramesSettled(): Long
    /** X14U (Dec 22): the power card's Local tone idle skip switch: -1 follows debug.rawr.llf_idle, 0 off, 1 on. */
    external fun setLlfIdleSkip(mode: Int)
    /** X14U (Dec 27): Settings → RAW → Hot pixel cleanup: 0 off, 1 low, 2 medium, 3 high. */
    external fun setHotPixelLevel(level: Int)
    /** X14U (Dec 30): Astro's MILKY WAY, how bright its band comes out in the Stars JPEG; 0 = off. */
    external fun setAstroMilkyWay(strength: Float)
    /** X14U (Dec 28): Keep bright areas in the viewfinder; on in Photo only. */
    external fun setKeepBrightAreas(on: Boolean)
    /** X14U (Dec 25): the shift on top of auto white balance; [held] = a lock from auto keeps it (bracket, Pano…). */
    external fun setWhiteBalanceShift(mg: Int, ab: Int, held: Boolean)
    /** X14U (Dec 23): the app's own GPU memory in MB, counted at every Vulkan allocation and free. */
    external fun gpuMemoryMb(): Int
    external fun lookHistogram(handle: Long): FloatArray
    /** X14U exposure bracket (Dec 13): the next still's own shutter and ISO (one shot); 0 clears. */
    external fun setStillExposureOverride(handle: Long, exposureTimeNs: Long, sensitivity: Int)
    external fun setBracketViewfinder(handle: Long, meterExposureNs: Long, meterSensitivity: Int)
    /** X14U bracket set as one burst (Dec 14): false = off (debug.rawr.bracket_burst=0); submit = frames sent, -1 failed. */
    external fun beginBracketBurst(handle: Long, setExposureNs: Long): Boolean
    external fun submitBracketBurst(handle: Long): Int
    /** X14U bracket preview (Dec 13): the held frame's EV from the meter; NaN = off. */
    external fun setBracketPreviewEv(ev: Float)
    external fun setVideoImageSettings(handle: Long, lensShadingEnabled: Boolean,
        highlightEnabled: Boolean, highlightMethod: Int, highlightThreshold: Float,
        highlightCompression: Float, fccSteps: Int, defringeStrength: Float,
        waveletDenoiseStrength: Float, waveletDenoiseDetail: Float,
        waveletDenoiseLuma: Float, waveletDenoiseScales: Int, distortionEnabled: Boolean)
    external fun setRecordingFps(handle: Long, fps: Int): Boolean

    external fun setScopeDeviceRotationDegrees(handle: Long, deviceRotationDegrees: Int)

    external fun setCameraActive(handle: Long, active: Boolean)
    external fun setPreviewForeground(handle: Long, foreground: Boolean)
    external fun setUiPresentationActive(handle: Long, active: Boolean)
    external fun setInitialConfigReady(handle: Long)
    external fun setStillCaptureInFlight(handle: Long, begin: Boolean)
    external fun tickCameraSession(handle: Long)

    external fun flushDiagnostics(handle: Long)
    external fun canRecoverStills(handle: Long): Boolean
    external fun setVideoMode(handle: Long, video: Boolean, fps: Int)

    external fun setOisEnabled(handle: Long, enabled: Boolean)


    external fun setAntibandingMode(handle: Long, mode: Int)

    external fun selectLens(handle: Long, lensId: String)

    /** Lens profile JSON (native CameraProfileJson); false when malformed or pinned by a debug setprop. */
    external fun setCameraProfile(handle: Long, json: String): Boolean

    /** This device's built-in lens profile JSON (matched natively from system properties). */
    external fun builtInCameraProfile(): String
    external fun deviceCameraProfiles(): Array<String>

    /** A lens camera profile (.dcp) file: [error, name, summary]; error is empty when the app can use it. */
    external fun inspectCameraProfile(path: String): Array<String>

    external fun setPreferredCameraId(handle: Long, cameraId: String?)

    external fun setPreferredAccessRoute(handle: Long, route: String?)

    external fun setPreferredColorMode(handle: Long, mode: String?)


    external fun setPipelineDiagnostic(handle: Long, mode: Int)

    external fun setExperimentalZeroCopy(handle: Long, enabled: Boolean)

    external fun setExperimentalMultiframeEnabled(handle: Long, enabled: Boolean)

    external fun setPersistentEngineEnabled(handle: Long, enabled: Boolean)

    external fun setAssetManager(handle: Long, assetManager: android.content.res.AssetManager)

    external fun setFilmSimEnabled(handle: Long, enabled: Boolean)

    external fun setViewfinderDivisor(handle: Long, divisor: Int)

    external fun setFilmSimLook(handle: Long, values: FloatArray, enums: IntArray)

    external fun setLensShadingCorrectionEnabled(handle: Long, enabled: Boolean)

    external fun setHighlightReconstructionEnabled(handle: Long, enabled: Boolean)

    /** Undistorts the photo viewfinder with the lens profile calibration (photo Distortion correction). */
    external fun setDistortionCorrectionEnabled(handle: Long, enabled: Boolean)

    external fun setMaxAePostGain(handle: Long, gain: Float)

    external fun setPostGainKneeWidthEv(handle: Long, widthEv: Float)

    external fun setAutoKeyMode(handle: Long, mode: Int)
    external fun setAutoKeyHold(handle: Long, held: Boolean)
    external fun setLocalTone(handle: Long, shadowsEv: Float, highlightsEv: Float, sigma: Float, coarsestMip: Int, boostLocalContrast: Boolean, shadowDetail: Float)

    external fun setExpectedMergeFrames(handle: Long, frames: Int)

    external fun setAutoMinFps(handle: Long, fps: Int)
    external fun setAePriorityDisabled(handle: Long, disabled: Boolean)
    external fun setFaceDetectionEnabled(handle: Long, enabled: Boolean)
    external fun setRawrAutoExposure(
        handle: Long,
        enabled: Boolean,
        nightLook: Int,
        isoMin: Int,
        isoMax: Int,
        shutterStartNs: Long,
        shutterMaxNs: Long,
        balanceEv: Float,
        maxDigitalGainEv: Float,
        speed: Int,
        metering: Int
    )

    external fun setPersistentDiagnosticsEnabled(handle: Long, enabled: Boolean)

    external fun setPersistZslRingEnabled(handle: Long, enabled: Boolean)



    external fun prepareExperimentalMultiframe(handle: Long, maxFrames: Int, rextureLongFrame: Boolean): Int

    /** X14U Night (Dec 4): ends a long-exposure burst now (the frames in are merged). */
    external fun stopLongExposureBurst(handle: Long): Boolean
    external fun longExposureBurstActive(handle: Long): Boolean

    /** X14U flash (Dec 5): 0 off, 1 auto, 2 on, 3 torch. */
    external fun setFlashMode(handle: Long, mode: Int)

    external fun startPreparedMultiframeCapture(
        handle: Long,
        baseDngOutputFd: Int,
        mergedDngOutputFd: Int,
        jpegOutputFd: Int,
        jpegQuality: Int,
        jpegChromaSubsampling: Int,
        pipelineDiagnosticsEnabled: Boolean,
        colorRenderProfile: Int,
        importedLutProfileId: String,
        rendererDisplayName: String,
        demosaicAlgorithm: Int,
        dualAutoContrast: Boolean,
        dualContrastPercent: Float,
        fccSteps: Int,
        lensShadingCorrectionEnabled: Boolean,
        highlightReconstructionEnabled: Boolean,
        deviceRotationDegrees: Int,
        wallClockMillis: Long,
        utcOffsetMinutes: Int,
        deviceMake: String,
        deviceModel: String,
        baseDngDisplayName: String,
        mergedDngDisplayName: String,
        jpegDisplayName: String,
        dumpRzslRequested: Boolean,
        tuningValues: FloatArray,
        baseFrameMode: Int,
        distortionCorrectionEnabled: Boolean,
        filmDescription: String?,
        defringeEnabled: Boolean,
        defringeStrength: Float,
        defringeEdgeThreshold: Float,
        defringeLumaFloor: Float,
        // Collapsed denoise spec (see DenoiseConfig.toModesArray /
        // toStrengthsArray): modes[master, waveletScales],
        // strengths[waveletStrength, waveletDetail, waveletLuma].
        denoiseModes: IntArray,
        denoiseStrengths: FloatArray,
        captureRecipe: String = "",
        captureTone: FloatArray? = null,
        captureFilmValues: FloatArray? = null,
        captureFilmEnums: IntArray? = null,
        captureFilmEnabled: Boolean = false,
        ultraHdrEnabled: Boolean = false,
        // Fixed at 95: no UI setting exists yet, StillCaptureCoordinator never
        // forwards a quality. q95 keeps JPEG contours down in sky gradients.
        ultraHdrGainmapQuality: Int = 95,
        dngCompression: Int = 0,
        gps: CaptureGps? = null,
        // {pitch, roll} degrees, NaN roll = absent; null = no reading. See CaptureLevel.toNative.
        level: FloatArray? = null
    ): Long

    external fun cancelPreparedMultiframeCapture(handle: Long)

    external fun setInternalTraceCaptureEnabled(handle: Long, enabled: Boolean)

    external fun setCpuRawCopyProbeFrames(handle: Long, frames: Int)

    external fun setMonitoringOverlay(handle: Long, mode: Int, focusSensitivity: Float)

    /** X14U focus loupe: [x, y, w, h, wx0, wy0, wx1, wy1, corner] (viewfinder fractions); null = off. */
    external fun setFocusLoupe(handle: Long, values: FloatArray?, meter: Boolean)

    /** X14U focus meter in the loupe window (relative; < 0 = none yet). */
    external fun focusMeterValue(handle: Long): Float

    /** X14U Focus check (Dec 29): 0 off, 1 measuring (the focus mode has the lens), 2 the lens goes to [diopters]. */
    external fun setFocusSweep(handle: Long, mode: Int, diopters: Float)

    /** Starts a new sharpness reading with the frames from now on. */
    external fun restartFocusSweep(handle: Long)

    /** The reading so far: JSON {camera, detail, spread, frames, reported}; a [label] writes it to the log. */
    external fun focusSweepReading(handle: Long, label: String): String

    /** X14U Night star peaking (Dec 18): on while Night's loupe is open on a sky plan; the lens position asked (D). */
    external fun setStarPeak(handle: Long, on: Boolean, focusD: Float)

    /** The stars under the loupe: JSON {seq, focusD, frames, fit, d0, err, stars: [[u, v, r, colour, compared]]}. */
    external fun starPeakSnapshot(handle: Long): String

    /** X14U Night star focus (Dec 18): M's viewfinder frames up to this long (0 = the usual 1/5 s cap). */
    external fun setViewfinderManualMaxNs(ns: Long)

    external fun setScopePresentationState(
        handle: Long,
        types: IntArray,
        modes: IntArray,
        rotations: IntArray,
        rects: FloatArray
    )

    external fun requestRawStillCapture(
        handle: Long,
        dngOutputFd: Int,
        jpegOutputFd: Int,
        jpegQuality: Int,
        jpegChromaSubsampling: Int,
        pipelineDiagnosticsEnabled: Boolean,
        colorRenderProfile: Int,
        importedLutProfileId: String,
        rendererDisplayName: String,
        demosaicAlgorithm: Int,
        dualAutoContrast: Boolean,
        dualContrastPercent: Float,
        fccSteps: Int,
        lensShadingCorrectionEnabled: Boolean,
        highlightReconstructionEnabled: Boolean,
        deviceRotationDegrees: Int,
        wallClockMillis: Long,
        utcOffsetMinutes: Int,
        deviceMake: String,
        deviceModel: String,
        dngDisplayName: String,
        jpegDisplayName: String,
        distortionCorrectionEnabled: Boolean,
        filmDescription: String?,
        defringeEnabled: Boolean,
        defringeStrength: Float,
        defringeEdgeThreshold: Float,
        defringeLumaFloor: Float,
        // Collapsed denoise spec (see DenoiseConfig.toModesArray /
        // toStrengthsArray): modes[master, waveletScales],
        // strengths[waveletStrength, waveletDetail, waveletLuma].
        denoiseModes: IntArray,
        denoiseStrengths: FloatArray,
        captureRecipe: String = "",
        captureTone: FloatArray? = null,
        captureFilmValues: FloatArray? = null,
        captureFilmEnums: IntArray? = null,
        captureFilmEnabled: Boolean = false,
        ultraHdrEnabled: Boolean = false,
        // Fixed at 95: no UI setting exists yet, StillCaptureCoordinator never
        // forwards a quality. q95 keeps JPEG contours down in sky gradients.
        ultraHdrGainmapQuality: Int = 95,
        dngCompression: Int = 0,
        gps: CaptureGps? = null,
        // {pitch, roll} degrees, NaN roll = absent; null = no reading. See CaptureLevel.toNative.
        level: FloatArray? = null
    ): Long

    external fun pollDngWriteCompletion(handle: Long): String

    external fun stillCaptureHoldsCamera(handle: Long): Boolean
    external fun prewarmStillBuffers(handle: Long, count: Int)
    external fun setStillDevelopPaused(paused: Boolean)
    external fun armPrecapture(handle: Long, maxFrames: Int, intervalMs: Int)
    external fun precaptureHeld(handle: Long): Int
    external fun freezePrecapture(handle: Long): Int
    // Night STAR TRAILS (Dec 17): the running combine beside an ordinary run of long stills.
    external fun trailsArm(frameExposureNs: Long, previewWidth: Int)
    external fun trailsDisarm()
    /** [frames, refused, hot pixels, last add ms]. */
    external fun trailsStatus(): IntArray
    /** [width, height, frames, version, ARGB...] when newer than [sinceVersion], else null. */
    external fun trailsPreview(sinceVersion: Int): IntArray?
    external fun trailsRequestResult(): Boolean
    external fun beginPrecaptureDrain(handle: Long): Int
    external fun endPrecapture(handle: Long)

    external fun pollJpegWriteCompletion(handle: Long): String

    external fun recoverStill(handle: Long, name: String, multiframe: Boolean, dng: Int, merged: Int, jpeg: Int): Long
    external fun runHighlightReplay(handle: Long, inputPath: String): String

    external fun cameraControlSnapshot(handle: Long): String

    /** Read-only camera discovery; no preview handle or open camera is required. */
    external fun cameraVideoCapabilitiesSnapshot(): String

    /** Camera inventory for lens settings (native CameraProbe); does not open any camera. */
    external fun probeCameras(): String

    /** Opens [cameraId] briefly to read default request keys and resolve [names] to tag ids. */
    external fun probeCameraKeys(cameraId: String, names: Array<String>): String

    /** Container orientation from the selected native camera context; -1 means unavailable. */
    external fun videoRotationDegrees(handle: Long, deviceRotationDegrees: Int): Int

    /** Face detections in display-normalized coords as JSON [[x,y,w,h,score],...]. */
    external fun faceDetectionsSnapshot(handle: Long): String

    external fun setExposureMode(handle: Long, mode: Int)

    external fun setManualExposureTimeNs(handle: Long, exposureTimeNs: Long)
    external fun setShutterAngleDegrees(handle: Long, degrees: Double)

    external fun setManualSensitivity(handle: Long, sensitivity: Int)

    external fun setExposureCompensationSteps(handle: Long, steps: Int)

    external fun setWhiteBalanceMode(handle: Long, mode: Int, requestId: Long)

    external fun setWhiteBalanceTempTint(handle: Long, temperatureK: Int, tint: Int, editedAxes: Int, requestId: Long)

    external fun setWhiteBalanceLocked(handle: Long, temperatureK: Int, tint: Int, requestId: Long)

    external fun setSpotAeTarget(handle: Long, active: Boolean, x: Float, y: Float)
    external fun setExposureHeld(handle: Long, held: Boolean)

    external fun setSceneMotion(handle: Long, on: Boolean)

    external fun setFocusMode(handle: Long, mode: Int, x: Float, y: Float, requestId: Long)

    external fun focusAt(handle: Long, x: Float, y: Float, requestId: Long)

    external fun clearTapAf(handle: Long, requestId: Long)

    external fun setManualFocusNormalized(handle: Long, normalized: Float, requestId: Long)

    external fun setQuickToneNativeValue(handle: Long, target: Int, value: Float)

    external fun setColorRenderProfile(handle: Long, profile: Int, importedLutProfileId: String)

    external fun setLookEngineEnabled(handle: Long, enabled: Boolean)
    /** Look engine look: LookSettings.toControls() + the Look LUT's imported profile id ("" = none). */
    external fun setLook(handle: Long, controls: FloatArray, lookLutId: String)

    /** All AgX controls in AgxParameter (native AgxControl) order. */
    external fun setAgxParameters(handle: Long, controls: FloatArray)

    /** X14U: imported LUT strength (0..1, over RAWR NTRL); 1 for other profiles. */
    external fun setLutStrength(handle: Long, strength: Float)

    external fun setTonemapParameters(
        handle: Long,
        exposureEV: Float,
        blackPointEV: Float,
        shadowLiftEV: Float,
        midtoneLiftEV: Float,
        contrast: Float,
        whitePointEV: Float,
        highlightBiasEV: Float,
        saturation: Float,
        vibrance: Float
    )

}
