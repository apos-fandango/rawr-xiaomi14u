package com.rawr.camera.ui

import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.BurstMode
import com.rawr.camera.ui.icons.outlined.MovieFilter
import androidx.compose.material3.Text
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.SelectLens
import com.rawr.camera.architecture.SetCaptureMode
import com.rawr.camera.architecture.ToggleFilmSim
import com.rawr.camera.architecture.ToggleMultiframe
import com.rawr.camera.architecture.TriggerCapture
import com.rawr.camera.model.CaptureControlLayout
import com.rawr.camera.model.CaptureMode
import com.rawr.camera.model.CaptureSavePhase
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.LongExposureUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CaptureControls(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    modifier: Modifier,
    latestImageUri: Uri? = null,
    onOpenLatestImage: () -> Unit = {},
    onOpenRenderer: () -> Unit = {},
    onOpenFilmSimSettings: () -> Unit = {},
    onOpenMultiframeSettings: () -> Unit = {},
    onOpenLensSettings: (String) -> Unit = {},
    dcp: com.rawr.camera.model.DcpQuickState? = null,
    onSelectDcp: (String?) -> Unit = {},
    lensOptions: List<com.rawr.camera.model.LensOptionsQuickState> = emptyList(),
    onSelectLensOption: (String, Int, Int) -> Unit = { _, _, _ -> },
    videoControls: VideoControlState = VideoControlState(),
    onToggleVideoRecording: () -> Unit = {},
    /** Transparent background for floating over the 16:9 bleed (video overlay slot). */
    overlay: Boolean = false
) {
    val isVideo = state.captureMode == CaptureMode.Video
    // Lens switching and mode switching are disabled while a video recording
    // is active; the native session must not bounce mid-record.
    val recordingLock = isVideo && (videoControls.recording || videoControls.busy)
    if (isVideo || state.captureLayout == CaptureControlLayout.Compact) {
        // Shared bottom cluster: identical heights and element positions in
        // both modes. The center swaps photo shutter <-> 70dp record button;
        // video sides stay empty (same row height); the mode strip is always
        // below. No thumbnail, MERGED, or FILM in video mode.
        Column(
            modifier
                .background(if (isVideo && overlay) Color.Transparent else CaptureColors.Surface)
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LensAndDcpSelector(
                state = state,
                dispatch = dispatch,
                onOpenLensSettings = onOpenLensSettings,
                lensOptions = lensOptions,
                onSelectLensOption = onSelectLensOption,
                enabled = !recordingLock,
                modifier = Modifier.padding(top = 2.dp)
            )
            // X14U build: the thumbnail and shutter row sits ~24dp below the option chips.
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp + ShutterRowDrop, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (!isVideo) {
                        Thumbnail(
                            state = state,
                            imageUri = latestImageUri,
                            onClick = onOpenLatestImage,
                            onLongClick = onOpenRenderer,
                            modifier = Modifier
                        )
                    }
                }
                if (isVideo) {
                    VideoRecordButton(
                        state = videoControls,
                        orientation = state.orientation,
                        onClick = onToggleVideoRecording,
                        countingDown = state.selfTimerRemainingMs != null
                    )
                } else {
                    Shutter(
                        dispatch = dispatch,
                        modifier = Modifier,
                        countingDown = state.selfTimerRemainingMs != null,
                        longExposure = state.longExposure
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (!isVideo) {
                        PhotoLookToggles(state, dispatch, onOpenFilmSimSettings, onOpenMultiframeSettings) {
                            DcpSidePill(dcp, onSelectDcp) { onOpenLensSettings(state.selectedLensId) }
                        }
                    }
                }
            }
            ModeSelectorStrip(
                state = state,
                dispatch = dispatch,
                enabled = !recordingLock,
                modifier = Modifier.padding(bottom = 6.dp)
            )
        }
        return
    }
    Box(modifier.background(CaptureColors.Surface)) {
        LensAndDcpSelector(
            state = state,
            dispatch = dispatch,
            onOpenLensSettings = onOpenLensSettings,
            lensOptions = lensOptions,
            onSelectLensOption = onSelectLensOption,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 5.dp)
        )
        Shutter(
            dispatch = dispatch,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 7.dp + LensSelectorHeight + ShutterRowDrop),
            countingDown = state.selfTimerRemainingMs != null,
            longExposure = state.longExposure
        )
        ModeSelectorStrip(
            state = state,
            dispatch = dispatch,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
        )
        Thumbnail(
            state = state,
            imageUri = latestImageUri,
            onClick = onOpenLatestImage,
            onLongClick = onOpenRenderer,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 34.dp, top = 18.dp + LensSelectorHeight + ShutterRowDrop)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 18.dp + LensSelectorHeight + ShutterRowDrop),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(CaptureDimens.ShutterOuter))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                PhotoLookToggles(state, dispatch, onOpenFilmSimSettings, onOpenMultiframeSettings) {
                    DcpSidePill(dcp, onSelectDcp) { onOpenLensSettings(state.selectedLensId) }
                }
            }
        }
    }
}

