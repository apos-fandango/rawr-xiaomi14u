package com.rawr.camera.model

enum class ExposureMode(val shortLabel: String) { Auto("A"), Manual("M"), ShutterPriority("S"), IsoPriority("I") }

enum class ExposureParameter { Shutter, Iso, Ev }

enum class ToneParameter {
    Blacks,
    Shadows,
    Contrast,
    Midtones,
    Highlights,
    Whites,
    Saturation,
    Vibrance
}

enum class Orientation { Portrait, Landscape }

enum class CaptureMode { Photo, Video }

/**
 * Viewfinder composition guides. Names are persisted: add, don't rename. Golden spiral and golden triangles have
 * orientation variants (the spiral's eye corner; which diagonal the triangles use).
 */
enum class GridMode {
    Off, Thirds, FourByFour, Cross,
    ThirdsPoints, GoldenRatio, Diagonals,
    GoldenTriangles, GoldenTrianglesMirrored,
    SpiralBottomLeft, SpiralBottomRight, SpiralTopLeft, SpiralTopRight
}

enum class OverlayMode { Peaking, RawHighlights, TonemapShadows, FalseColor }

enum class ScopeType { Waveform, Vectorscope }

/** Waveform scope look; [Histogram] draws the luma measurement as a plain histogram. Names are persisted. */
enum class WaveformMode { Luma, RgbOverlay, Histogram, HistogramRgb }

enum class TargetStatus { Hidden, Settling, Settled, Failed }

enum class FocusMode { Af, AfLock, Mf }

data class NormalizedPoint(val x: Float, val y: Float) {
    fun clamped(margin: Float = .05f) = copy(
        x = x.coerceIn(margin, 1f - margin),
        y = y.coerceIn(margin, 1f - margin)
    )

    companion object {
        val Center = NormalizedPoint(.5f, .5f)
    }
}

/** Face detection box in display-normalized viewfinder coordinates. */
data class FaceDetection(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    /** 1..100, higher is more confident. Strongest first. */
    val score: Int,
    val afTarget: Boolean = false,
    val eyeX: Float? = null,
    val eyeY: Float? = null
)

data class FocusUiState(
    val mode: FocusMode = FocusMode.Af,
    val target: NormalizedPoint = NormalizedPoint.Center,
    val status: TargetStatus = TargetStatus.Settled,
    val selectorOpen: Boolean = false,
    val mfNormalized: Float = .57f,
    /** Live lens position from CaptureResult in diopters; null before first result. */
    val appliedFocusDiopters: Float? = null,
    val backendNativeReadout: String? = null,
    /** X14U (Dec 29): when the tap's hold ends (uptime ms); -1 = until the next tap, 0 = nothing held. */
    val holdEndMs: Long = 0L
)

data class SpotAeUiState(
    val active: Boolean = false,
    val target: NormalizedPoint = NormalizedPoint(.68f, .45f),
    val status: TargetStatus = TargetStatus.Hidden,
    /** When it was put there (System.nanoTime, ms): the exposure needs a moment to react to it. */
    val placedAtMs: Long = 0L,
    /** Put or dragged there by the user: it vibrates when the exposure has settled, as the focus square does. */
    val byTouch: Boolean = true
)

data class ExposureControlState(
    val mode: ExposureMode,
    val requestedShutterId: String,
    val requestedIsoId: String,
    val requestedEvId: String
) {
    companion object {
        fun initial(capabilities: CameraCapabilities) = ExposureControlState(
            mode = ExposureMode.Auto,
            requestedShutterId = capabilities.shutter.initialCandidateId,
            requestedIsoId = capabilities.iso.initialCandidateId,
            requestedEvId = capabilities.ev.initialCandidateId
        )
    }
}

/**
 * A value reported/applied by the camera/application pipeline for the compact monitor.
 * It is intentionally separate from the requested control candidate.
 *
 * [sourceCandidateId] is optional because a backend may report an applied value that does
 * not exactly correspond to one selectable candidate (clamping, AE, camera switch, etc.).
 */
