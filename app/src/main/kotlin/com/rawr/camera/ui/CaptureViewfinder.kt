package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.blur
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.rawr.camera.architecture.ActivateSpotAe
import com.rawr.camera.architecture.CancelSelfTimer
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.CaptureFilmEvent
import com.rawr.camera.architecture.CaptureQuickEvent
import com.rawr.camera.architecture.CloseFocusSelector
import com.rawr.camera.architecture.FocusAt
import com.rawr.camera.architecture.ToggleMonitorPanel
import com.rawr.camera.architecture.ToggleWhiteBalancePanel
import com.rawr.camera.model.*
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
internal fun CaptureViewfinder(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    preview: CapturePreview,
    renderProfiles: RenderProfileQuickState,
    onSelectRenderProfile: (com.rawr.camera.model.RenderProfileSelection) -> Unit,
    modifier: Modifier,
    /**
     * Top-centered frame for controls and modal palettes (the photo 3:4 frame).
     * Keeps their geometry identical across modes and video resolutions when
     * the viewfinder box itself is taller. Null = this box.
     */
    slotFrame: DpSize? = null,
    /** Video mode hides the film strip (tonemap strip stays); film engine itself is untouched. */
    forceTonemapStrip: Boolean = false,
    /** Forces the compact strip content (used by the video overlay regardless of layout). */
    forceCompact: Boolean = false,
    filmQuick: FilmSimQuickState? = null,
    onFilmEvent: (CaptureFilmEvent) -> Unit = {},
    quick: ViewfinderQuickState = ViewfinderQuickState(),
    onQuickEvent: (CaptureQuickEvent) -> Unit = {},
    /** X14U: a clean viewfinder (no strips or rail; the controls live below it). */
    x14uClean: Boolean = false,
    /** X14U: a tap first closes an open control or panel; true when it did (no focus then). */
    onViewfinderTap: () -> Boolean = { false },
    /** X14U: a vertical swipe on the viewfinder (+1 down, -1 up). */
    onViewfinderSwipe: ((Int) -> Unit)? = null,
    /** X14U: double-tap at a viewfinder point (fractions); null = no double-tap (single taps act at once). */
    onViewfinderDoubleTap: ((Float, Float) -> Unit)? = null,
    /** X14U (Dec 19): a focus tap at a viewfinder point; null = FocusAt. */
    onViewfinderFocusTap: ((NormalizedPoint) -> Unit)? = null,
    /** X14U (Dec 19): a long press at a viewfinder point; null = the AE circle (in A). */
    onViewfinderLongPress: ((NormalizedPoint) -> Unit)? = null,
    /** X14U (Dec 23): no taps, presses, swipes or pinches on the picture (an editor of the look is open). */
    gesturesOff: Boolean = false,
    /** X14U digital zoom: two-finger pinch, as a scale factor per move; null = no pinch. */
    onViewfinderPinch: ((Float) -> Unit)? = null,
    /** X14U video: the picture starts behind the top bar, so the control frame sits this far down. */
    slotOffsetY: androidx.compose.ui.unit.Dp = 0.dp,
    /** X14U: the compact histogram's distance from the top of the viewfinder. */
    scopeTopInset: androidx.compose.ui.unit.Dp = 8.dp,
    /** X14U Night (Dec 12): room for the plan line, so the histogram sits below it in landscape too. */
    scopeStatusSpace: androidx.compose.ui.unit.Dp = 0.dp,
    /** X14U video: the sound meter, kept on the histogram's top edge as the phone is held. */
    scopeHeader: (@Composable () -> Unit)? = null,
    /** X14U (Dec 22): the power readout beside the scopes; null = none. */
    scopeReadout: ScopeReadout? = null,
    /** X14U Night (Dec 18): false = no "Long exposure · …" pill before the press. */
    longExposureHint: Boolean = true,
    /** X14U (Dec 19): a short notice in the status pill (e.g. "AF-L · AE" after a long press). */
    notice: String? = null,
    /** X14U (Dec 26): METER is on Spot (tapping the focus box or the AE circle puts the circle back in the middle). */
    spotMeter: Boolean = false,
    /** X14U (Dec 27): Photo <-> Video: the last picture covers the viewfinder, its frame may take the new shape. */
    onModeCovered: () -> Unit = {},
    /** X14U (Dec 27): Photo <-> Video: the blurred picture grows or shrinks between the two frames. */
    morph: PictureMorph? = null
) {
    val haptics = LocalCaptureHaptics.current
    val latestViewfinderTap by rememberUpdatedState(onViewfinderTap)
    val latestSwipe by rememberUpdatedState(onViewfinderSwipe)
    val latestDoubleTap by rememberUpdatedState(onViewfinderDoubleTap)
    val latestPinch by rememberUpdatedState(onViewfinderPinch)
    val latestFocusTap by rememberUpdatedState(onViewfinderFocusTap)
    val latestLongPress by rememberUpdatedState(onViewfinderLongPress)
    val doubleTapOn = onViewfinderDoubleTap != null
    Box(
        modifier
            .background(Color(0xFF263039))
            .testTag(CaptureTestTags.VIEWFINDER)
            .semantics { contentDescription = "Camera viewfinder" },
        contentAlignment = Alignment.Center
    ) {
        preview.content(Modifier.matchParentSize())
        if (preview.nativeContent) LensSwitchBlur(state.selectedLensId, state.captureMode == CaptureMode.Video, state.videoFps, preview, onModeCovered, morph, Modifier.matchParentSize())
        if (!preview.nativeContent) {
            MonitoringOverlay(state.armedOverlays, state.falseColorManual, Modifier.matchParentSize())
        }
        GridOverlay(state.grid, Modifier.matchParentSize())

        var viewfinderSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        // Focus selector swaps the bottom slot to focus controls instead of
        // overlaying them. Monitor/render/white-balance palettes remain modal.
        val focusOnly =
            state.focus.selectorOpen && !state.monitorPanelOpen &&
                !state.whiteBalancePanelOpen
        val modalOpen = state.monitorPanelOpen || state.whiteBalancePanelOpen
        // The rail shares the right edge with the compact scopes; keep it below them.
        val density = LocalDensity.current
        val railTopLimit = with(density) {
            val bottom = rightScopeBottom(
                viewfinderSize.width.toDp(), viewfinderSize.height.toDp(),
                state.orientation == Orientation.Landscape, state.activeScopes.size,
                preview.deviceRotationDegrees
            )
            if (bottom > 0.dp) bottom + 6.dp else 0.dp
        }
        val popupOpen = focusOnly || modalOpen
        Box(
            Modifier
                .matchParentSize()
                .onSizeChanged { viewfinderSize = it }
                .then(
                    if (!popupOpen && !gesturesOff) {
                        Modifier.pointerInput(state.orientation, state.exposureControl.mode, doubleTapOn) {
                            detectTapGestures(
                                onDoubleTap = if (!doubleTapOn) null else { offset ->
                                    if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                        latestDoubleTap?.invoke(
                                            offset.x / viewfinderSize.width, offset.y / viewfinderSize.height
                                        )
                                    }
                                },
                                onTap = { offset ->
                                    if (latestViewfinderTap()) return@detectTapGestures
                                    if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                        haptics.selection()
                                        val point = offset.toNormalized(viewfinderSize)
                                        latestFocusTap?.invoke(point) ?: dispatch(FocusAt(point))
                                    }
                                },
                                onLongPress = { offset ->
                                    val longPress = latestLongPress
                                    if (longPress != null) {
                                        if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                            haptics.longPress()
                                            longPress(offset.toNormalized(viewfinderSize))
                                        }
                                    } else if (state.exposureControl.mode == ExposureMode.Auto &&
                                        viewfinderSize.width > 0 && viewfinderSize.height > 0
                                    ) {
                                        haptics.longPress()
                                        dispatch(ActivateSpotAe(offset.toNormalized(viewfinderSize)))
                                    }
                                }
                            )
                        }.then(
                            // Pinch: only while two fingers are down, so one-finger taps and swipes are untouched.
                            if (onViewfinderPinch == null) Modifier else Modifier.pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } >= 2) {
                                            val factor = event.calculateZoom()
                                            if (factor != 1f && factor.isFinite()) {
                                                latestPinch?.invoke(factor)
                                                event.changes.forEach { it.consume() }
                                            }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                        ).then(
                            if (onViewfinderSwipe == null) Modifier else Modifier.pointerInput(Unit) {
                                var travel = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { travel = 0f },
                                    onDragEnd = {
                                        val threshold = 48.dp.toPx()
                                        if (travel > threshold) latestSwipe?.invoke(1)
                                        else if (travel < -threshold) latestSwipe?.invoke(-1)
                                    }
                                ) { change, dy ->
                                    travel += dy
                                    change.consume()
                                }
                            }
                        )
                    } else {
                        Modifier
                    }
                )
        )

        ScopeLayer(
            state, dispatch, preview, x14u = x14uClean, topInset = scopeTopInset + scopeStatusSpace,
            header = scopeHeader, statusSpace = scopeStatusSpace, readout = scopeReadout
        )
        Box(Modifier.matchParentSize().then(if (popupOpen) Modifier else Modifier.zIndex(2f))) {
            if (preview.nativeContent) preview.faceOverlay() else FaceBoxes(state.faceDetections)
            AfTarget(state, dispatch, spotMeter)
            SpotAeTarget(state, dispatch, spotMeter)
        }

        // Wrapper stays a direct child so the focus-only zIndex still lifts the
        // slot above the z20 dismiss scrim, and modal palettes still cover it.
        val controlFrameModifier = Modifier
            .align(Alignment.TopCenter)
            .offset(y = slotOffsetY)
            .then(if (slotFrame != null) Modifier.size(slotFrame) else Modifier.matchParentSize())
        Box(
            controlFrameModifier
                .then(if (focusOnly) Modifier.zIndex(21f) else Modifier)
        ) {
            ViewfinderBottomSlot(
                state = state,
                dispatch = dispatch,
                renderProfiles = renderProfiles,
                onSelectRenderProfile = onSelectRenderProfile,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = CaptureDimens.ViewfinderHorizontalPadding,
                        end = CaptureDimens.ViewfinderHorizontalPadding,
                        bottom = CaptureDimens.ViewfinderBottomPadding
                    ),
                forceCompact = forceCompact,
                forceTonemapStrip = forceTonemapStrip,
                filmQuick = filmQuick,
                onFilmEvent = onFilmEvent,
                quick = quick,
                onQuickEvent = onQuickEvent,
                railTopLimit = railTopLimit,
                x14uClean = x14uClean
            )
        }

        if (popupOpen) {
            // Focus bottom controls sit above the scrim (z21 vs z20) so they stay
            // interactive; taps on the image area still dismiss. Modal palettes
            // keep full coverage.
            Box(
                Modifier
                    .matchParentSize()
                    .zIndex(20f)
                    .pointerInput(
                        state.focus.selectorOpen,
                        state.monitorPanelOpen,
                        state.whiteBalancePanelOpen
                    ) {
                        detectTapGestures(
                            onTap = {
                                if (state.focus.selectorOpen) dispatch(CloseFocusSelector)
                                if (state.monitorPanelOpen) dispatch(ToggleMonitorPanel)
                                if (state.whiteBalancePanelOpen) dispatch(ToggleWhiteBalancePanel)
                            }
                        )
                    }
            )
        }
        if (modalOpen) {
            // Palettes share the photo control frame, even when the video preview
            // bleeds below it. Keep the wrapper above the full-preview dismiss scrim.
            Box(controlFrameModifier.zIndex(21f)) {
                val paletteModifier = Modifier.topBarPaletteModifier(state, this)
                if (state.monitorPanelOpen) {
                    MonitorPanel(state, dispatch, paletteModifier)
                }
                if (state.whiteBalancePanelOpen) {
                    WhiteBalancePanel(state, dispatch, paletteModifier)
                }
            }
        }
        if (state.captureFlash) Box(Modifier.matchParentSize().background(Color.White.copy(alpha = .12f)))
        Box(controlFrameModifier.zIndex(3f)) {
            if (state.capabilities.lensUnavailable) {
                LensUnavailableNotice(state.orientation, Modifier.align(Alignment.Center))
            } else if (state.capabilities.profileError.isNotEmpty()) {
                ProfileErrorNotice(state.capabilities.profileError, state.orientation, Modifier.align(Alignment.Center))
            }
            // One status pill for every capture wait, in one place: moving it
            // while it fades out left an empty pill behind.
            // X14U Night: a run's strip shows the time left (no countdown pill).
            val nightRun = com.rawr.camera.night.NightRun.run.collectAsState().value
            val landscape = state.orientation == Orientation.Landscape
            // Landscape (Dec 4): the pill turns with the phone and sits at the top centre as held, 56 dp in, clear of
            // the status line (top left as held) and the lens row.
            val noticeModifier = when {
                !landscape -> Modifier.align(Alignment.TopCenter).padding(top = 56.dp)
                DeviceLandscapeSide.turnDegrees > 0f -> Modifier.align(Alignment.CenterEnd).padding(end = 56.dp)
                else -> Modifier.align(Alignment.CenterStart).padding(start = 56.dp)
            }
            if (nightRun == null) CaptureStatusNotice(
                longExposure = state.longExposure,
                holdActive = state.bracketHoldActive,
                restoringPreview = state.restoringPreview,
                stacked = state.experimentalMultiframeEnabled && state.captureMode == CaptureMode.Photo,
                orientation = state.orientation,
                modifier = noticeModifier,
                fullSizeBinnedStills = state.fullSizeBinnedStills,
                fullSizeBurstsToSingle = state.fullSizeBurstsToSingle,
                override = notice,
                deferredHint = longExposureHint,
                finishingPhoto = state.videoPending
            )
        }
        state.selfTimerRemainingMs?.let { remaining ->
            SelfTimerCountdownOverlay(
                remainingMs = remaining,
                orientation = state.orientation,
                onCancel = {
                    haptics.selection()
                    dispatch(CancelSelfTimer)
                },
                modifier = Modifier.matchParentSize().zIndex(3f)
            )
        }
    }
}