@Composable
internal fun PhotoLookToggles(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    onOpenFilmSimSettings: () -> Unit,
    onOpenMultiframeSettings: () -> Unit,
    /** X14U: each pill turns in place in landscape. */
    pillModifier: Modifier = Modifier,
    /** X14U: spread across its side of the shutter row, mirroring the left side. */
    modifier: Modifier = Modifier,
    arrangement: Arrangement.Horizontal = Arrangement.spacedBy(0.dp),
    /** X14U (Nov 29): no FILM pill (the FILM plate is the film control). */
    showFilm: Boolean = true,
    /** Extra buttons after FILM (last, so callers can pass it as a trailing lambda). */
    trailing: @Composable () -> Unit = {}
) {
    Row(
        modifier,
        horizontalArrangement = arrangement,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CompactSidePill(
            icon = Icons.Outlined.BurstMode,
            label = when (state.multiframeAlgorithm) {
                com.rawr.camera.settings.model.MultiframeMergeAlgorithm.HdrPlusQuality -> "HDR+ Q"
                com.rawr.camera.settings.model.MultiframeMergeAlgorithm.Rexture -> "REXTURE"
                com.rawr.camera.settings.model.MultiframeMergeAlgorithm.Astro -> "ASTRO"
                com.rawr.camera.settings.model.MultiframeMergeAlgorithm.MotionAverage,
                com.rawr.camera.settings.model.MultiframeMergeAlgorithm.MotionAligned -> "SMOOTH"
                com.rawr.camera.settings.model.MultiframeMergeAlgorithm.MotionLighten -> "TRAILS"
            },
            active = state.experimentalMultiframeEnabled,
            testTag = CaptureTestTags.COMPACT_MULTIFRAME,
            contentDescription = if (state.experimentalMultiframeEnabled) {
                "Multiframe on. Tap to turn off. Long press for settings."
            } else {
                "Multiframe off. Tap to turn on. Long press for settings."
            },
            onClick = { dispatch(ToggleMultiframe) },
            onLongClick = onOpenMultiframeSettings,
            onLongClickLabel = "Multiframe settings",
            modifier = pillModifier,
            minWidth = SidePillWidth
        )
        if (showFilm) CompactSidePill(
            icon = Icons.Outlined.MovieFilter,
            label = "FILM",
            active = state.filmSimEnabled,
            testTag = CaptureTestTags.COMPACT_FILMSIM,
            contentDescription = if (state.filmSimEnabled) {
                "Film simulation on. Tap to turn off. Long press for settings."
            } else {
                "Film simulation off. Tap to turn on. Long press for settings."
            },
            onClick = { dispatch(ToggleFilmSim) },
            onLongClick = onOpenFilmSimSettings,
            onLongClickLabel = "Film simulation settings",
            modifier = pillModifier,
            minWidth = SidePillWidth
        )
        trailing()
    }
}