data class AppliedExposureReadout(
    val displayLabel: String,
    val sourceCandidateId: String? = null,
    /** X14U (Dec 15): part of the value is digital gain (ISO past the sensor's real maximum): shown in the accent. */
    val digitalGain: Boolean = false
)

data class ExposureAppliedState(
    val shutter: AppliedExposureReadout?,
    val iso: AppliedExposureReadout?,
    val evOrMeter: AppliedExposureReadout?
) {
    companion object {
        fun initial(capabilities: CameraCapabilities) = ExposureAppliedState(
            shutter = capabilities.shutter.initialCandidate.toAppliedReadout(),
            iso = capabilities.iso.initialCandidate.toAppliedReadout(),
            evOrMeter = capabilities.ev.initialCandidate.toAppliedReadout()
        )

        /** No applied observation is valid for the current camera context yet. */
        fun pending() = ExposureAppliedState(shutter = null, iso = null, evOrMeter = null)
    }
}

private fun ExposureCandidate.toAppliedReadout() = AppliedExposureReadout(
    displayLabel = displayLabel,
    sourceCandidateId = id
)

enum class CaptureSavePhase {
    DngProcessing,
    DngSaved,
    DngFailed,
    JpegProcessing,
    JpegSaved,
    JpegFailed
}

data class PendingCapture(
    val id: Long,
    val jpegEnabled: Boolean,
    val phase: CaptureSavePhase = CaptureSavePhase.DngProcessing,
    val terminal: Boolean = false
)