/**
 * Viewfinder bottom slot: focus controls, or the compact exposure/tonemap
 * strip, or the classic quick controls. Anchored to the bottom of the photo
 * 3:4 frame inside the viewfinder box, so its position is identical across
 * capture modes and video resolutions and switching never shifts
 * exposure/tonemap geometry.
 */
@Composable
internal fun ViewfinderBottomSlot(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    renderProfiles: RenderProfileQuickState,
    onSelectRenderProfile: (com.rawr.camera.model.RenderProfileSelection) -> Unit,
    modifier: Modifier = Modifier,
    forceCompact: Boolean = false,
    forceTonemapStrip: Boolean = false,
    filmQuick: FilmSimQuickState? = null,
    onFilmEvent: (CaptureFilmEvent) -> Unit = {},
    quick: ViewfinderQuickState = ViewfinderQuickState(),
    onQuickEvent: (CaptureQuickEvent) -> Unit = {},
    railTopLimit: Dp = 0.dp,
    x14uClean: Boolean = false
) {
    Column(
        modifier,
        verticalArrangement = Arrangement.spacedBy(CaptureDimens.ControlGap)
    ) {
        if (state.focus.selectorOpen && !x14uClean) {
            // X14U opens focus below its exposure row instead.
            // Long-press on the focus area swaps the bottom slot: exposure
            // rails + AMSI/SHD-HL are hidden and replaced by focus mode
            // buttons + MF rail. Same slot, same heights, no overlay.
            FocusBottomControls(state, dispatch, Modifier.fillMaxWidth())
        } else if (x14uClean) {
            // X14U: the exposure row, Look and Exposure panels live below the viewfinder.
        } else if (forceCompact || state.captureLayout == CaptureControlLayout.Compact) {
            // V2: bare WB/SS/ISO/EV strip floats over the preview bottom
            // (scrimmed for legibility). Focus selector still swaps in
            // FocusBottomControls; scopes/overlays/targets are untouched.
            CompactViewfinderStrip(
                state,
                dispatch,
                Modifier.fillMaxWidth(),
                forceTonemapStrip = forceTonemapStrip,
                renderProfiles = renderProfiles,
                onSelectRenderProfile = onSelectRenderProfile,
                filmQuick = filmQuick,
                onFilmEvent = onFilmEvent,
                quick = quick,
                onQuickEvent = onQuickEvent,
                railTopLimit = railTopLimit
            )
        } else {
            QuickControlsRow(state, dispatch)
            ExposureArea(state, dispatch)
        }
    }
}