@Composable
internal fun LensSelector(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    modifier: Modifier,
    enabled: Boolean = true,
    onOpenLensSettings: (String) -> Unit = {}
) {
    val haptics = LocalCaptureHaptics.current
    // Scrolls sideways when a long lens list exceeds the screen width.
    // X14U build: pills big enough to hit, the selected one filled.
    Row(
        modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        state.capabilities.lenses.forEach { lens ->
            val lensSelected = state.selectedLensId == lens.id
            val pill = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
            Box(
                Modifier
                    .widthIn(min = 46.dp)
                    .height(36.dp)
                    .then(
                        if (lensSelected) {
                            Modifier
                                .background(CaptureColors.Accent.copy(alpha = if (enabled) .16f else .08f), pill)
                                .border(1.dp, CaptureColors.Accent.copy(alpha = if (enabled) .8f else .3f), pill)
                        } else {
                            Modifier
                        }
                    )
                    .testTag(CaptureTestTags.lens(lens.id))
                    .then(
                        if (enabled) {
                            // Long press opens this lens's profile in settings.
                            Modifier.captureCombinedClickable(
                                shape = pill,
                                onLongClickLabel = "${lens.displayName} lens settings",
                                onLongClick = {
                                    haptics.selection()
                                    onOpenLensSettings(lens.id)
                                }
                            ) {
                                haptics.selection()
                                dispatch(SelectLens(lens.id))
                            }
                        } else {
                            Modifier
                        }
                    )
                    .semantics {
                        contentDescription = "Lens ${lens.displayName}" +
                            if (enabled) ". Long press for settings." else " (unavailable while recording)"
                        role = Role.RadioButton
                        selected = lensSelected
                        if (!enabled) disabled()
                    }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    lens.displayName,
                    color =
                        if (state.selectedLensId ==
                            lens.id
                        ) {
                            if (enabled) CaptureColors.Accent else CaptureColors.Accent.copy(alpha = .45f)
                        } else {
                            Color.White.copy(alpha = if (enabled) .62f else .22f)
                        },
                    fontFamily = CaptureMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    modifier = Modifier.uprightInLandscape(state.orientation)
                )
            }
        }
    }
}

/**
 * PHOTO | VIDEO text strip below the shutter, in the render-profile strip
 * language (bare mono text, accent = active). Shared by both modes; locked
 * (with lens selection) while a video recording is active.
 */
@Composable
internal fun ModeSelectorStrip(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val haptics = LocalCaptureHaptics.current
    val extras = LocalCaptureExtras.current
    val current = currentX14uMode(state, extras.proUi, extras.pano, extras.burst, extras.night)
    Row(
        modifier
            .testTag(CaptureTestTags.MODE_SELECTOR)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // X14U: PRO (new screen) · PHOTO (this classic screen) · VIDEO (new screen).
        X14uMode.entries.filter { it != X14uMode.Pano && it != X14uMode.Burst && it != X14uMode.Night && it != X14uMode.Motion }.forEach { mode ->
            val isSelected = current == mode
            val label = mode.label.uppercase()
            Box(
                Modifier
                    .height(28.dp)
                    .testTag(CaptureTestTags.captureMode(mode.name))
                    .then(
                        if (enabled) {
                            Modifier.captureClickable(shape = CaptureTextRippleShape) {
                                if (!isSelected) {
                                    haptics.selection()
                                    selectX14uMode(mode, state, dispatch, extras)
                                }
                            }
                        } else {
                            Modifier
                        }
                    )
                    .semantics {
                        contentDescription = "$label mode" + if (isSelected) ", active" else "" +
                            if (enabled) "" else " (unavailable while recording)"
                        role = Role.Tab
                        selected = isSelected
                        if (!enabled) disabled()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    color = if (isSelected) {
                        if (enabled) CaptureColors.Accent else CaptureColors.Accent.copy(alpha = .45f)
                    } else {
                        Color.White.copy(alpha = if (enabled) .38f else .18f)
                    },
                    fontFamily = CaptureMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    letterSpacing = .4.sp
                )
            }
        }
    }
}