data class CaptureUiState(
    val capabilities: CameraCapabilities,
    /** Monotonic identity for the active physical-camera/capability context. */
    val cameraContextGeneration: Long = 0L,
    val orientation: Orientation = Orientation.Portrait,
    val captureMode: CaptureMode = CaptureMode.Photo,
    /** X14U video crop: sensor window and recording size (replaces the 1080p / 4K / Open Gate choice). */
    val videoCrop: com.rawr.camera.video.VideoCrop = com.rawr.camera.video.VideoCrop.Default,
    /** Recording frame rate; only 24 and 30 are supported by the native recorder. */
    val videoFps: Int = 30,
    val videoLogEnabled: Boolean = false,
    val jpegEnabled: Boolean = true,
    val dngEnabled: Boolean = true,
    val grid: GridMode = GridMode.Off,
    val exposureControl: ExposureControlState = ExposureControlState.initial(capabilities),
    val exposureApplied: ExposureAppliedState = ExposureAppliedState.initial(capabilities),
    /** Camera2 POST_RAW_SENSITIVITY_BOOST result (100 == 1x); null before first result. */
    val sensitivityBoost: Int? = null,
    /** Long exposure (shutter past the 1/5 s viewfinder): see NativeCameraUiSnapshot. */
    val longExposure: LongExposureUiState = LongExposureUiState(),
    /** Sensor-reported frame rate; null when the HAL hasn't echoed it yet. */
    val rawFps: Double? = null,
    /** Measured viewfinder rate (timestamp-delta EMA); null until settled. */
    val viewfinderFps: Double? = null,
    val blacks: Int = 0,
    val shadows: Int = 0,
    val contrast: Int = 0,
    val midtones: Int = 0,
    val highlights: Int = 0,
    val whites: Int = 0,
    val saturation: Int = 0,
    val vibrance: Int = 0,
    /** Active profile's render exposure in 0.1 EV steps (Tone "Render Exposure"). */
    val renderExposureTenths: Int = 0,
    val selectedLensId: String = capabilities.lenses.first().id,
    val whiteBalanceMode: WhiteBalanceMode = WhiteBalanceMode.Auto,
    val whiteBalanceTemperatureK: Int = WhiteBalanceMode.TEMP_DEFAULT_K,
    val whiteBalanceTint: Int = 0,
    // Native resolves calibrated CCT/tint or the gains fallback. UI uses these
    // values only for display and optimistic entry; no sensor math lives here.
    val autoWhiteBalanceTemperatureK: Int? = null,
    val autoWhiteBalanceTint: Int? = null,
    /**
     * X14U (Dec 21, user): what auto white balance showed when WB went manual (the camera stops measuring then).
     * The tint rail's A goes back to this tint, and the readout marks as set by hand only the part that moved away
     * from it. Null in auto, or when there was no estimate to keep (then both parts count as set by hand).
     */
    val whiteBalanceMeasuredTemperatureK: Int? = null,
    val whiteBalanceMeasuredTint: Int? = null,
    /**
     * X14U (Dec 25, user): the shift on top of auto white balance and its presets, −50..50 each: green (−) to magenta
     * (+) on the tint's scale, blue (−) to amber (+). A white balance set by hand ignores it.
     */
    val whiteBalanceShiftMg: Int = 0,
    val whiteBalanceShiftAb: Int = 0,
    val whiteBalancePanelOpen: Boolean = false,
    /** Auto overlays armed by the user; each renders only while its interaction trigger fires. */
    val armedOverlays: Set<OverlayMode> = emptySet(),
    /** Manual exclusive FalseColor, independent of the auto trigger gates. */
    val falseColorManual: Boolean = false,
    val activeScopes: List<ScopeType> = emptyList(),
    val expandedScope: ScopeType? = null,
    val waveformMode: WaveformMode = WaveformMode.Luma,
    val monitorPanelOpen: Boolean = false,
    /** Film simulation owns the render: the tonemap strip and tone value caches yield to it. */
    val filmSimEnabled: Boolean = false,
    val focus: FocusUiState = FocusUiState(),
    /** Live face detections driving face-priority AF (strongest first). */
    val faceDetections: List<FaceDetection> = emptyList(),
    val spotAe: SpotAeUiState = SpotAeUiState(),
    val pendingCaptures: List<PendingCapture> = emptyList(),
    val thumbnailRevision: Int = 0,
    val captureFlash: Boolean = false,
    /** X14U (Dec 25): photos pressed since the screen started; each one puts the viewfinder's picture on the thumbnail. */
    val capturePresses: Int = 0,
    val controlSurfaceStyle: ControlSurfaceStyle = ControlSurfaceStyle.Basic,
    /** V1 rails vs V2 compact buttons. Presentation-only; persisted via settings. */
    val captureLayout: CaptureControlLayout = CaptureControlLayout.Compact,
    /** Self-timer delay; Off means immediate shutter. Persisted via settings. */
    val selfTimer: com.rawr.camera.settings.model.SelfTimer =
        com.rawr.camera.settings.model.SelfTimer.Off,
    /** Remaining countdown in ms while a self-timer run is active; null when idle. */
    val selfTimerRemainingMs: Long? = null,
    /** Monotonic run id; ticks from a stale run are ignored. */
    val selfTimerRunId: Long = 0L,
    /** X14U Burst: the run while the shutter is held, and the last one's count (gallery stack). */
    val burst: BurstUiState = BurstUiState(),
    /** Mirrors settings experimentalMultiframeEnabled for the V2 shutter-row toggle. */
    val experimentalMultiframeEnabled: Boolean = false,
    /** Active multiframe merge algorithm; names the shutter-row pill. */
    val multiframeAlgorithm: com.rawr.camera.settings.model.MultiframeMergeAlgorithm = com.rawr.camera.settings.model.MultiframeMergeAlgorithm.Rexture,
    /** Post-shutter hold: brackets armed / finished, from native. */
    val bracketHoldOpened: Long = 0L,
    val bracketHoldDone: Long = 0L,
    /** High/Full Res captures acquire RAW after the press, including short exposures. */
    val fullSizeCapture: Boolean = false,
    val fullSizeCapturePending: Boolean = false,
    val fullSizeCaptureSerial: Long = 0,
    val fullSizePressSerial: Long = 0,
    val fullSizeExposurePending: Boolean = false,
    val restoringPreview: Boolean = false,
    /** X14U 3x 50 MP: the viewfinder shows the camera's own processed preview (a small "Camera preview" note). */
    val companionViewfinder: Boolean = false,
    /** Full-size captures the camera returned binned: stills saved at the binned size, bursts taken as a single. */
    val fullSizeBinnedStills: Long = 0L,
    val fullSizeBurstsToSingle: Long = 0L,
    /** Post-shutter capture presses native has not armed yet (hold starts at the press). */
    val bracketHoldPresses: Int = 0,
    /** Photos taken / past their GPU work (merge, render), from native; what is left then is encoding and saving. */
    val stillGpuOpened: Long = 0L,
    val stillGpuDone: Long = 0L,
    /** Photo presses native has not taken over yet. */
    val stillPressesQueued: Int = 0,
    /**
     * X14U (Dec 30, user: Video opened beside a 50 MP merge lost frames): Video is chosen and opens once the photo is
     * past its GPU work ("Finishing photo…"); until then Photo's picture stays live. A photo mode chosen meanwhile
     * ends the wait.
     */
    val videoPending: Boolean = false
) {
    /** A photo is being exposed, or its merge or render still uses the GPU. */
    val photoInWork: Boolean
        get() = stillGpuOpened != stillGpuDone || stillPressesQueued > 0 || longExposure.active || bracketHoldActive

    /** From the shutter press until the post-shutter frames are in: the user should hold still. */
    val bracketHoldActive: Boolean
        get() = (bracketHoldPresses > 0 && (!fullSizeCapture || fullSizeCaptureSerial == fullSizePressSerial)) ||
            bracketHoldOpened != bracketHoldDone || fullSizeExposurePending

}