private fun Modifier.topBarPaletteModifier(state: CaptureUiState, scope: BoxScope): Modifier = with(scope) { when {
    state.activeScopes.isEmpty() -> {
        this@topBarPaletteModifier.align(Alignment.Center)
    }

    state.orientation == Orientation.Portrait -> {
        this@topBarPaletteModifier
            .align(Alignment.BottomStart)
            .padding(bottom = CaptureDimens.TopBarPalettePortraitBottomPadding)
    }

    else -> {
        this@topBarPaletteModifier
            .align(Alignment.CenterStart)
            .offset(
                x = CaptureDimens.TopBarPaletteLandscapeStartOffset,
                y = CaptureDimens.TopBarPaletteLandscapeCrossOffset
            )
    }
}

}

private fun Offset.toNormalized(size: androidx.compose.ui.unit.IntSize) = NormalizedPoint(
    x = x / size.width,
    y = y / size.height
)

/**
 * X14U (Dec 24, user, after the stock app): the viewfinder blurs over a camera restart and fades into the settled
 * picture, hiding the restart and the first frames' exposure, white balance and focus settling.
 * - Lens switch (tap, zoom lever, pinch across lenses; the lens id changes, so not DCG / 50 MP / aperture): the old
 *   lens's last picture, blurred, until the frames have stopped (the camera restarting) and 4 new ones arrived.
 * - Photo <-> Video (Dec 27, user: "there is a transition and a flash"), where the lens runs another session for video:
 *   the same, blurred more. A lens that keeps running lets go after 0.4 s. The viewfinder changes shape there: the
 *   blurred picture grows or shrinks to the new frame ([PictureMorph]), as in the stock app. Growing it keeps its own
 *   shape, cut to the frame ([blurRect]): what video shows. Shrinking it is squeezed into the frame.
 *   Dec 28 (user: "applied on btn press"): it comes on with the tap ([PictureAim]), and the mode changes under it.
 * - Another frame rate in Video (Dec 27, user: "has a jump at start"): the 1x runs another session at 24 fps, and at 60;
 *   its picture stood still for 0.9 s and jumped to the new one. Covered once the frames have stopped, not when
 *   the camera keeps running.
 * - App start and wake: the picture from when the app last went to the background (kept on disk for a cold start),
 *   blurred, until 8 frames have arrived since.
 * "Arrived" counts only frames on the exposure that stays (Dec 27, user: the blur is there "to allow the camera to
 * settle first"): a session starts on the camera's own AE and Rawr's, which is brighter, takes over about 0.4 s later.
 * Not longer than [BlurWait] allows; then a 160 ms fade (220 at a start). `adb shell setprop debug.rawr.lens_blur 0` = off.
 */