@Composable
internal fun Shutter(
    dispatch: CaptureDispatch,
    modifier: Modifier,
    countingDown: Boolean = false,
    longExposure: LongExposureUiState = LongExposureUiState(),
    /** X14U Pano: a set is running, so the shutter is its stop button (red square). */
    stopSquare: Boolean = false
) {
    val haptics = LocalCaptureHaptics.current
    // X14U (Nov 19): the press handler below is set up once (pointerInput(Unit)), so it must read the newest
    // dispatch. It kept the first one: the X14U layout passes a different dispatch per mode (Pano routes the press
    // to its set, timed burst to its run), so a shutter first drawn in another mode took plain photos in Pano and
    // the red square couldn't stop a set (diagnostics 20261119_173842: 6 presses, 6 plain photos, set still on).
    val currentDispatch by rememberUpdatedState(dispatch)
    // The ring runs from the press over queue + exposure + readout: the HAL
    // can report capture start a full exposure late, so waiting for it would
    // show a spinner through the whole exposure and flash the ring.
    val exposing = longExposure.active
    var exposureProgress by remember(longExposure.startMs, longExposure.activeNs) {
        mutableStateOf(longExposure.progressAt(android.os.SystemClock.uptimeMillis()))
    }
    if (exposing && !longExposure.waiting) {
        LaunchedEffect(longExposure.startMs, longExposure.activeNs) {
            while (true) {
                exposureProgress = longExposure.progressAt(android.os.SystemClock.uptimeMillis())
                withFrameMillis { }
            }
        }
    }
    var pressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) .94f else 1f,
        animationSpec = tween(durationMillis = 90),
        label = "shutterPressScale"
    )
    val pressAlpha by animateFloatAsState(
        targetValue = if (pressed) .6f else 1f,
        animationSpec = tween(durationMillis = 90),
        label = "shutterPressAlpha"
    )
    // X14U Classic: a brushed-metal shutter with a red ring (the user's mockup); it darkens when pressed.
    val classic = isClassicStyle()
    Box(
        modifier
            .size(CaptureDimens.ShutterOuter)
            .testTag(CaptureTestTags.SHUTTER)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = if (classic) 1f else pressAlpha
            }
            .then(
                if (classic) Modifier.drawBehind {
                    drawMetalKnob(center, size.minDimension / 2f,
                        ring = ClassicColors.Red, pressed = pressed)
                    if (exposing) drawCircle(Color.Black.copy(alpha = .45f), size.minDimension / 2f * .72f, center)
                } else Modifier.border(2.dp, Color.White.copy(alpha = .86f), CircleShape)
            )
            .semantics {
                role = Role.Button
                contentDescription = when { stopSquare -> "Stop panorama"; countingDown -> "Cancel self timer"; else -> "Shutter" }
                onClick {
                    haptics.capture()
                    currentDispatch(TriggerCapture)
                    true
                }
            }.pointerInput(Unit) {
                detectTapGestures(onPress = {
                    pressed = true
                    try {
                        haptics.capture()
                        currentDispatch(TriggerCapture)
                        tryAwaitRelease()
                    } finally {
                        pressed = false
                    }
                })
            },
        contentAlignment = Alignment.Center
    ) {
        if (stopSquare) {
            Box(Modifier.size(26.dp).background(Color(0xFFE5484D), RoundedCornerShape(6.dp)))
        } else if (!classic) Box(
            Modifier.size(CaptureDimens.ShutterInner)
                .background(Color(0xFFF5F5F5).copy(alpha = if (exposing) .35f else 1f), CircleShape)
        )
        if (exposing) {
            // Pending sensor start and very short waits (full-size switch at the
            // viewfinder exposure) use an indeterminate arc; real deferred
            // exposures fill the timed ring. See LongExposureUiState.waiting.
            val waiting = longExposure.waiting
            if (waiting) {
                val spin by rememberInfiniteTransition(label = "shutterWait").animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
                    label = "shutterWaitAngle"
                )
                androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                    val stroke = 4.dp.toPx()
                    drawArc(
                        color = Color.White,
                        startAngle = spin - 90f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2f, stroke / 2f),
                    size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke)
                )
                }
            } else {
                androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                    val stroke = 4.dp.toPx()
                    drawArc(
                        color = Color.White,
                        startAngle = -90f,
                        sweepAngle = 360f * exposureProgress,
                        useCenter = false,
                        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2f, stroke / 2f),
                        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke)
                    )
                }
            }
        }
    }
}