/** Shutter past the viewfinder cap: captured as its own one-shot exposure, one frame. */
data class LongExposureUiState(
    val deferredNs: Long = 0L,
    val activeNs: Long = 0L,
    /** CLOCK_MONOTONIC (SystemClock.uptimeMillis) ms of the press; -1 none. */
    val startMs: Long = -1L,
    val lastHonored: Int = -1,
    /**
     * Hold the ring fills over (queue estimate + exposure + readout, ms).
     * The started callback can arrive a full exposure late, so the ring runs
     * from the press over this predicted total, corrected to the true total
     * once the sensor timestamp arrives. 0 = fall back to [activeNs].
     */
    val totalMs: Long = 0L,
) {
    val active: Boolean get() = startMs >= 0L && activeNs > 0L
    /**
     * Indeterminate spinner for very short waits (a full-size sensor-switch
     * wait runs at the viewfinder exposure, capped at 1/5 s); real deferred
     * exposures fill the timed ring. 300 ms cleanly separates the two.
     */
    val waiting: Boolean get() = active && activeNs < 300_000_000L

    private val spanMs: Double get() = if (totalMs > 0L) totalMs.toDouble() else activeNs / 1_000_000.0

    fun progressAt(uptimeMs: Long): Float =
        if (startMs < 0L || spanMs <= 0.0) 0f
        else ((uptimeMs - startMs).toDouble() / spanMs).coerceIn(0.0, 1.0).toFloat()

    /** Remaining hold until the user can move; null when inactive. */
    fun remainingMs(uptimeMs: Long): Long? =
        if (!active) null
        else (spanMs - (uptimeMs - startMs).toDouble()).coerceAtLeast(0.0).toLong()
}

/** X14U Burst mode: hold the shutter to shoot at [fps]; frames are saved in the background. */
data class BurstUiState(
    val running: Boolean = false,
    /** Frames native accepted in this run. */
    val shots: Int = 0,
    val fps: Int = 20,
    /** Most frames per run (the ring fills toward it). */
    val limit: Int = 200,
    /** The last finished run's frame count (0: none since entering Burst). */
    val lastCount: Int = 0,
    /** The last run stopped because the save queue was full. */
    val stoppedFull: Boolean = false,
    /** uptimeMillis when the run started (for the measured speed). */
    val startedAtMs: Long = 0L,
    /** Frames from before the press in the last run. */
    val preFrames: Int = 0
)