private object ViewfinderBlurMemory {
    @Volatile var last: android.graphics.Bitmap? = null
    fun file(context: android.content.Context) = java.io.File(context.cacheDir, "viewfinder_blur.jpg")
}

@Composable
private fun LensSwitchBlur(lensId: String?, isVideo: Boolean, videoFps: Int, preview: CapturePreview, onModeCovered: () -> Unit, morph: PictureMorph?, modifier: Modifier) {
    val covered by rememberUpdatedState(onModeCovered)
    var shot by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var cover by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    // The viewfinder's width / height now (0 = not laid out yet), and that of the picture in [shot] (0 = the frame's).
    val shape = remember { floatArrayOf(0f) }
    var shotShape by remember { mutableStateOf(0f) }
    // Read while composing the change, before the new frame is laid out.
    val shapeBefore = remember(isVideo) { shape[0] }
    var strong by remember { mutableStateOf(false) }  // Photo <-> Video: the picture changes more under it
    val fill = if (isClassicStyle()) ClassicColors.Metal else Color.Black
    val shown = remember { arrayOf<Triple<String?, Boolean, Int>?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val on = remember { com.rawr.camera.integration.DebugProps.int("debug.rawr.lens_blur", 1) != 0 }
    // Dec 28 (PictureAim): the blurred picture is up for a mode that is about to change; a change waits for the camera
    // under it ([settling]); the picture copied when the finger came down, and when.
    val aimed = remember { booleanArrayOf(false) }
    val settling = remember { intArrayOf(0) }  // counted: the one it replaces ends after it began
    val early = remember { arrayOf<Pair<Long, android.graphics.Bitmap>?>(null) }
    suspend fun copyOfPicture(): android.graphics.Bitmap? {
        val got = kotlinx.coroutines.CompletableDeferred<android.graphics.Bitmap?>()
        preview.snapshot { got.complete(it) }
        return kotlinx.coroutines.withTimeoutOrNull(150L) { got.await() }
    }
    // Not when a next change is on its way: the blurred picture stays for it.
    suspend fun fadeOut(ms: Int) {
        val gone = steadily(ms) {
            if (PictureAim.video == null) cover = 1f - it
            PictureAim.video == null
        }
        if (!gone) return
        shot = null
        morph?.end()
    }
    // Settled: (after a stall when asked) [need] new frames on the exposure that stays, or [BlurWait]'s limits.
    // [meanwhile] runs beside the wait, and the fade waits for it too.
    suspend fun settleAndFade(
        waitForStall: Boolean, stallWithinMs: Long = 700L, need: Long = 8L, fadeMs: Int = 220,
        meanwhile: (suspend () -> Unit)? = null
    ) {
        settling[0]++
        try {
            kotlinx.coroutines.coroutineScope {
                meanwhile?.let { launch { it() } }
                val wait = BlurWait(android.os.SystemClock.uptimeMillis(), preview.framesShown(), waitForStall, stallWithinMs, need)
                do kotlinx.coroutines.delay(16L)
                while (!wait.over(android.os.SystemClock.uptimeMillis(), preview.framesShown(), preview.framesSettled()))
            }
        } finally {
            settling[0]--
        }
        fadeOut(fadeMs)
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        PictureAim.listening = on
        onDispose {
            PictureAim.listening = false
            PictureAim.to(null)
        }
    }
    LaunchedEffect(PictureAim.touches) {
        if (!on || PictureAim.touches == 0) return@LaunchedEffect
        early[0] = null
        copyOfPicture()?.let { early[0] = android.os.SystemClock.uptimeMillis() to it }
    }
    LaunchedEffect(PictureAim.video) {
        val toVideo = PictureAim.video
        if (toVideo == null) {
            // The dial was turned back, or the camera didn't take the mode.
            if (aimed[0]) {
                aimed[0] = false
                if (settling[0] == 0) fadeOut(160)
            }
            return@LaunchedEffect
        }
        if (shot == null) {
            val picture = early[0]?.takeIf { android.os.SystemClock.uptimeMillis() - it.first < 400L }?.second
                ?: copyOfPicture() ?: return@LaunchedEffect
            early[0] = null
            shotShape = if (toVideo || morph == null) shape[0] else 0f
            strong = true
            // Half in one frame, whole in the next (60 ms at first, still half there when the mode changed: user, Dec 28).
            cover = .5f
            shot = picture.asImageBitmap()
            aimed[0] = true
            androidx.compose.runtime.withFrameNanos { }
            cover = 1f
        } else {
            // Still up from the change before.
            aimed[0] = true
            cover = 1f
        }
        // Drawn, not only asked for.
        repeat(2) { androidx.compose.runtime.withFrameNanos { } }
        PictureAim.shown = true
        kotlinx.coroutines.delay(PictureAim.GIVE_UP_MS)
        PictureAim.to(null)
    }
    // App start / wake: show the kept picture, blurred, until the camera has settled.
    var wakes by remember { mutableStateOf(0) }
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> if (on) preview.snapshot { bitmap ->
                    if (bitmap != null) {
                        ViewfinderBlurMemory.last = bitmap
                        val file = ViewfinderBlurMemory.file(context)
                        Thread {
                            runCatching {
                                file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
                            }
                        }.start()
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> wakes++
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(wakes) {
        if (!on || wakes == 0) return@LaunchedEffect
        val bitmap = ViewfinderBlurMemory.last ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { android.graphics.BitmapFactory.decodeFile(ViewfinderBlurMemory.file(context).path) }.getOrNull()
        } ?: return@LaunchedEffect
        shotShape = 0f
        strong = false
        shot = bitmap.asImageBitmap()
        cover = 1f
        settleAndFade(waitForStall = false)
    }
    LaunchedEffect(lensId, isVideo, videoFps) {
        val before = shown[0]
        shown[0] = Triple(lensId, isVideo, videoFps)
        if (before == null || !on) { covered(); return@LaunchedEffect }
        val rateOnly = before.first == lensId && before.second == isVideo
        val alreadyCovered = shot != null
        val turned = before.second != isVideo
        if (!turned) {
            // A mode change this one interrupts may not have said so.
            covered()
            morph?.end()
        }
        if (rateOnly && !alreadyCovered) {
            if (!isVideo) return@LaunchedEffect
            val stop = StopWatch(android.os.SystemClock.uptimeMillis(), preview.framesShown())
            var stopped: Boolean?
            do {
                kotlinx.coroutines.delay(16L)
                stopped = stop.stopped(android.os.SystemClock.uptimeMillis(), preview.framesShown())
            } while (stopped == null)
            if (!stopped) return@LaunchedEffect
        }
        val modeOnly = before.first == lensId
        // The blurred picture has been up since the tap.
        val ready = turned && aimed[0] && shot != null
        if (turned) {
            aimed[0] = false
            PictureAim.to(null)
        }
        if (!ready) {
            val bitmap = copyOfPicture()
            if (bitmap == null) { shot = null; covered(); morph?.end(); return@LaunchedEffect }
            shotShape = if (turned && (isVideo || morph == null)) shapeBefore else 0f
            strong = turned
            shot = bitmap.asImageBitmap()
        }
        cover = 1f
        if (rateOnly) {
            // Behind an earlier change's blur the old session may still run.
            settleAndFade(waitForStall = alreadyCovered, need = 4L, fadeMs = 160)
            return@LaunchedEffect
        }
        // Dec 27 (user: "feels slow"): these start on the exposure carried over, so 4 frames do, and a shorter fade.
        settleAndFade(waitForStall = true, stallWithinMs = if (modeOnly) 400L else 700L, need = 4L, fadeMs = 160, meanwhile = if (!turned) null else ({
            // On the screen first, then the frame turns: the running picture must not be stretched into the new shape.
            if (!ready) repeat(2) { androidx.compose.runtime.withFrameNanos { } }
            if (morph == null) covered()
            else {
                // The surface turns while the blurred picture covers both frames.
                if (!isVideo) {
                    morph.hold()
                    covered()
                }
                morph.run(isVideo)
                if (isVideo) covered()
                // A camera that keeps running draws into the new size first.
                val drawn = preview.framesShown()
                kotlinx.coroutines.withTimeoutOrNull(250L) { while (preview.framesShown() < drawn + 3) kotlinx.coroutines.delay(16L) }
                morph.uncover()
            }
        }))
    }
    Box(modifier.onSizeChanged { if (it.height > 0) shape[0] = it.width.toFloat() / it.height }) {
        shot?.let { picture ->
            // The surface never shows beside a picture that is narrower for the moment.
            if (morph?.covering == true) androidx.compose.foundation.Canvas(Modifier.matchParentSize()) { drawRect(fill) }
            androidx.compose.foundation.Canvas(
                Modifier.matchParentSize()
                    .then(if (morph?.running == true) morph.place else Modifier)
                    .graphicsLayer { this.alpha = cover }
                    .blur(if (strong) 40.dp else 24.dp, androidx.compose.ui.draw.BlurredEdgeTreatment.Rectangle)
            ) {
                val r = blurRect(size.width, size.height, shotShape)
                clipRect {
                    drawImage(
                        picture,
                        dstOffset = androidx.compose.ui.unit.IntOffset(r.left.roundToInt(), r.top.roundToInt()),
                        dstSize = androidx.compose.ui.unit.IntSize(r.width.roundToInt(), r.height.roundToInt())
                    )
                }
            }
        }
    }
}

/**
 * How long the blur stays over a camera start: until [need] frames on the exposure that stays have arrived, but not more than
 * [AFTER_FRAMES_MS] after the new session's first frame (a scene that keeps changing, a very dark one) nor [LIMIT_MS] in
 * all. [waitForStall]: the old session is still running; its frames don't count, and when it goes on for [stallWithinMs]
 * nothing restarted.
 */
internal class BlurWait(
    private val start: Long, frames: Long, waitForStall: Boolean, private val stallWithinMs: Long = 700L,
    private val need: Long = 8L
) {
    private var last = frames
    private var lastChange = start
    private var counting = !waitForStall
    private var firstNew = 0L
    private var settledFrom = -1L

    fun over(now: Long, frames: Long, settled: Long): Boolean {
        val fresh = frames != last
        if (fresh) { last = frames; lastChange = now }
        if (!counting) {
            val stalled = now - lastChange >= 120L
            if (!stalled && now - start < stallWithinMs) return false
            // No stall: the camera went on running (or restarted faster than that).
            if (!stalled && stallWithinMs < 700L) return true
            counting = true
            settledFrom = settled
            return false
        }
        if (settledFrom < 0L) settledFrom = settled
        if (fresh && firstNew == 0L) firstNew = now
        return settled - settledFrom >= need || (firstNew > 0L && now - firstNew >= AFTER_FRAMES_MS) || now - start >= LIMIT_MS
    }

    companion object {
        const val AFTER_FRAMES_MS = 1_000L
        const val LIMIT_MS = 2_500L
    }
}

/** Do the camera's frames stop (a restart)? true: for [STOP_MS]; false: not within [WITHIN_MS]; null: not known yet. */
internal class StopWatch(private val start: Long, frames: Long) {
    private var last = frames
    private var lastChange = start

    fun stopped(now: Long, frames: Long): Boolean? {
        if (frames != last) { last = frames; lastChange = now }
        return when {
            now - lastChange >= STOP_MS -> true
            now - start >= WITHIN_MS -> false
            else -> null
        }
    }

    companion object {
        const val STOP_MS = 120L
        const val WITHIN_MS = 700L
    }
}

/**
 * Where a picture of [shape] (width / height; 0 = as the frame) goes in a [width] x [height] frame: all of the frame
 * covered, the picture in its own shape, centred. The copy itself is squeezed to the frame it was read in, so it is
 * drawn back to [shape] whatever its size in pixels.
 */
internal fun blurRect(width: Float, height: Float, shape: Float): androidx.compose.ui.geometry.Rect {
    if (shape <= 0f || width <= 0f || height <= 0f) return androidx.compose.ui.geometry.Rect(0f, 0f, width, height)
    val w = maxOf(width, height * shape)
    val h = w / shape
    return androidx.compose.ui.geometry.Rect((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
}