@Composable
internal fun Thumbnail(
    state: CaptureUiState,
    imageUri: Uri?,
    onClick: () -> Unit,
    modifier: Modifier,
    onLongClick: () -> Unit = {},
    /** X14U (Dec 25): copies the viewfinder at each press, shown until the photo is saved; null = as before. */
    pressSnapshot: (((android.graphics.Bitmap?) -> Unit) -> Unit)? = null
) {
    val context = LocalContext.current
    val press = rememberPressThumb(state, pressSnapshot)
    var thumbnail by remember(imageUri) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(imageUri) {
        thumbnail =
            imageUri?.let { uri ->
                withContext(Dispatchers.IO) {
                    // Burst frames are files in Rawr's own storage.
                    if (uri.scheme == "file") {
                        uri.path?.let { com.rawr.camera.burst.BurstStore.decode(java.io.File(it), 256) }
                    } else
                    // DNG-only captures: the platform thumbnailer cannot decode most RAWs.
                    if (com.rawr.camera.storage.GalleryMediaStore(context).isDng(uri)) {
                        com.rawr.camera.renderer.library.DngLibrary.get(context).thumbnail(uri)
                    } else {
                        runCatching { context.contentResolver.loadThumbnail(uri, Size(256, 256), null) }.getOrNull()
                    }
                }
            }
        // A tap on the picture of a photo still being made opens the photo once it is there.
        if (imageUri != null && press.photoShown()) onClick()
    }
    val shape = RoundedCornerShape(12.dp)
    // Layout-stable loader: the outer Box is always exactly Thumbnail size.
    // Processing/failed states only change border drawing + semantics, never
    // add/remove measured children, so the MERGED pill and shutter row can't shift.
    // A press native has not accepted yet is processing too once its hold
    // ends: a full-size burst copies its frames after the exposure, before the
    // capture is registered. Until then the status pill shows the hold.
    val isProcessing =
        (state.bracketHoldPresses > 0 && !state.bracketHoldActive && !state.longExposure.active) ||
            state.pendingCaptures.any {
                it.phase == CaptureSavePhase.DngProcessing || it.phase == CaptureSavePhase.JpegProcessing
            }
    // Nothing is being made any more and no new photo came (it failed): back to the last one.
    LaunchedEffect(press.waiting > 0, isProcessing) {
        if (press.waiting > 0 && !isProcessing) {
            kotlinx.coroutines.delay(3_000L)
            press.clear()
        }
    }
    val hasFailed =
        !isProcessing &&
            state.pendingCaptures.any {
                it.phase == CaptureSavePhase.DngFailed || it.phase == CaptureSavePhase.JpegFailed
            }
    val isSaved =
        !isProcessing &&
            !hasFailed &&
            state.pendingCaptures.any {
                it.phase == CaptureSavePhase.DngSaved || it.phase == CaptureSavePhase.JpegSaved
            }
    // Smooth state transitions: border color/width animate, glow overlays crossfade.
    val borderColor by animateColorAsState(
        targetValue =
            when {
                hasFailed -> CaptureColors.Danger
                isSaved -> CaptureColors.Success
                isProcessing -> CaptureColors.Line.copy(alpha = .35f)
                else -> CaptureColors.Line
            },
        animationSpec = tween<Color>(durationMillis = 250),
        label = "thumbnailBorderColor"
    )
    val borderWidth by animateDpAsState(
        targetValue = if (hasFailed || isProcessing || isSaved) 2.dp else 1.dp,
        animationSpec = tween<Dp>(durationMillis = 250),
        label = "thumbnailBorderWidth"
    )

    // X14U Classic: the picture in a brushed-metal frame (the user's mockup), a little larger so the photo keeps its size.
    val classic = isClassicStyle()
    Box(
        modifier.size(if (classic) CaptureDimens.Thumbnail + 8.dp else CaptureDimens.Thumbnail)
            .then(if (classic) Modifier.drawBehind {
                val corner = androidx.compose.ui.geometry.CornerRadius(15.dp.toPx())
                drawRoundRect(ClassicColors.metal(4), cornerRadius = corner)
                drawRoundRect(
                    androidx.compose.ui.graphics.Brush.sweepGradient(
                        listOf(0x4A, 0x1A, 0x55, 0x1C, 0x4A).map { ClassicColors.metal(it) }, center
                    ),
                    topLeft = Offset(1.dp.toPx(), 1.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx())
                )
            }.padding(4.dp) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .testTag(CaptureTestTags.THUMBNAIL)
                .clip(shape)
                .background(Color(0xFF65717A), shape)
                .border(width = borderWidth, color = borderColor, shape = shape)
                .captureCombinedClickable(shape = shape, onClick = {
                    if (press.picture != null) press.openWhenReady() else if (imageUri != null) onClick()
                }, onLongClickLabel = "Open Renderer", onLongClick = onLongClick)
                .semantics {
                    role = Role.Button
                    contentDescription =
                        when {
                            isProcessing -> "Processing image"
                            hasFailed -> "Last save failed"
                            isSaved -> "Image saved"
                            imageUri != null -> "Open last image"
                            else -> "No captured image yet"
                        }
                }
        ) {
            (press.picture ?: thumbnail)?.let { bitmap ->
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        AnimatedVisibility(
            visible = isProcessing,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(300)),
            modifier = Modifier.fillMaxSize()
        ) {
            ThumbnailProcessingGlow()
        }
        AnimatedVisibility(
            visible = isSaved,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(300)),
            modifier = Modifier.fillMaxSize()
        ) {
            ThumbnailSuccessGlow()
        }
    }
}

