package com.rawr.camera.integration

import com.rawr.camera.architecture.*
import com.rawr.camera.model.*
import com.rawr.camera.model.TonemapControlContract
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Production capture-screen application adapter.
 *
 * Kotlin owns only UI/application state and semantic dispatch. Camera legality, Camera2
 * request/result state, AF regions and manual controls are native C++ responsibilities.
 */
class NativeCaptureScreenController(
    private val coordinator: RawPreviewCoordinator,
    private val requestStillCapture: (CaptureOutputFormat) -> Long,
    private val onCaptureQueued: (CaptureOutputFormat) -> Unit = {},
    private val pollStillCompletion: () -> List<StillCaptureCoordinator.CompletionEvent>,
    private val onToneScrubbed: (ToneParameter, Int) -> Unit = { _, _ -> },
    private val onRenderExposureScrubbed: (Int) -> Unit = {},
    private val onAgxControl: (com.rawr.camera.settings.model.AgxParameter, Float?) -> Unit = { _, _ -> },
    private val onCapturePreferencesChanged: (CaptureUiState, CaptureUiState) -> Unit = { _, _ -> },
    private val videoLocked: () -> Boolean = { false },
    private val onRawCpuIngress: () -> Unit = {},
    /** A lens switch was accepted (persisted as the next launch's lens). */
    private val onLensSelected: (String) -> Unit = {},
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val foregroundToken: () -> Any?,
    /** X14U Burst: a run (with its pre-capture frames) was handed to saving. */
    private val onBurstFinished: (BurstRun) -> Unit = {},
    /** X14U long burst (Jan 2, 2027): records (folder, 1 camera frame in N, most frames) into the folder's one file. */
    private val openLongBurst: (String, Int, Int) -> com.rawr.camera.video.RawVideoRecorder = { _, _, _ -> error("No long bursts here") },
    /** A long burst that couldn't start or ended early: why. */
    private val onLongBurstFailed: (String) -> Unit = {},
    /** No accepted photo is being taken or saved, and none holds the camera (its polling frees it). */
    private val stillsIdle: () -> Boolean = { true }
) : CaptureScreenController {
    private val mutableState =
        MutableStateFlow(
            CaptureUiState(
                capabilities = NativeCapabilityProjection.pending(),
                // Empty until native reports the lens it opened.
                selectedLensId = "",
                exposureApplied = ExposureAppliedState.pending(),
                focus = FocusUiState(status = TargetStatus.Hidden)
            )
        )
    override val state: StateFlow<CaptureUiState> = mutableState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private companion object NightConstants {
        /** The 1x at its widest (camera 0, f/1.63 in EXIF). */
        const val NIGHT_F_NUMBER = 1.63
        const val NIGHT_SETTLE_MS = 600L
        /** Dec 13: OIS off and the WB lock settle before a bracket set's first frame. */
        const val BRACKET_SETTLE_MS = 400L
        /** Shutters up to the viewfinder cap run in the viewfinder (no deferred long-exposure burst). */
        const val NIGHT_VIEWFINDER_MAX_S = 0.2
        /** A press during a lens switch waits this long at most for the new lens's first exposure (utalpt 702456a5). */
        const val PRESS_WAIT_FOR_LENS_MS = 3_000L
        /** After the wait for a photo the capture screen has this long to open Video itself (under its blur). */
        const val VIDEO_HANDOVER_MS = 600L
        /** STAR TRAILS: the live build-up's width (1440 x 1080: the viewfinder, and the build-up video at 1080). */
        const val TRAILS_PREVIEW_WIDTH = 1440
        /** STAR TRAILS ends by itself at the red temperature, keeping what it has. */
        const val TRAILS_STOP_TEMP_C = 45f
        /** A frame not in by its exposure plus this is counted lost (three in a row end the run). */
        const val TRAILS_FRAME_MARGIN_MS = 15_000L
    }
    private val captureQueue = StillCaptureDispatchQueue(scope, onCaptureQueued, ::captureStill,
        onRejected = { format, error ->
            if (error != null) android.util.Log.e("RawrCamCapture", "Could not start photo processing", error)
            update {
                it.copy(bracketHoldPresses = maxOf(0, it.bracketHoldPresses - 1),
                    stillPressesQueued = maxOf(0, it.stillPressesQueued - 1))
            }
            capturePresentation.rejected(format.jpeg)
        })
    private val overlayTriggers = OverlayTriggerManager(scope, coordinator::setMonitoringOverlay)
    private val focusRequestIds = java.util.concurrent.atomic.AtomicLong()
    private val snapshotPresentation = NativeCaptureSnapshotPresentation()
    private val whiteBalanceRequestIds = java.util.concurrent.atomic.AtomicLong()
    private val capturePresentation = StillCapturePresentation(scope, ::update)
    private val selfTimer = CaptureSelfTimer(scope, state, ::update, ::enqueueStillCapture, foregroundToken)
    // Once per process: the CPU path is a device/stream property, not a per-frame event.
    private var rawCpuIngressNotified = false

    init {
        // Night's focus view leaves a longer viewfinder cap in native (one value for the app); a new controller starts
        // without it (Dec 18, user: the 1 s viewfinder followed into other modes). Night sets it again when it opens.
        coordinator.setViewfinderManualMaxNs(0L)
        // Native starts on the first lens of its profile; the snapshot's
        // profile lenses then reconcile selectedLensId.
        scope.launch {
            while (isActive) {
                val snapshot = NativeCameraUiSnapshot.parse(coordinator.cameraControlSnapshot())
                if (snapshot != null) {
                    if (snapshot.rawCpuIngress && !rawCpuIngressNotified) {
                        rawCpuIngressNotified = true
                        onRawCpuIngress()
                    }
                    applyNativeSnapshot(snapshot)
                    val focus = state.value.focus
                    overlayTriggers.autofocusStatus(focus.status, focus.mode == FocusMode.Mf)
                    // Astro (Dec 23, user): its manual focus shows peaking only while ★ F (the loupe) is open.
                    overlayTriggers.setManualFocus(focus.mode == FocusMode.Mf && !com.rawr.camera.night.NightRun.hidePeaking)
                }
                updateFaces(NativeCameraUiSnapshot.parseFaces(coordinator.faceDetectionsSnapshot()))

                // Applied exposure is display telemetry, not part of the AE loop.
                // 10 Hz is responsive enough and avoids unnecessary JNI/JSON/UI churn;
                // a bracket hold, a long exposure, or preview recovery polls faster
                // so the shutter ring start/end is shown promptly.
                delay(if (state.value.bracketHoldActive || state.value.restoringPreview ||
                    state.value.longExposure.active) 33 else 100)
                restOffScreen()
            }
        }
        scope.launch {
            while (isActive) {
                captureQueue.poll { capturePresentation.completed(pollStillCompletion()) }
                // A finished capture is only published when this loop sees it: poll fast while one is in flight
                // (the 100 ms idle period added 50 ms on average to every capture), slowly otherwise.
                delay(if (state.value.pendingCaptures.any { !it.terminal }) 15 else 100)
                restOffScreen()
            }
        }
    }

    /**
     * Dec 27: both loops above ran all night behind a dark screen. With no Rawr screen showing they stop, 5 s after
     * the last photo is saved and the camera let go, and go on when a screen is back.
     */
    private suspend fun restOffScreen() {
        fun atWork() = nightJob?.isActive == true || state.value.pendingCaptures.any { !it.terminal } || !stillsIdle()
        if (AppVisibility.visible.value || atWork()) return
        kotlinx.coroutines.withTimeoutOrNull(5_000L) { AppVisibility.awaitVisible() }
        if (!atWork()) AppVisibility.awaitVisible()
    }

    override fun dispatch(action: CaptureAction) {
        if (videoLocked() && (action is SetCaptureMode || action is ToggleVideoLog ||
                action is CycleVideoResolution || action is SetVideoCrop || action is CycleVideoFps)) return
        if (action is SetCaptureMode && waitsForPhoto(action.mode)) return
        if ((action is ScrubTone || action is ScrubRenderExposure || action is SetAgxControl ||
                action is SetRenderExposureTenths) &&
            state.value.captureMode == CaptureMode.Video && state.value.videoLogEnabled) return
        when (action) {
            is PresentationCaptureAction -> dispatchPresentation(action)
            is ApplicationCaptureAction -> dispatchApplication(action)
        }
    }

    private fun dispatchPresentation(action: PresentationCaptureAction) {
        val before = state.value
        update { CaptureReducer.reduce(it, action) }
        if (action is ToggleOverlayArmed || action is ToggleFalseColor ||
            action is RestoreCapturePreferences
        ) {
            syncOverlayArming()
        }
        selfTimer.reconcile()
        if (action is SetCaptureMode || action is CycleVideoFps || action is CycleVideoResolution ||
            action is SetVideoCrop || action is RestoreCapturePreferences) {
            val current = state.value
            coordinator.setVideoMode(current.captureMode == CaptureMode.Video, current.videoFps)
        }
        if (action !is RestoreCapturePreferences && action.isDurableCapturePreference()) {
            onCapturePreferencesChanged(before, state.value)
        }
    }

    // Dec 30 (user: "maybe we should switch only after photo is saved and resources are freed"): Video chosen while a
    // photo is being made waits for the photo's GPU work. A merge's long GPU steps can't be interrupted, so Video opened
    // beside one stuttered (42 viewfinder frames lost, and ten of a recording's first ones). The file is written on the
    // CPU, which costs no frames, so the wait ends before the photo is saved. A lens change doesn't wait.
    private var videoWaitJob: Job? = null

    /** True: the mode is not changed now (Video waits for the photo; or a photo mode ended that wait). */
    private fun waitsForPhoto(mode: CaptureMode): Boolean {
        val current = state.value
        if (mode != CaptureMode.Video) {
            if (!current.videoPending) return false
            endVideoWait()
            update { it.copy(videoPending = false) }
            android.util.Log.i("RawrCamCapture", "VIDEO_WAIT cancelled")
            return true
        }
        if (current.captureMode == CaptureMode.Video) return false
        if (!photoInWork()) {
            endVideoWait()
            return false
        }
        if (current.videoPending) return true
        selfTimer.cancel()
        update { it.copy(videoPending = true) }
        val started = android.os.SystemClock.uptimeMillis()
        android.util.Log.i("RawrCamCapture", "VIDEO_WAIT for the photo: queued=${current.stillPressesQueued} " +
            "gpu=${current.stillGpuOpened - current.stillGpuDone} hold=${current.bracketHoldActive} " +
            "exposing=${current.longExposure.active}")
        videoWaitJob = scope.launch {
            val wait = PhotoWait(LENS_SWITCH_HOLD_WAIT_MS)
            while (true) {
                val now = state.value
                val working = now.stillGpuOpened != now.stillGpuDone || now.stillPressesQueued > 0 ||
                    now.longExposure.active || com.rawr.camera.night.NightRun.run.value != null
                if (wait.over(working, now.bracketHoldActive, android.os.SystemClock.uptimeMillis())) break
                delay(50)
            }
            android.util.Log.i("RawrCamCapture", "VIDEO_WAIT over ms=${android.os.SystemClock.uptimeMillis() - started}")
            // The capture screen opens Video under its blurred picture as soon as it sees this; here if it doesn't.
            delay(VIDEO_HANDOVER_MS)
            if (state.value.videoPending) dispatchPresentation(SetCaptureMode(CaptureMode.Video))
        }
        return true
    }

    private fun photoInWork(): Boolean = state.value.photoInWork || com.rawr.camera.night.NightRun.run.value != null

    private fun endVideoWait() {
        videoWaitJob?.cancel()
        videoWaitJob = null
    }

    /** While Video waits for a photo the shutter takes no other one; what it stops (a long run) it still stops. */
    private fun shutterRests(): Boolean = state.value.videoPending && !LongBurstRun.active.value &&
        com.rawr.camera.night.NightRun.run.value == null

    private fun dispatchApplication(action: ApplicationCaptureAction) {
        when (action) {
            is SetExposureMode -> {
                setExposureMode(action.mode)
            }

            is SetWhiteBalanceMode -> {
                setWhiteBalanceMode(action.mode)
            }

            is SetWhiteBalanceTempTint -> {
                setWhiteBalanceTempTint(action.temperatureK, action.tint)
            }

            is LockWhiteBalance -> {
                lockWhiteBalance(action.temperatureK, action.tint, action.hold)
            }

            is com.rawr.camera.architecture.SetWhiteBalanceShift -> {
                update { CaptureTransitions.setWhiteBalanceShift(it, action.mg, action.ab) }
                pushWhiteBalanceShift(whiteBalanceHeld)
            }

            is SetExposureCandidate -> {
                setExposureCandidate(action)
            }

            is SyncToneControls -> {
                update {
                    it.copy(
                        blacks = action.blacks.coerceIn(-100, 100),
                        shadows = action.shadows.coerceIn(-100, 100),
                        contrast = action.contrast.coerceIn(-100, 100),
                        midtones = action.midtones.coerceIn(-100, 100),
                        highlights = action.highlights.coerceIn(-100, 100),
                        whites = action.whites.coerceIn(-100, 100),
                        saturation = action.saturation.coerceIn(-100, 100),
                        vibrance = action.vibrance.coerceIn(-100, 100),
                        renderExposureTenths = action.renderExposureTenths.coerceIn(
                            TonemapControlContract.EXPOSURE_MIN_TENTHS,
                            TonemapControlContract.EXPOSURE_MAX_TENTHS
                        )
                    )
                }
            }

            // Persisted by CaptureViewModel; LiveTonemapState applies it natively.
            is SetAgxControl -> onAgxControl(action.parameter, action.value)

            is SetRenderExposureTenths ->
                dispatchApplication(ScrubRenderExposure(action.tenths - state.value.renderExposureTenths))

            is ScrubRenderExposure -> {
                val next = CaptureTransitions.scrubRenderExposure(state.value, action.deltaTenths)
                mutableState.value = next
                // Persisted by CaptureViewModel; the settings publish applies the
                // complete ImageToneState to TonemapEngine.
                onRenderExposureScrubbed(next.renderExposureTenths)
            }

            is ScrubTone -> {
                val next = CaptureTransitions.scrubTone(state.value, action.target, action.delta)
                mutableState.value = next
                val value = next.toneValueFor(action.target)
                // Preserve the low-latency native shortcut for the two original quick controls.
                // All parameters are persisted/published by CaptureViewModel, which applies the
                // complete ImageToneState atomically to TonemapEngine.
                when (action.target) {
                    ToneParameter.Shadows -> {
                        coordinator.setQuickToneNativeValue(
                            0,
                            TonemapControlContract.shadowNativeFromUi(value.toFloat())
                        )
                    }

                    ToneParameter.Highlights -> {
                        coordinator.setQuickToneNativeValue(
                            1,
                            TonemapControlContract.highlightNativeFromUi(value.toFloat())
                        )
                    }

                    else -> {
                        Unit
                    }
                }
                onToneScrubbed(action.target, value)
                if (action.target == ToneParameter.Shadows || action.target == ToneParameter.Blacks) {
                    overlayTriggers.pulseShadow()
                }
            }

            is SelectLens -> {
                selectLens(action.id)
            }

            is SetManualFocus -> {
                setManualFocus(action.normalized)
            }

            is ApplyCameraCapabilities -> {
                Unit
            }

            // Native snapshots are the only production capability authority.
            is FocusAt -> {
                focusAt(action.point)
            }

            Refocus -> {
                focusAt(state.value.focus.target)
            }

            ClearAutofocus -> {
                clearAutofocus()
            }

            is SetFocusMode -> {
                setFocusMode(action.mode)
            }

            is com.rawr.camera.architecture.HoldExposure -> coordinator.setExposureHeld(action.held)

            LockFocusInPlace -> {
                lockFocusInPlace()
            }

            is com.rawr.camera.architecture.TapFocusAt -> {
                if (state.value.focus.mode == FocusMode.AfLock) setFocusMode(FocusMode.Af)
                focusAt(action.point)
            }

            com.rawr.camera.architecture.CenterFocusPoint -> update(CaptureTransitions::centerFocusPoint)

            is com.rawr.camera.architecture.LockFocusAt -> {
                lockFocusAt(action.point)
            }

            is ActivateSpotAe -> {
                if (state.value.exposureControl.mode == ExposureMode.Auto) {
                    update { CaptureTransitions.beginSpotAe(it, action.point, action.byTouch) }
                    coordinator.setSpotAeTarget(true, action.point.x, action.point.y)
                }
            }

            is MoveSpotAe -> {
                if (state.value.exposureControl.mode == ExposureMode.Auto && state.value.spotAe.active) {
                    update { CaptureTransitions.moveSpotAe(it, action.point) }
                    coordinator.setSpotAeTarget(true, action.point.x, action.point.y)
                }
            }

            FinishSpotAeMove -> {
                if (state.value.exposureControl.mode == ExposureMode.Auto && state.value.spotAe.active) {
                    val target = state.value.spotAe.target
                    coordinator.setSpotAeTarget(true, target.x, target.y)
                }
            }

            CancelSpotAe -> {
                update(CaptureTransitions::cancelSpotAe)
                coordinator.setSpotAeTarget(false, 0.5f, 0.5f)
            }

            TriggerCapture -> if (!shutterRests()) {
                // Dec 14 (user: a 30-frame Rexture at 30 s on 3.2x, no way to stop it): a press while a long-exposure
                // merge is taking its frames stops it; the frames already in are merged (as Night's stop does).
                if (LongBurstRun.active.value) scope.launch(Dispatchers.IO) {
                    val stopped = coordinator.stopLongExposureBurst()
                    android.util.Log.i("RawrCamCapture", "LONG_BURST_STOP by shutter stopped=$stopped")
                    if (stopped) LongBurstRun.active.value = false
                } else if (state.value.exposureApplied.shutter == null) {
                    // From Paulo's 17U fork (utalpt 702456a5, Dec 19): a press while the camera switches lenses (no
                    // exposure from the new lens yet) was taken on the closing camera and lost without a word. It now
                    // waits for the new lens's first exposure (up to 3 s), then goes as usual.
                    scope.launch {
                        val started = android.os.SystemClock.uptimeMillis()
                        while (state.value.exposureApplied.shutter == null &&
                            android.os.SystemClock.uptimeMillis() - started < PRESS_WAIT_FOR_LENS_MS) delay(30L)
                        android.util.Log.i("RawrCamCapture", "CAPTURE_PRESS_DEFERRED waitedMs=" +
                            "${android.os.SystemClock.uptimeMillis() - started} ready=${state.value.exposureApplied.shutter != null} " +
                            "lens=${state.value.selectedLensId}")
                        selfTimer.trigger()
                    }
                } else selfTimer.trigger()
            }

            com.rawr.camera.architecture.TriggerCaptureNow -> {
                foregroundToken()?.let { enqueueStillCapture(it) }
            }

            is StartBurst -> if (!shutterRests()) startBurst(action)
            is com.rawr.camera.architecture.PreviewBracketFrame -> previewBracket(action.ev)
            is StartNight -> if (!shutterRests()) startNight(action)
            StopNight -> stopNight()
            is com.rawr.camera.architecture.NightFocusView -> nightFocusView(action.plan)
            is SetFlashMode -> {
                com.rawr.camera.flash.FlashSettings.applied = action.mode
                coordinator.setFlashMode(action.mode)
            }
            StopBurst -> stopBurst()
            is SyncBurstLastCount -> {
                if (!state.value.burst.running) update { it.copy(burst = it.burst.copy(lastCount = action.count)) }
            }
            EndBurstMode -> {
                stopBurst()
                coordinator.setStillDevelopPaused(false)
                com.rawr.camera.storage.CaptureFileNames.endBurst()
                update { it.copy(burst = it.burst.copy(lastCount = 0, stoppedFull = false)) }
            }
        }
    }

    private fun PresentationCaptureAction.isDurableCapturePreference(): Boolean = when (this) {
        CycleOutputFormat, ToggleWaveformMode -> true
        is ToggleOverlayArmed, is ToggleFalseColor, is ToggleScope, is SetGrid, is SetSingleScope -> true
        ToggleFilmSim, ToggleMultiframe -> true
        is SetCaptureLayout -> true
        is SetCaptureMode, CycleVideoResolution, is SetVideoCrop, CycleVideoFps, ToggleVideoLog -> true
        CycleSelfTimer, is SetCaptureSelfTimer -> true
        else -> false
    }

    private fun syncOverlayArming() {
        overlayTriggers.setArmed(state.value.armedOverlays)
        overlayTriggers.setFalseColor(state.value.falseColorManual)
    }

    private fun setExposureMode(mode: ExposureMode) {
        if (mode !in state.value.capabilities.supportedExposureModes) return
        // Native camera state is authoritative for mode acceptance. The next
        // snapshot performs the UI transition only after Camera2/RAW-AE ownership
        // accepted the requested semantic mode.
        coordinator.setExposureMode(mode.ordinal)
    }

    private fun setWhiteBalanceMode(mode: WhiteBalanceMode) {
        val current = state.value
        val next = CaptureTransitions.requestWhiteBalanceMode(current, mode)
        if (next == current) return
        val requestId = whiteBalanceRequestIds.incrementAndGet()
        if (mode == WhiteBalanceMode.ManualTempTint) pushWhiteBalanceShift(false)
        update {
            if (mode == WhiteBalanceMode.ManualTempTint) CaptureTransitions.requestWhiteBalanceMode(it, mode)
            else CaptureTransitions.trackWhiteBalanceMeasured(it,
                CaptureTransitions.snapWhiteBalanceDisplayToMode(it, mode, it.whiteBalanceTemperatureK, it.whiteBalanceTint))
        }
        coordinator.setWhiteBalanceMode(mode.awbValue, requestId)
    }

    private fun setWhiteBalanceTempTint(temperatureK: Int, tint: Int) {
        val current = state.value
        val next = CaptureTransitions.setWhiteBalanceTempTint(current, temperatureK, tint)
        if (next == current) return
        // Report gesture intent against what the user saw, not the native
        // request coordinate. Native seeds the untouched axis from live AWB.
        val editedAxes = if (current.whiteBalanceMode == WhiteBalanceMode.ManualTempTint) 3 else
            (if (temperatureK != current.whiteBalanceTemperatureK) 1 else 0) or
                (if (tint != current.whiteBalanceTint) 2 else 0)
        val requestId = whiteBalanceRequestIds.incrementAndGet()
        pushWhiteBalanceShift(false)
        update { CaptureTransitions.setWhiteBalanceTempTint(it, temperatureK, tint) }
        coordinator.setWhiteBalanceTempTint(temperatureK, tint, editedAxes, requestId)
    }

    // X14U (Dec 25): whether the manual white balance running is auto's, held for a set or a take (it keeps the shift).
    private var whiteBalanceHeld = false

    private fun pushWhiteBalanceShift(held: Boolean) {
        whiteBalanceHeld = held
        coordinator.setWhiteBalanceShift(state.value.whiteBalanceShiftMg, state.value.whiteBalanceShiftAb, held)
    }

    private fun lockWhiteBalance(temperatureK: Int, tint: Int, hold: Boolean = false) {
        val current = state.value
        val next = CaptureTransitions.lockWhiteBalance(current, temperatureK, tint)
        if (next == current) return
        pushWhiteBalanceShift(hold)
        val requestId = whiteBalanceRequestIds.incrementAndGet()
        update { CaptureTransitions.lockWhiteBalance(it, temperatureK, tint) }
        coordinator.setWhiteBalanceLocked(temperatureK, tint, requestId)
    }

    private fun setExposureCandidate(action: SetExposureCandidate) {
        val p = snapshotPresentation.exposureProjectionFor(state.value) ?: return
        when (action.parameter) {
            ExposureParameter.Iso -> {
                p.isoValues[action.candidateId]?.let(coordinator::setManualSensitivity)
            }

            ExposureParameter.Shutter -> {
                p.shutterAnglesDeg[action.candidateId]?.let(coordinator::setShutterAngleDegrees)
                    ?: p.shutterValuesNs[action.candidateId]?.let(coordinator::setManualExposureTimeNs)
            }

            ExposureParameter.Ev -> {
                p.evSteps[action.candidateId]?.let(coordinator::setExposureCompensationSteps)
            }
        } ?: return
        update { CaptureTransitions.requestExposureCandidate(it, action.parameter, action.candidateId) }
        overlayTriggers.pulseRawHighlight()
    }

    // A lens tapped while a photo's frames are still coming in ("Hold still": a full-size burst of the 50 MP lenses,
    // HDR+ Bracketed's post-shutter frames) waits for them. Switching at once closed the camera under the burst: the
    // photo was lost ("Full-resolution acquisition failed") and the hold never ended, so the shutter kept spinning.
    // At most 5 s, so a hold that never ends cannot keep the lens.
    @Volatile private var pendingLensId: String? = null
    private var pendingLensJob: Job? = null

    private fun selectLens(lensId: String) {
        if (state.value.bracketHoldActive) {
            pendingLensId = lensId
            if (pendingLensJob?.isActive != true) {
                pendingLensJob = scope.launch {
                    val deadline = android.os.SystemClock.uptimeMillis() + LENS_SWITCH_HOLD_WAIT_MS
                    while (state.value.bracketHoldActive && android.os.SystemClock.uptimeMillis() < deadline) delay(50)
                    pendingLensId?.let {
                        pendingLensId = null
                        selectLensNow(it)
                    }
                }
            }
            return
        }
        pendingLensId = null
        selectLensNow(lensId)
    }

    private fun selectLensNow(lensId: String) {
        if (state.value.capabilities.lenses
                .none { it.id == lensId }
        ) {
            return
        }
        snapshotPresentation.invalidate()
        // Invalidate pending gestures and acknowledge their clear before the
        // new lens is selected. Older tap snapshots cannot reopen its box.
        coordinator.clearFocus(focusRequestIds.incrementAndGet())
        selfTimer.cancel()
        update { current ->
            val pending = CaptureTransitions.applyCameraCapabilities(
                current, NativeCapabilityProjection.pending(current.capabilities.lenses)
            )
            CaptureTransitions.selectLens(pending, lensId).copy(
                exposureApplied = ExposureAppliedState.pending(),
                sensitivityBoost = null,
                rawFps = null,
                viewfinderFps = null,
                faceDetections = emptyList(),
                focus =
                    pending.focus.copy(
                        status = TargetStatus.Hidden,
                        appliedFocusDiopters = null,
                        backendNativeReadout = null
                    )
            )
        }
        coordinator.selectLens(lensId)
        onLensSelected(lensId)
    }

    private fun focusAt(point: NormalizedPoint) {
        if (!state.value.capabilities.tapAfSupported) return
        val p = point.clamped(0f)
        val requestId = focusRequestIds.incrementAndGet()
        update { CaptureTransitions.beginAutofocus(it, p) }
        overlayTriggers.autofocusStart()
        coordinator.focusAt(p.x, p.y, requestId)
    }

    /**
     * Back to full auto (retap on the box / auto-dismiss / Af entry): hides
     * the box and drops the native tap region + trigger so continuous AF
     * meters the full frame again.
     */
    private fun clearAutofocus() {
        val requestId = focusRequestIds.incrementAndGet()
        update(CaptureTransitions::clearAutofocus)
        overlayTriggers.autofocusCancel()
        coordinator.clearFocus(requestId)
    }

    /** Face boxes are ephemeral display data: replace when changed, never accumulate. */
    private fun updateFaces(faces: List<FaceDetection>) {
        if (state.value.faceDetections != faces) {
            update { it.copy(faceDetections = faces) }
        }
    }

    /** AF-L at the lens's current distance: the native side gets no focus point (-1, -1), so it doesn't scan. */
    private fun lockFocusInPlace() {
        val state = state.value
        if (!state.capabilities.tapAfSupported || state.focus.mode == FocusMode.AfLock) return
        val requestId = focusRequestIds.incrementAndGet()
        coordinator.setFocusMode(1, -1f, -1f, requestId)
        update { NativeFocusPresentation.requestMode(it, FocusMode.AfLock) }
    }

    /** AF-L at a point (viewfinder long press): the native side scans there, then holds the distance it found. */
    private fun lockFocusAt(point: NormalizedPoint) {
        if (!state.value.capabilities.tapAfSupported) return
        val p = point.clamped(0f)
        val requestId = focusRequestIds.incrementAndGet()
        update { CaptureTransitions.beginAutofocus(NativeFocusPresentation.requestMode(it, FocusMode.AfLock), p) }
        overlayTriggers.autofocusStart()
        coordinator.setFocusMode(1, p.x, p.y, requestId)
    }

    private fun setFocusMode(mode: FocusMode) {
        val state = state.value
        if (mode == FocusMode.Mf && !state.capabilities.manualFocus.supported) return
        if (mode == FocusMode.AfLock && !state.capabilities.tapAfSupported) return
        val requestId = focusRequestIds.incrementAndGet()
        val nativeMode =
            when (mode) {
                FocusMode.Af -> 0
                FocusMode.AfLock -> 1
                FocusMode.Mf -> 2
            }
        val target = state.focus.target.clamped(0f)
        coordinator.setFocusMode(nativeMode, target.x, target.y, requestId)
        if (mode == FocusMode.AfLock) overlayTriggers.autofocusStart()
        update { NativeFocusPresentation.requestMode(it, mode) }
    }

    private fun setManualFocus(normalized: Float) {
        if (!state.value.capabilities.manualFocus.supported) return
        val requestId = focusRequestIds.incrementAndGet()
        update { NativeFocusPresentation.requestManualFocus(it, normalized) }
        coordinator.setManualFocusNormalized(normalized, requestId)
        overlayTriggers.pulsePeakManual()
    }

    private fun enqueueStillCapture(token: Any) {
        // A timed run saves in Burst's format (TimedBurstSettings.runFormat); a RAW-only lens stays RAW.
        val format = (trailsFormatOverride ?: com.rawr.camera.burst.TimedBurstSettings.runFormat)
            ?.let { if (state.value.capabilities.dngOnly) CaptureOutputFormat.Dng else it }
            ?: CaptureOutputFormat.from(state.value.dngEnabled, state.value.jpegEnabled, state.value.capabilities.dngOnly)
        // Hold starts at the press; the capture serial hands ownership to native when submission begins.
        if (state.value.fullSizeCapture) update { it.copy(bracketHoldPresses = it.bracketHoldPresses + 1, fullSizePressSerial = it.fullSizeCaptureSerial) }
        update { it.copy(stillPressesQueued = it.stillPressesQueued + 1) }
        capturePresentation.pressed()
        captureQueue.enqueue(format) { foregroundToken() === token }
    }

    private fun captureStill(format: CaptureOutputFormat) {
        val burstFrame = burstWaiting.get() > 0
        val nativeRequestId = try {
            requestStillCapture(format)
        } catch (error: RuntimeException) {
            android.util.Log.e("RawrCamCapture", "Capture preparation failed", error)
            0L
        } finally {
            settleBracketHoldPress()
        }
        if (burstFrame) {
            burstWaiting.decrementAndGet()
            if (nativeRequestId == 0L) {
                // The save queue (memory or storage budget) is full: the run ends here.
                burstRefused.set(true)
            } else {
                update { it.copy(burst = it.burst.copy(shots = it.burst.shots + 1)) }
            }
        }
        if (nativeRequestId == 0L) {
            // A Night run stopped before its second frame is a cancel, not a failure.
            if (!burstFrame && !com.rawr.camera.night.NightRun.takeCancelled()) capturePresentation.rejected(format.jpeg)
            return
        }
        capturePresentation.accepted(nativeRequestId, format)
        watchLongBurst()
    }

    // Dec 14: while a long-exposure merge takes its frames (shutter past the viewfinder cap, several frames), the
    // shutter is a stop button (LongBurstRun). Polled from the press until the burst ends.
    private var longBurstWatch: Job? = null
    private fun watchLongBurst() {
        if (longBurstWatch?.isActive == true) return
        longBurstWatch = scope.launch(Dispatchers.IO) {
            val until = android.os.SystemClock.uptimeMillis() + 3_000L
            var seen = false
            while (true) {
                val active = coordinator.longExposureBurstActive()
                LongBurstRun.active.value = active
                if (active) seen = true
                else if (seen || android.os.SystemClock.uptimeMillis() > until) break
                delay(250L)
            }
            LongBurstRun.active.value = false
        }
    }

    // ---- X14U Night (Dec 4) ----------------------------------------------------------------------------------
    // The press plans the shot from the viewfinder's own exposure (NightPlanner), sets that shutter and ISO
    // manually, and takes one merged still of the planned frame count: a shutter past the viewfinder cap goes
    // through the long-exposure burst (prepareLongExposureBurst), so the frames are taken after the press. When
    // the frames are in, the exposure goes back to auto.
    private var nightJob: Job? = null

    // Night sky plans before the run (Dec 17, user: Auto's viewfinder stays dark under the stars, EV or not; Burst at
    // M 10 s showed them): the camera runs the plan's frame exposure as M (viewfinder cap at raised ISO + the deficit
    // as gain, SessionFrameCallbacks::postGainFor); the controls keep showing the mode's own exposure. A run sets its
    // own exposure and puts the mode's back; the screen asks again after it.
    private var nightFocusViewOn = false
    // Daylight guard (Dec 23, user: in daylight a sky plan's viewfinder is white and blinding): while the plan drives
    // the viewfinder, the scene's middle brightness is read from the frames (the Astro probe's meter) and turned into
    // what the plan's exposure shows (median vs clip, plus the plan's exposure over the frame's). Over -0.5 EV of clip
    // for ~1 s: the viewfinder goes to auto ("too bright for the night sky"); under -2 EV for ~1 s (dusk, the stars):
    // back to the plan. The shot itself is unchanged.
    private var nightGuardJob: Job? = null
    private var nightGuardPlan: com.rawr.camera.night.NightPlan? = null
    // STAR VIEW AUTO (Dec 23, user: white for 2 s on entering in daylight, then a slow auto exposure): AUTO starts on the
    // normal view and goes to the star view only once the guard has seen the scene dark (under -2 EV for ~1 s).
    @Volatile private var skyDark = false

    private fun nightGuard(plan: com.rawr.camera.night.NightPlan?) {
        if (plan == nightGuardPlan && nightGuardJob?.isActive == true) return
        nightGuardJob?.cancel()
        nightGuardPlan = plan
        skyDark = false
        if (plan == null) {
            com.rawr.camera.night.NightRun.setDaylightView(false)
            if (nightJob?.isActive != true) coordinator.setNightProbeActive(false)
            return
        }
        nightGuardJob = scope.launch {
            var over = 0
            var under = 0
            while (true) {
                delay(250L)
                AppVisibility.awaitVisible()
                if (nightJob?.isActive == true || com.rawr.camera.night.NightRun.run.value != null) {
                    over = 0; under = 0
                    continue
                }
                coordinator.setNightProbeActive(true)
                val j = runCatching { org.json.JSONObject(coordinator.nightProbe()) }.getOrNull() ?: continue
                if (!j.optBoolean("valid") || j.optDouble("ageMs") > 1_500.0) continue
                // No same-frame check by value: a white (clipped) view reads the same every frame (user, Dec 23).
                val key = j.optDouble("keyEv")
                val frameExposure = j.optDouble("shutterNs") / 1e9 * j.optDouble("iso")
                if (!(frameExposure > 0.0)) continue
                val shot = com.rawr.camera.night.NightPlanner.plan(plan, com.rawr.camera.night.NightSettings.timeS.value,
                    NIGHT_F_NUMBER, 0.1, 100, state.value.selectedLensId)
                val planExposure = shot.frameShutterS * shot.iso
                // The median's place under the clip as the plan would show it.
                val shown = key - j.optDouble("clipEv") + kotlin.math.ln(planExposure / frameExposure) / kotlin.math.ln(2.0)
                val daylight = com.rawr.camera.night.NightRun.daylightView.value
                // Dark enough: AUTO's star view (once; it stays until the scene goes too bright, then the daylight
                // branch below brings it back at dusk).
                if (!skyDark && !daylight) {
                    under = if (shown < -2.0) under + 1 else 0
                    if (under >= 4) {
                        under = 0
                        skyDark = true
                        android.util.Log.i("RawrNight", "NIGHT_SKY_DARK plan=$plan shown=${"%.2f".format(java.util.Locale.ROOT, shown)}EV " +
                            "starView=${com.rawr.camera.night.NightSettings.starView}")
                        if (com.rawr.camera.night.NightSettings.starView == com.rawr.camera.night.NightSettings.StarView.Auto)
                            applyNightFocusView(plan)
                    }
                }
                if (!daylight) {
                    over = if (shown > -0.5) over + 1 else 0
                    if (over >= 4) {
                        over = 0
                        skyDark = false
                        com.rawr.camera.night.NightRun.setDaylightView(true)
                        // STAR VIEW (Dec 23): only AUTO follows the light; ON keeps the star view, OFF is on auto already.
                        if (com.rawr.camera.night.NightSettings.starView == com.rawr.camera.night.NightSettings.StarView.Auto)
                            autoNightView()
                        android.util.Log.i("RawrNight", "NIGHT_DAYLIGHT on plan=$plan shown=${"%.2f".format(java.util.Locale.ROOT, shown)}EV " +
                            "starView=${com.rawr.camera.night.NightSettings.starView}")
                    }
                } else {
                    under = if (shown < -2.0) under + 1 else 0
                    if (under >= 4) {
                        under = 0
                        skyDark = true
                        com.rawr.camera.night.NightRun.setDaylightView(false)
                        android.util.Log.i("RawrNight", "NIGHT_DAYLIGHT off plan=$plan shown=${"%.2f".format(java.util.Locale.ROOT, shown)}EV " +
                            "starView=${com.rawr.camera.night.NightSettings.starView}")
                        if (com.rawr.camera.night.NightSettings.starView == com.rawr.camera.night.NightSettings.StarView.Auto)
                            applyNightFocusView(plan)
                    }
                }
            }
        }
    }

    private fun nightFocusView(plan: com.rawr.camera.night.NightPlan?) {
        if (nightJob?.isActive == true || com.rawr.camera.night.NightRun.run.value != null) return
        nightGuard(plan)
        if (plan == null) { clearNightFocusView(); return }
        val view = com.rawr.camera.night.NightSettings.starView
        // STAR VIEW (Dec 23, user): OFF, or AUTO while too bright for the night sky: a normal (auto) viewfinder. The
        // guard keeps reading the light either way (the plan line's TOO BRIGHT), and AUTO goes back by itself at dusk.
        if (view == com.rawr.camera.night.NightSettings.StarView.Off ||
            (view == com.rawr.camera.night.NightSettings.StarView.Auto && (!skyDark || com.rawr.camera.night.NightRun.daylightView.value))) {
            autoNightView()
            return
        }
        applyNightFocusView(plan)
    }

    /** Astro's normal viewfinder (STAR VIEW off, or AUTO in daylight); leaving the mode still puts its exposure back. */
    private fun autoNightView() {
        coordinator.setViewfinderManualMaxNs(0L)
        coordinator.setExposureMode(ExposureMode.Auto.ordinal)
        nightFocusViewOn = true
        android.util.Log.i("RawrNight", "NIGHT_FOCUS_VIEW auto starView=${com.rawr.camera.night.NightSettings.starView}")
    }

    private fun applyNightFocusView(plan: com.rawr.camera.night.NightPlan) {
        run {
            val shot = com.rawr.camera.night.NightPlanner.plan(plan, com.rawr.camera.night.NightSettings.timeS.value,
                NIGHT_F_NUMBER, 0.1, 100, state.value.selectedLensId)
            // Star focus (Dec 18): the viewfinder's frame time while focusing, picked in the exposure row (VF: 1/10,
            // 1/5, 1/2, 1 s; default 1/5). Star peaking sums the frames since the lens last moved (up to 1.6 s).
            // `adb shell setprop debug.rawr.star_view_ms N` overrides it (100 … 1000).
            val asked = com.rawr.camera.integration.DebugProps.int("debug.rawr.star_view_ms", 0)
            val viewMs = (if (asked > 0) asked else com.rawr.camera.night.NightSettings.focusViewMs).coerceIn(100, 1000)
            coordinator.setViewfinderManualMaxNs(viewMs * 1_000_000L)
            coordinator.setExposureMode(ExposureMode.Manual.ordinal)
            coordinator.setManualExposureTimeNs((shot.frameShutterS * 1e9).toLong())
            coordinator.setManualSensitivity(shot.iso)
            nightFocusViewOn = true
            android.util.Log.i("RawrNight", "NIGHT_FOCUS_VIEW on plan=$plan ${shot.frameShutterS}s iso${shot.iso} view=${viewMs}ms")
        }
    }

    private fun clearNightFocusView() {
        run {
            // Always cleared (Dec 18, user: the 1 s viewfinder followed into other modes): the cap is one value for the
            // whole app, and a controller made again (back from the viewer) starts with nightFocusViewOn false.
            coordinator.setViewfinderManualMaxNs(0L)
            if (!nightFocusViewOn) return
            nightFocusViewOn = false
            val current = state.value
            val mode = current.exposureControl.mode
            coordinator.setExposureMode(mode.ordinal)
            if (mode != ExposureMode.Auto) snapshotPresentation.exposureProjectionFor(current)?.let { p ->
                p.shutterValuesNs[current.exposureControl.requestedShutterId]?.let(coordinator::setManualExposureTimeNs)
                p.isoValues[current.exposureControl.requestedIsoId]?.let(coordinator::setManualSensitivity)
            }
            android.util.Log.i("RawrNight", "NIGHT_FOCUS_VIEW off mode=$mode")
        }
    }

    private fun stopNight() {
        val run = com.rawr.camera.night.NightRun.run.value ?: return
        if (run.acquired || run.stopping) return
        com.rawr.camera.night.NightRun.stopping()
        // STAR TRAILS: the run loop sees it, lets the frame in flight finish and saves what it has.
        if (com.rawr.camera.night.NightRun.trailsFrames) return
        // Not handed to the capture yet (the settle wait): end the run here, no photo.
        if (!nightEnqueued) {
            android.util.Log.i("RawrNight", "NIGHT_STOP before the capture: cancelled")
            nightJob?.cancel()
            return
        }
        scope.launch(Dispatchers.IO) {
            // The capture may not have armed its burst yet (queued): try until it has, or the run is over.
            var stopped = coordinator.stopLongExposureBurst()
            while (!stopped) {
                val r = com.rawr.camera.night.NightRun.run.value
                if (r == null || r.acquired) break
                delay(100L)
                stopped = coordinator.stopLongExposureBurst()
            }
            android.util.Log.i("RawrNight", "NIGHT_STOP stopped=$stopped")
        }
    }

    /**
     * Astro's probe (Dec 9): waits (up to 3 s; up to 10 s for the first, Dec 26 from Paulo Gonçalves' Rawr 17U: after
     * a stopped run the viewfinder was still coming back, and a moonlit sky was shot at the dark sky's ISO) for two
     * viewfinder frames at the plan's viewfinder exposure (1/5 s, ISO raised), reads the second's scene median and
     * replans with it. The plan as it was when no reading comes.
     */
    private suspend fun astroProbe(shot: com.rawr.camera.night.NightShot, timeS: Int): com.rawr.camera.night.NightShot {
        coordinator.setNightProbeActive(true)
        try {
            val started = android.os.SystemClock.uptimeMillis()
            var seen = 0
            var last: org.json.JSONObject? = null
            var lastKey = Double.NaN
            while (android.os.SystemClock.uptimeMillis() - started < if (seen == 0) 10_000L else 3_000L) {
                delay(100L)
                val j = runCatching { org.json.JSONObject(coordinator.nightProbe()) }.getOrNull() ?: continue
                if (!j.optBoolean("valid")) continue
                val shutterS = j.optDouble("shutterNs") / 1e9
                // A frame at the viewfinder's cap (the plan's own exposure runs only on capture).
                if (kotlin.math.abs(shutterS - NIGHT_VIEWFINDER_MAX_S) > 0.02) continue
                val key = j.optDouble("keyEv")
                if (key == lastKey) continue  // the same frame again
                lastKey = key
                last = j
                if (++seen >= 2) break
            }
            val j = last ?: run {
                android.util.Log.i("RawrNight", "NIGHT_PROBE none (no viewfinder frame at the plan): plan kept")
                return shot
            }
            val target = com.rawr.camera.integration.DebugProps.int("debug.rawr.astro_target", -1)
                .takeIf { it in 1..50 }?.let { it / 100.0 } ?: com.rawr.camera.night.NightPlanner.ASTRO_SKY_TARGET
            val keyRel = j.optDouble("keyEv") - j.optDouble("clipEv")
            val (out, predicted) = com.rawr.camera.night.NightPlanner.astroForProbe(
                shot, timeS, j.optDouble("shutterNs") / 1e9, j.optDouble("iso"), keyRel, target)
            android.util.Log.i("RawrNight", "NIGHT_PROBE shutter=${j.optDouble("shutterNs") / 1e9}s iso=${j.optDouble("iso")} " +
                "key=${"%.2f".format(java.util.Locale.ROOT, keyRel)}EV p90=${"%.2f".format(java.util.Locale.ROOT, j.optDouble("p90Ev") - j.optDouble("clipEv"))}EV " +
                "frames=$seen predicted=${"%.4f".format(java.util.Locale.ROOT, predicted)} target=$target -> " +
                "${out.frames} x ${out.frameShutterS}s iso${out.iso}${if (out == shot) " (kept)" else ""}")
            return out
        } finally {
            coordinator.setNightProbeActive(false)
        }
    }

    /**
     * Night STAR TRAILS (Dec 17): long stills one at a time (the next asked for when the last one's RAW is in, so none
     * wait in a queue), each added to the native running combine; after each the live build-up is shown. Ends at the
     * TIME, on ■, at 45 °C, or when frames stop coming; then the result is saved as the run's photo. The frames
     * themselves go to Rawr's own storage as a timed run (TRAILS_<date>), so the burst viewer can play or stack them.
     */
    private suspend fun runTrails(shot: com.rawr.camera.night.NightShot, token: Any) {
        val frameNs = (shot.frameShutterS * 1e9).toLong()
        val startedWall = System.currentTimeMillis()
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date(startedWall))
        val folder = "TRAILS_$stamp"
        val started = android.os.SystemClock.uptimeMillis()
        var frames = 0
        var lost = 0
        var version = 0
        var submitted = 0  // stills asked for
        var resolved = 0   // frames added or refused
        var dropped = 0    // asked for, never came
        var reason = "time"
        coordinator.trailsArm(frameNs, TRAILS_PREVIEW_WIDTH)
        com.rawr.camera.night.NightRun.trailsFrames = true
        com.rawr.camera.storage.CaptureFileNames.startBurst("_TRAILS${stamp.substringAfter('_')}", folder, firstLive = 1)
        trailsFormatOverride = CaptureOutputFormat.Dng
        com.rawr.camera.night.NightRun.trails(com.rawr.camera.night.NightRun.Trails(0, 0L))
        android.util.Log.i("RawrNight", "TRAILS_START frame=${shot.frameShutterS}s iso=${shot.iso} frames=${shot.frames} folder=$folder")
        try {
            nightEnqueued = true
            // Dec 17 (user's run): one frame at a time left ~1.4 s between 10 s frames (RAW delivery + the next
            // request). With depth 2 the next frame is queued while one exposes, so the
            // camera runs them back to back (the queue's long-exposure fix keeps the waiting one from timing out).
            // User's LIGHTEN of the first run at full size: the 1.4 s gaps (~0.5 px of star movement on the 1x) don't
            // show (stars are ~3 px wide), so one at a time stays the default; `adb shell setprop debug.rawr.trails_depth 2`
            // tries back to back (untested on the phone).
            val depth = DebugProps.int("debug.rawr.trails_depth", 1).coerceIn(1, 3)
            android.util.Log.i("RawrNight", "TRAILS_DEPTH $depth")
            val frameMs = (shot.frameShutterS * 1000).toLong()
            var lastProgress = android.os.SystemClock.uptimeMillis()
            while (currentCoroutineContext().isActive) {
                val now = android.os.SystemClock.uptimeMillis()
                val s = coordinator.trailsStatus()
                val done = s[0] + s[1]
                if (done > resolved) {
                    val addedNow = s[0] - frames
                    frames = s[0]
                    lost = if (addedNow > 0) 0 else lost + (done - resolved)
                    resolved = done
                    lastProgress = now
                    coordinator.trailsPreview(version)?.let { p ->
                        version = p[3]
                        com.rawr.camera.night.NightRun.trails(com.rawr.camera.night.NightRun.Trails(
                            p[2], now - started, p[0], p[1], p.copyOfRange(4, p.size), version))
                        com.rawr.camera.night.NightRun.trailsListener?.preview(folder, version, p)
                    }
                    android.util.Log.i("RawrNight", "TRAILS_FRAME n=$frames lost=$lost submitted=$submitted " +
                        "status=${s.joinToString(",")}")
                } else if (submitted > resolved + dropped && now - lastProgress > frameMs + TRAILS_FRAME_MARGIN_MS) {
                    // The oldest frame never came: count it gone.
                    dropped++
                    lost++
                    lastProgress = now
                    android.util.Log.i("RawrNight", "TRAILS_FRAME_LOST n=$frames lost=$lost submitted=$submitted")
                }
                val run = com.rawr.camera.night.NightRun.run.value
                if (run == null || run.stopping) { reason = "stop"; break }
                if (shot.frames in 1..frames) { reason = "time"; break }
                val temp = com.rawr.camera.night.NightRun.phoneTempC
                if (temp.isFinite() && temp >= TRAILS_STOP_TEMP_C) { reason = "heat ${"%.1f".format(java.util.Locale.ROOT, temp)}C"; break }
                if (lost >= 3) { reason = "frames lost"; break }
                // The camera screen went (app left, Settings opened): the camera closes, so end now and save.
                if (foregroundToken() !== token) { reason = "camera left"; break }
                val outstanding = submitted - resolved - dropped
                if (outstanding < depth && (shot.frames == 0 || frames + outstanding < shot.frames)) {
                    com.rawr.camera.storage.CaptureFileNames.burstFrameQueued()
                    enqueueStillCapture(token)
                    submitted++
                    if (outstanding == 0) lastProgress = now
                    continue
                }
                delay(100L)
            }
        } finally {
            withContext(NonCancellable) {
                com.rawr.camera.night.NightRun.trails(com.rawr.camera.night.NightRun.trails.value?.copy(finishing = true, stopReason = reason))
                // Frames still on their way (the stop came mid-exposure, one queued behind): let them in, up to their
                // exposures, unless the camera is gone.
                val waitUntil = android.os.SystemClock.uptimeMillis() +
                    (submitted - resolved - dropped).coerceAtLeast(0) * (shot.frameShutterS * 1000).toLong() + 3_000L
                while (android.os.SystemClock.uptimeMillis() < waitUntil && foregroundToken() === token) {
                    val s = coordinator.trailsStatus()
                    if (s[0] + s[1] >= submitted - dropped && !coordinator.stillCaptureHoldsCamera()) break
                    delay(200L)
                }
                com.rawr.camera.storage.CaptureFileNames.endBurst()
                trailsFormatOverride = null
                val status = coordinator.trailsStatus()
                android.util.Log.i("RawrNight", "TRAILS_END reason=$reason frames=${status[0]} refused=${status[1]} hot=${status[2]} " +
                    "minutes=${"%.1f".format(java.util.Locale.ROOT, (android.os.SystemClock.uptimeMillis() - started) / 60000.0)}")
                // The result: the next still adopts it (DNG + JPEG in the photo's format, to the gallery).
                if (status[0] > 0 && coordinator.trailsRequestResult()) {
                    // The result needs no camera frame: back to the viewfinder's exposure first, so the still doesn't
                    // ask the camera for another long one.
                    coordinator.setExposureMode(ExposureMode.Auto.ordinal)
                    // Dec 17 (user's run): the app was left mid-run (Settings), the camera closed, the run ended on
                    // lost frames and the still went to the old screen's token: no photo. Now: wait (up to 30 min,
                    // SAVING shown) for the camera screen to be back, take the still with its token, and try again
                    // until a still has taken the result.
                    val giveUp = android.os.SystemClock.uptimeMillis() + 30 * 60_000L
                    var tries = 0
                    fun pending() = coordinator.trailsStatus().getOrElse(4) { 0 } == 1
                    while (pending() && tries < 5 && android.os.SystemClock.uptimeMillis() < giveUp) {
                        val now = foregroundToken()
                        if (now == null) { delay(1_000L); continue }
                        delay(if (now === token && tries == 0) 300L else 2_000L)  // a reopened camera settles first
                        if (foregroundToken() !== now) continue
                        enqueueStillCapture(now)
                        tries++
                        val wait = android.os.SystemClock.uptimeMillis() + 15_000L
                        while (pending() && android.os.SystemClock.uptimeMillis() < wait) delay(200L)
                    }
                    android.util.Log.i("RawrNight", "TRAILS_RESULT_SAVE taken=${!pending()} tries=$tries " +
                        "sameScreen=${foregroundToken() === token}")
                    delay(500L)
                }
                com.rawr.camera.night.NightRun.trailsFrames = false
                coordinator.trailsDisarm()
                com.rawr.camera.night.NightRun.trailsListener?.ended(folder, startedWall, shot.frameShutterS, frames)
            }
        }
    }
    /** A STAR TRAILS run's frames: DNG only, into the run's own storage. */
    @Volatile private var trailsFormatOverride: CaptureOutputFormat? = null

    // The Night still has been handed to the capture queue (a stop then goes through the burst).
    @Volatile private var nightEnqueued = false

    private fun startNight(action: StartNight) {
        if (nightJob?.isActive == true || com.rawr.camera.night.NightRun.run.value != null) return
        // Self-timer (Dec 7): Night counts down like Photo before the run (also lets the touch shake settle on the
        // tripod). A press while it counts cancels it; no timer set starts at once.
        selfTimer.trigger { token -> runNight(action, token) }
    }

    private fun runNight(action: StartNight, token: Any) {
        if (nightJob?.isActive == true || com.rawr.camera.night.NightRun.run.value != null) return
        val current = state.value
        val p = snapshotPresentation.exposureProjectionFor(current) ?: return
        // Sky plans don't use the meter (and the focus view runs the camera at the plan's exposure).
        val sky = action.plan == com.rawr.camera.night.NightPlan.Astro || action.plan == com.rawr.camera.night.NightPlan.StarTrails
        val shutterNs = current.exposureApplied.shutter?.sourceCandidateId?.let { p.shutterValuesNs[it] }
            ?: if (sky) 100_000_000L else null
        val iso = current.exposureApplied.iso?.sourceCandidateId?.let { p.isoValues[it] } ?: if (sky) 100 else null
        if (shutterNs == null || iso == null) {
            android.util.Log.w("RawrNight", "NIGHT_NO_METER shutter=${current.exposureApplied.shutter} iso=${current.exposureApplied.iso}")
            capturePresentation.rejected(current.jpegEnabled)
            return
        }
        val motion = com.rawr.camera.night.NightMotion.reading.value
        var shot = com.rawr.camera.night.NightPlanner.plan(action.plan, action.timeS, NIGHT_F_NUMBER, shutterNs / 1e9, iso,
            current.selectedLensId)
        android.util.Log.i("RawrNight", "NIGHT_PLAN asked=${action.plan} lens=${current.selectedLensId} time=${action.timeS} meter=${shutterNs / 1e9}s/iso$iso " +
            "-> ${shot.plan} ${shot.frames} x ${shot.frameShutterS}s iso${shot.iso} tooBright=${shot.tooBright} " +
            "steady=${motion.steady} shake=${motion.shakeRadS}")
        // Motion (Dec 10): too bright for frames past the viewfinder's 1/5 s (the plan line says so): no shot.
        if (shot.tooBright) {
            capturePresentation.rejected(current.jpegEnabled)
            return
        }
        val priorMode = current.exposureControl.mode
        // What Pro / Photo had set (M / S / I), put back after the shot.
        val priorShutterNs = p.shutterValuesNs[current.exposureControl.requestedShutterId]
        val priorIso = p.isoValues[current.exposureControl.requestedIsoId]
        nightJob = scope.launch {
            nightEnqueued = false
            coordinator.setAstroMilkyWay(com.rawr.camera.night.NightSettings.milkyWay.strength)
            com.rawr.camera.night.NightRun.arm(shot, android.os.SystemClock.uptimeMillis())
            try {
                // The focus view's longer viewfinder frames end here: the probe and the run expect the 1/5 s cap
                // (the exposure set just below sends the camera the new request).
                coordinator.setViewfinderManualMaxNs(0L)
                nightFocusViewOn = false
                coordinator.setExposureMode(ExposureMode.Manual.ordinal)
                coordinator.setManualExposureTimeNs((shot.frameShutterS * 1e9).toLong())
                coordinator.setManualSensitivity(shot.iso)
                if (shot.plan == com.rawr.camera.night.NightPlan.Astro || shot.plan == com.rawr.camera.night.NightPlan.StarTrails) {
                    // Probe (Dec 9): the viewfinder now runs the plan at its 1/5 s with the ISO raised. Its scene
                    // median tells a bright sky (twilight, moon, city glow) from a dark one; a bright one gets a lower
                    // ISO, then shorter frames. A dark sky leaves the plan as it is.
                    val probed = astroProbe(shot, action.timeS)
                    if (probed.tooBright) {
                        android.util.Log.i("RawrNight", "NIGHT_TOO_BRIGHT astro ${probed.frameShutterS}s iso${probed.iso}: no run")
                        capturePresentation.rejected(current.jpegEnabled)
                        return@launch  // finally: the viewfinder's exposure back, the run cleared
                    }
                    if (probed != shot) {
                        shot = probed
                        com.rawr.camera.night.NightRun.replan(shot)
                        coordinator.setManualExposureTimeNs((shot.frameShutterS * 1e9).toLong())
                        coordinator.setManualSensitivity(shot.iso)
                    }
                }
                if (shot.plan == com.rawr.camera.night.NightPlan.StarTrails) {
                    com.rawr.camera.night.NightRun.takeShot()  // no Night merge: the run takes single frames
                    delay(NIGHT_SETTLE_MS)
                    runTrails(shot, token)
                    return@launch
                }
                // Let the camera take the new exposure before the press (a frame at the old one is still in flight).
                // Frames up to the viewfinder's 1/5 s (none in the plans now) would be the viewfinder's own: wait
                // until the ring holds the planned count at the new exposure.
                val viewfinderFrames = shot.frameShutterS <= NIGHT_VIEWFINDER_MAX_S
                delay(NIGHT_SETTLE_MS + if (viewfinderFrames) (shot.totalS * 1000).toLong() + 150L else 0L)
                nightEnqueued = true
                enqueueStillCapture(token)
                // The frames are in (or the shot failed): back to the viewfinder's exposure.
                val limitMs = (shot.totalS * 1000).toLong() + shot.frames * 1000L + 30_000L
                val done = withTimeoutOrNull(limitMs) {
                    com.rawr.camera.night.NightRun.run.first { it == null || it.acquired }
                }
                android.util.Log.i("RawrNight", "NIGHT_ACQUIRED hold=${done?.holdMs ?: -1}")
                done?.holdMs?.takeIf { it > 0 }?.let { delay(it) }
            } finally {
                withContext(NonCancellable) {
                    coordinator.setExposureMode(priorMode.ordinal)
                    if (priorMode != ExposureMode.Auto) {
                        priorShutterNs?.let(coordinator::setManualExposureTimeNs)
                        priorIso?.let(coordinator::setManualSensitivity)
                    }
                    com.rawr.camera.night.NightRun.clear()
                }
            }
        }
    }

    // ---- X14U Burst ------------------------------------------------------------------------------------------
    // While the shutter is held, one ordinary still request per frame interval goes to the capture worker; each
    // takes the next camera frame and is developed and saved in the background like any photo. At most two wait for
    // the worker, so a slow moment skips frames instead of shooting them late.
    private var burstJob: Job? = null
    private val burstWaiting = java.util.concurrent.atomic.AtomicInteger(0)
    private val burstRefused = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun startBurst(action: StartBurst) {
        if (action.bracketEvs != null) {
            startBracket(action, action.bracketEvs)
            return
        }
        if (burstJob?.isActive == true || bracketJob?.isActive == true) return
        if (action.burstFormat == com.rawr.camera.burst.BurstFormat.Long.name) {
            startLongBurst(action)
            return
        }
        val token = foregroundToken() ?: return
        burstRefused.set(false)
        val now = java.util.Date()
        // Pixel-style burst id (17 digits): Google Photos stacks frames that share it.
        val tag = "_BURST" + java.text.SimpleDateFormat("yyyyMMddHHmmssSSS", java.util.Locale.US).format(now)
        val folder = "BURST_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(now)
        // Pre-capture: the frames held from before the press freeze now (live frames take the camera from here on);
        // they are numbered first and saved after release.
        val preEstimate = if (action.pre) coordinator.freezePrecapture() else 0
        com.rawr.camera.storage.CaptureFileNames.startBurst(tag, folder, firstLive = preEstimate + 1)
        update { it.copy(burst = it.burst.copy(running = true, shots = 0, fps = action.fps, limit = action.limit,
            stoppedFull = false, startedAtMs = android.os.SystemClock.uptimeMillis(), preFrames = 0)) }
        val interval = (1000L / action.fps.coerceIn(1, 60)).coerceAtLeast(1L)
        // Saving waits until the shutter is let go (it competed with capture and caused the dips, Nov 14).
        coordinator.setStillDevelopPaused(true)
        val startedWall = System.currentTimeMillis()
        burstJob = scope.launch {
            var queued = 0
            var next = android.os.SystemClock.uptimeMillis()
            try {
                while (isActive && queued < action.limit && !burstRefused.get()) {
                    if (burstWaiting.get() < 2) {
                        com.rawr.camera.storage.CaptureFileNames.burstFrameQueued()
                        burstWaiting.incrementAndGet()
                        if (!captureQueue.enqueue(action.format) { foregroundToken() === token }) {
                            burstWaiting.decrementAndGet()
                            com.rawr.camera.storage.CaptureFileNames.burstFrameDropped()
                            break
                        }
                        queued++
                    }
                    next += interval
                    val t = android.os.SystemClock.uptimeMillis()
                    if (next < t) next = t
                    delay(next - t)
                }
            } finally {
                withContext(NonCancellable) {
                    // The frames already queued still count (they are on their way to the worker).
                    while (burstWaiting.get() > 0) delay(20L)
                    val liveMs = android.os.SystemClock.uptimeMillis() - state.value.burst.startedAtMs
                    val live = state.value.burst.shots
                    // Then the frames from before the press, oldest first (numbers 1…): each request takes one.
                    var pre = 0
                    if (action.pre) {
                        val held = coordinator.beginPrecaptureDrain()
                        for (i in 1..held) {
                            com.rawr.camera.storage.CaptureFileNames.burstPreFrameQueued(i)
                            burstWaiting.incrementAndGet()
                            if (!captureQueue.enqueue(action.format) { foregroundToken() === token }) {
                                burstWaiting.decrementAndGet()
                                com.rawr.camera.storage.CaptureFileNames.burstFrameDropped()
                                break
                            }
                            while (burstWaiting.get() >= 3) delay(5L)
                        }
                        while (burstWaiting.get() > 0) delay(20L)
                        pre = state.value.burst.shots - live
                        coordinator.endPrecapture()
                    }
                    coordinator.setStillDevelopPaused(false)
                    android.util.Log.i("RawrCamCapture", "BURST_RUN fps=${action.fps} queued=$queued " +
                        "accepted=$live pre=$pre ms=$liveMs refused=${burstRefused.get()}")
                    onBurstFinished(BurstRun(folder, tag, action.fps, startedWall, liveMs, pre, preEstimate + 1, live,
                        action.burstFormat, action.burstFormat == "Jpeg"))
                    update { it.copy(burst = it.burst.copy(running = false, lastCount = it.burst.shots,
                        stoppedFull = burstRefused.get(), preFrames = pre)) }
                }
            }
        }
    }

    private fun stopBurst() {
        if (longBurst) longBurstStop = true else burstJob?.cancel()
    }

    // ---- X14U long burst (Jan 2, 2027; the recorder is Paulo Gonçalves' RAW video, 17U fork) ------------------
    // The camera's frames go straight into one lossless file, so up to 300 at 30 fps fit. Held like a burst; a press
    // too short for the recorder to start still gets its first frame.
    @Volatile private var longBurst = false
    @Volatile private var longBurstStop = false

    private fun startLongBurst(action: StartBurst) {
        val token = foregroundToken() ?: return
        val now = java.util.Date()
        val tag = "_BURST" + java.text.SimpleDateFormat("yyyyMMddHHmmssSSS", java.util.Locale.US).format(now)
        val folder = "BURST_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(now)
        longBurst = true
        longBurstStop = false
        update { it.copy(burst = it.burst.copy(running = true, shots = 0, fps = action.fps, limit = action.limit,
            stoppedFull = false, startedAtMs = android.os.SystemClock.uptimeMillis(), preFrames = 0)) }
        coordinator.setStillDevelopPaused(true)
        burstJob = scope.launch {
            var recorder: com.rawr.camera.video.RawVideoRecorder? = null
            var failure: String? = null
            var startedMs = 0L
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    recorder = openLongBurst(folder, (30 / action.fps.coerceIn(1, 30)).coerceAtLeast(1), action.limit)
                }
                // The speed shown counts from here (the press itself waits for the recorder).
                startedMs = android.os.SystemClock.uptimeMillis()
                update { it.copy(burst = it.burst.copy(startedAtMs = startedMs)) }
                while (true) {
                    val stats = withContext(Dispatchers.IO) { recorder?.stats() } ?: break
                    val kept = stats.optInt("burstKept")
                    if (kept != state.value.burst.shots) update { it.copy(burst = it.burst.copy(shots = kept)) }
                    failure = stats.optString("failure").takeIf { it.isNotEmpty() && it != "null" }
                    val waited = android.os.SystemClock.uptimeMillis() - startedMs
                    if (kept >= action.limit || failure != null || foregroundToken() !== token) break
                    if (longBurstStop && (kept > 0 || waited > 2_500L)) break
                    delay(50L)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: "The long burst couldn't start"
            } finally {
                withContext(NonCancellable) {
                    val liveMs = if (startedMs > 0) android.os.SystemClock.uptimeMillis() - startedMs else 0L
                    withContext(Dispatchers.IO) { runCatching { recorder?.close() }.onFailure { failure = failure ?: it.message } }
                    val written = recorder?.written ?: 0
                    coordinator.setStillDevelopPaused(false)
                    android.util.Log.i("RawrCamCapture", "LONG_BURST_RUN fps=${action.fps} frames=$written of ${action.limit} " +
                        "ms=$liveMs failure=$failure")
                    if (written > 0) onBurstFinished(BurstRun(folder, tag, action.fps, now.time, liveMs, 0, 1, written,
                        action.burstFormat, true))
                    failure?.let(onLongBurstFailed)
                    longBurst = false
                    update { it.copy(burst = it.burst.copy(running = false, shots = written, lastCount = written,
                        stoppedFull = failure != null, preFrames = 0)) }
                }
            }
        }
    }

    // ---- X14U exposure bracket (Dec 13) ----------------------------------------------------------------------
    // One set per press (user's choice): a frame per offset from the meter, darkest first. ISO stays at the metered
    // value, the shutter changes. Each frame is its own one-shot request at its own exposure (native
    // setStillExposureOverride → captureBracketStill) and keeps that exposure in its JPEG; the adaptive tone curve is
    // held for the set (as in Pano), so the JPEGs differ only in exposure. Frames go one at a time: the next is asked
    // for when the last has left the camera. The set is saved as a burst (viewer, Develop), numbered in EV order.
    private var bracketJob: Job? = null

    // X14U bracket preview (Dec 13): the meter at the press (the viewfinder's own exposure changes while previewing).
    private var previewMeter: Pair<Long, Int>? = null

    private fun previewBracket(ev: Double?) {
        if (ev == null || bracketJob?.isActive == true) {
            if (previewMeter != null) {
                previewMeter = null
                coordinator.setBracketPreviewEv(Float.NaN)
                coordinator.setBracketViewfinder(0L, 0)
                coordinator.setAutoKeyHold(false)
                android.util.Log.i("RawrBracket", "BRACKET_PREVIEW_END")
            }
            return
        }
        val meter = previewMeter ?: run {
            val current = state.value
            if (current.fullSizeCapture) return
            val p = snapshotPresentation.exposureProjectionFor(current)
            val ns = current.exposureApplied.shutter?.sourceCandidateId?.let { p?.shutterValuesNs?.get(it) } ?: return
            val iso = current.exposureApplied.iso?.sourceCandidateId?.let { p?.isoValues?.get(it) } ?: return
            if (ns <= 0L || iso <= 0) return
            (ns to iso).also {
                previewMeter = it
                coordinator.setAutoKeyHold(true)
            }
        }
        coordinator.setBracketPreviewEv(ev.toFloat())
        coordinator.setBracketViewfinder(com.rawr.camera.burst.BracketSettings.shutterNs(meter.first, ev), meter.second)
        android.util.Log.i("RawrBracket", "BRACKET_PREVIEW ev=${"%.2f".format(java.util.Locale.ROOT, ev)} meter=${meter.first}ns iso${meter.second}")
    }

    private fun startBracket(action: StartBurst, evs: List<Double>) {
        if (bracketJob?.isActive == true || burstJob?.isActive == true || evs.isEmpty()) return
        previewBracket(null)
        val token = foregroundToken() ?: return
        val current = state.value
        // Not on the 50 MP routes: exposure can't change during those sessions.
        if (current.fullSizeCapture) {
            android.util.Log.i("RawrBracket", "BRACKET_REFUSED full-size route")
            capturePresentation.rejected(current.jpegEnabled)
            return
        }
        val p = snapshotPresentation.exposureProjectionFor(current)
        val meterNs = current.exposureApplied.shutter?.sourceCandidateId?.let { p?.shutterValuesNs?.get(it) }
        val meterIso = current.exposureApplied.iso?.sourceCandidateId?.let { p?.isoValues?.get(it) }
        if (meterNs == null || meterIso == null || meterNs <= 0L || meterIso <= 0) {
            android.util.Log.w("RawrBracket", "BRACKET_NO_METER shutter=${current.exposureApplied.shutter} iso=${current.exposureApplied.iso}")
            capturePresentation.rejected(current.jpegEnabled)
            return
        }
        burstRefused.set(false)
        val now = java.util.Date()
        val tag = "_BURST" + java.text.SimpleDateFormat("yyyyMMddHHmmssSSS", java.util.Locale.US).format(now)
        val folder = "BURST_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(now)
        com.rawr.camera.storage.CaptureFileNames.startBurst(tag, folder, firstLive = 1)
        update { it.copy(burst = it.burst.copy(running = true, shots = 0, fps = action.fps, limit = evs.size,
            stoppedFull = false, startedAtMs = android.os.SystemClock.uptimeMillis(), preFrames = 0)) }
        val startedWall = System.currentTimeMillis()
        android.util.Log.i("RawrBracket", "BRACKET_START frames=${evs.size} meter=${meterNs}ns iso$meterIso evs=" +
            evs.joinToString(",") { "%.2f".format(java.util.Locale.ROOT, it) })
        // Dec 13 (user: tripod sets, and the HDR merge needs matching frames): white balance locked at the press so
        // every frame has the same colour, OIS off for the set (TripodHold, as timed runs); both given back after.
        val priorWb = current.whiteBalanceMode
        val lockWb = priorWb != WhiteBalanceMode.ManualTempTint && current.capabilities.manualWhiteBalanceSupported
        // Dec 13 (user: handheld sets with OIS on had no ghosting): Tripod = OIS off and a settle; Handheld = OIS as set.
        val tripod = com.rawr.camera.burst.BracketSettings.values.value.tripod
        bracketJob = scope.launch {
            var taken = 0
            // The offsets of the frames native accepted, in file order (a refused one leaves no file).
            val accepted = ArrayList<Double>(evs.size)
            coordinator.setAutoKeyHold(true)
            if (lockWb) lockWhiteBalance(current.whiteBalanceTemperatureK, current.whiteBalanceTint, hold = true)
            if (tripod) com.rawr.camera.burst.TripodHold.acquire()
            // Dec 13 (user's set-timing log): the viewfinder on 1/30 s frames during the set, so each still doesn't
            // wait behind its long frames (dim light: ~1.3 s a frame).
            coordinator.setBracketViewfinder(meterNs, meterIso)
            // Dec 14 (user: faster sets): the frames as one camera burst, back to back on the sensor; the
            // stills are queued first and sent together (debug.rawr.bracket_burst=0: one by one, as before).
            val setNs = evs.sumOf { com.rawr.camera.burst.BracketSettings.shutterNs(meterNs, it) }
            var burst = false
            var submitted = false
            var firstAtMs = 0L
            try {
                // OIS off and the WB lock reach the camera before the first frame (the lens settles centred).
                delay(if (tripod) BRACKET_SETTLE_MS else 150L)
                firstAtMs = android.os.SystemClock.uptimeMillis()
                burst = coordinator.beginBracketBurst(setNs)
                for (ev in evs) {
                    if (!isActive || burstRefused.get()) break
                    val ns = com.rawr.camera.burst.BracketSettings.shutterNs(meterNs, ev)
                    // Right before this frame's still (the only one in flight): native takes it with the request.
                    coordinator.setStillExposureOverride(ns, meterIso)
                    com.rawr.camera.storage.CaptureFileNames.burstFrameQueued()
                    burstWaiting.incrementAndGet()
                    if (!captureQueue.enqueue(action.format) { foregroundToken() === token }) {
                        burstWaiting.decrementAndGet()
                        coordinator.setStillExposureOverride(0L, 0)
                        com.rawr.camera.storage.CaptureFileNames.burstFrameDropped()
                        break
                    }
                    taken++
                    val shotsBefore = state.value.burst.shots
                    // Burst: accepted (queued in native), then the next. One by one: accepted, then out of the camera.
                    val waited = withTimeoutOrNull(ns / 1_000_000L + 6_000L) {
                        while (burstWaiting.get() > 0) delay(5L)
                        if (!burst) while (coordinator.stillCaptureHoldsCamera()) delay(10L)
                    }
                    android.util.Log.i("RawrBracket", "BRACKET_FRAME n=$taken ev=${"%.2f".format(java.util.Locale.ROOT, ev)} " +
                        "shutter=${ns}ns iso$meterIso done=${waited != null} atMs=${android.os.SystemClock.uptimeMillis() - firstAtMs}")
                    if (state.value.burst.shots > shotsBefore) accepted.add(ev)
                    if (waited == null) break
                }
                if (burst) {
                    while (burstWaiting.get() > 0) delay(5L)
                    val sent = coordinator.submitBracketBurst()
                    submitted = true
                    android.util.Log.i("RawrBracket", "BRACKET_BURST_SUBMIT frames=$sent queuedMs=${android.os.SystemClock.uptimeMillis() - firstAtMs}")
                    // The frames are out of the camera (the set's exposures, then a margin).
                    withTimeoutOrNull(setNs / 1_000_000L + 8_000L) {
                        delay(50L)
                        while (coordinator.stillCaptureHoldsCamera()) delay(10L)
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    coordinator.setStillExposureOverride(0L, 0)
                    while (burstWaiting.get() > 0) delay(20L)
                    // A set stopped part way still sends what was queued (those stills are waiting for frames).
                    if (burst && !submitted) coordinator.submitBracketBurst()
                    // Dec 14 (user: is the set faster?): the set's time against its exposures.
                    val setMs = if (firstAtMs > 0) android.os.SystemClock.uptimeMillis() - firstAtMs else 0L
                    android.util.Log.i("RawrBracket", "BRACKET_TIMING mode=${if (burst) "burst" else "single"} frames=$taken " +
                        "exposureMs=${setNs / 1_000_000L} setMs=$setMs overheadMs=${setMs - setNs / 1_000_000L}")
                    coordinator.setAutoKeyHold(false)
                    coordinator.setBracketViewfinder(0L, 0)
                    if (tripod) com.rawr.camera.burst.TripodHold.release()
                    if (lockWb) setWhiteBalanceMode(priorWb)
                    val liveMs = android.os.SystemClock.uptimeMillis() - state.value.burst.startedAtMs
                    val live = state.value.burst.shots
                    android.util.Log.i("RawrBracket", "BRACKET_DONE asked=${evs.size} queued=$taken accepted=$live ms=$liveMs")
                    // The cover: the frame nearest the metered exposure.
                    val cover = accepted.withIndex().minByOrNull { kotlin.math.abs(it.value) }?.index ?: 0
                    onBurstFinished(BurstRun(folder, tag, action.fps, startedWall, liveMs, 0, cover + 1, live,
                        action.burstFormat, rawKept = false, bracketEvs = accepted.toList(), bracketMeter = meterNs to meterIso, bracketTripod = tripod))
                    update { it.copy(burst = it.burst.copy(running = false, lastCount = it.burst.shots,
                        stoppedFull = burstRefused.get(), preFrames = 0)) }
                }
            }
        }
    }

    // Native has armed (or skipped) this press's bracket: hand the hold over to
    // its counters in the same update, so the notice never blinks off between.
    private fun settleBracketHoldPress() {
        val snapshot = runCatching { NativeCameraUiSnapshot.parse(coordinator.cameraControlSnapshot()) }.getOrNull()
        update { latest ->
            // The press is native's now: its GPU count takes over from the queue's in the same update.
            val current = latest.copy(
                stillPressesQueued = maxOf(0, latest.stillPressesQueued - 1),
                stillGpuOpened = maxOf(latest.stillGpuOpened, snapshot?.stillGpuOpened ?: 0L),
                stillGpuDone = maxOf(latest.stillGpuDone, snapshot?.stillGpuDone ?: 0L)
            )
            if (current.bracketHoldPresses == 0) current
            else current.copy(
                bracketHoldPresses = current.bracketHoldPresses - 1,
                bracketHoldOpened = snapshot?.bracketHoldOpened ?: current.bracketHoldOpened,
                bracketHoldDone = snapshot?.bracketHoldDone ?: current.bracketHoldDone,
                fullSizeCapturePending = snapshot?.fullSizeCapturePending ?: current.fullSizeCapturePending
            )
        }
    }

    private fun applyNativeSnapshot(snapshot: NativeCameraUiSnapshot) {
        // Capture progress, independent of lens/mode reconciliation below. The
        // counters only grow; a snapshot read before settleBracketHoldPress must
        // not roll them back.
        update { current ->
            val opened = maxOf(current.bracketHoldOpened, snapshot.bracketHoldOpened)
            val done = maxOf(current.bracketHoldDone, snapshot.bracketHoldDone)
            current.copy(
                bracketHoldOpened = opened,
                bracketHoldDone = done,
                stillGpuOpened = maxOf(current.stillGpuOpened, snapshot.stillGpuOpened),
                stillGpuDone = maxOf(current.stillGpuDone, snapshot.stillGpuDone),
                fullSizeCaptureSerial = snapshot.fullSizeCaptureSerial,
                fullSizeExposurePending = snapshot.fullSizeExposurePending,
                restoringPreview = snapshot.restoringPreview,
                companionViewfinder = snapshot.companionViewfinder,
                fullSizeCapture = snapshot.fullSizeCapture,
                fullSizeCapturePending = snapshot.fullSizeCapturePending,
                fullSizeBinnedStills = maxOf(current.fullSizeBinnedStills, snapshot.fullSizeBinnedStills),
                fullSizeBurstsToSingle = maxOf(current.fullSizeBurstsToSingle, snapshot.fullSizeBurstsToSingle)
            )
        }
        val prepared = snapshotPresentation.prepare(state.value, snapshot) ?: return
        update { current ->
            prepared.project(current, focusRequestIds.get(), whiteBalanceRequestIds.get())
        }
        // X14U: 60 fps only where the lens's RAW stream runs at 60; another lens drops to 30.
        val projected = state.value
        if (prepared.contextChanged && projected.captureMode == CaptureMode.Video && projected.videoFps == 60 &&
            !projected.capabilities.videoSixtyFps) {
            update { it.copy(videoFps = 30) }
            coordinator.setVideoMode(true, 30)
            onCapturePreferencesChanged(projected, state.value)
        }
        selfTimer.reconcile()
    }

    private inline fun update(transform: (CaptureUiState) -> CaptureUiState) {
        while (true) {
            val current = mutableState.value
            val next = transform(current)
            if (next === current || mutableState.compareAndSet(current, next)) return
        }
    }

    override fun close() {
        selfTimer.close()
        capturePresentation.close()
        scope.cancel()
    }
}

/** X14U Burst: what a run was, for its manifest (the burst viewer reads it). */
data class BurstRun(
    val folder: String,
    val tag: String,
    val fps: Int,
    val startedAtMillis: Long,
    val liveMs: Long,
    val preFrames: Int,
    /** File number of the press frame (the cover). */
    val pressNumber: Int,
    val liveFrames: Int,
    val format: String,
    val rawKept: Boolean,
    /** X14U exposure bracket (Dec 13): each frame's EV from the meter, in file order (null: a burst). */
    val bracketEvs: List<Double>? = null,
    /** The metered shutter (ns) and ISO the set was spread around. */
    val bracketMeter: Pair<Long, Int>? = null,
    /** Dec 13: the set was taken as Tripod (OIS off) or Handheld; the HDR sheet's Align starts from it. */
    val bracketTripod: Boolean = true
)

/** The longest a lens tap waits for a photo's frames to come in before the camera switches anyway. */
private const val LENS_SWITCH_HOLD_WAIT_MS = 5_000L