/**
 * Traveling-highlight outline drawn around the thumbnail while a capture is
 * processing. The rounded-rect geometry stays fixed; only a bright segment
 * loops around it (marching-ant dash phase). Draw-only overlay inside the
 * fixed-size thumbnail Box, so it never affects measurement or shifts
 * surrounding controls.
 */
@Composable
private fun ThumbnailProcessingGlow() {
    val transition = rememberInfiniteTransition(label = "thumbnailProcessing")
    // Phase target is set per-frame from the measured perimeter (see below),
    // so seed the animation with a 0..1 progress and scale it in draw.
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween<Float>(durationMillis = 1400, easing = LinearEasing)),
        label = "thumbnailProgress"
    )
    Box(
        Modifier
            .fillMaxSize()
            .testTag(CaptureTestTags.THUMBNAIL_PROCESSING)
            .drawBehind {
                // Must match the Thumbnail clip shape above.
                val corner = 12.dp.toPx()
                val rect = Rect(Offset.Zero, size)
                val path = Path().apply { addRoundRect(RoundRect(rect, CornerRadius(corner, corner))) }
                // Exact outline length so the traveling segment loops seamlessly.
                val w = size.width
                val h = size.height
                val perimeter = 2f * (w + h) - 8f * corner + 2f * kotlin.math.PI.toFloat() * corner
                val segment = perimeter * .28f
                val phase = progress * perimeter
                val march = PathEffect.dashPathEffect(floatArrayOf(segment, perimeter - segment), phase)
                val glowMarch =
                    PathEffect.dashPathEffect(floatArrayOf(segment, perimeter - segment), phase)
                // Static dim base + soft halo keep the full outline visible.
                drawPath(
                    path = path,
                    color = CaptureColors.Line.copy(alpha = .35f),
                    style = Stroke(width = 2.dp.toPx())
                )
                drawPath(
                    path = path,
                    color = CaptureColors.Accent.copy(alpha = .22f),
                    style = Stroke(width = 5.dp.toPx())
                )
                // Traveling glow tail, then the bright core on top.
                drawPath(
                    path = path,
                    color = CaptureColors.Accent.copy(alpha = .45f),
                    style = Stroke(width = 5.dp.toPx(), pathEffect = glowMarch, cap = StrokeCap.Round)
                )
                drawPath(
                    path = path,
                    color = CaptureColors.AccentSoft,
                    style = Stroke(width = 2.dp.toPx(), pathEffect = march, cap = StrokeCap.Round)
                )
            }
    )
}

/**
 * Static success glow with the same geometry as the processing glow: 2dp
 * bright core over a 5dp soft halo on the same fixed rounded-rect outline.
 * Appearance/disappearance is handled by the AnimatedVisibility crossfade at
 * the call site, so processing -> saved -> idle reads as one smooth transition.
 */
@Composable
private fun ThumbnailSuccessGlow() {
    Box(
        Modifier
            .fillMaxSize()
            .testTag(CaptureTestTags.THUMBNAIL_SUCCESS)
            .drawBehind {
                // Must match the Thumbnail clip shape above.
                val corner = 12.dp.toPx()
                val cornerRadius = CornerRadius(corner, corner)
                drawRoundRect(
                    color = CaptureColors.Success.copy(alpha = .22f),
                    cornerRadius = cornerRadius,
                    style = Stroke(width = 5.dp.toPx())
                )
                drawRoundRect(
                    color = CaptureColors.Success,
                    cornerRadius = cornerRadius,
                    style = Stroke(width = 2.dp.toPx())
                )
            }
    )
}
