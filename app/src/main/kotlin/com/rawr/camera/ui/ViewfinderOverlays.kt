package com.rawr.camera.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawr.camera.model.ExposureFormat
import com.rawr.camera.model.GridGuides
import com.rawr.camera.model.GridMode
import com.rawr.camera.model.LongExposureUiState
import com.rawr.camera.model.Orientation
import com.rawr.camera.model.OverlayMode

/**
 * Pure viewfinder overlay renderables extracted from CaptureViewfinder.
 *
 * Placeholder fixture and grid/monitoring overlays. Gesture handling, panel
 * placement and state mapping stay in CaptureViewfinder.
 */

@Composable
internal fun ViewfinderFixture(modifier: Modifier) {
    Canvas(modifier) {
        drawRect(
            Brush.linearGradient(
                colors =
                    listOf(
                        Color(0xFF111820),
                        Color(0xFF24313B),
                        Color(0xFF56616A),
                        Color(0xFF20282E),
                        Color(0xFF101317)
                    ),
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )
        )
        drawCircle(
            color = Color(0xFF59636C),
            radius = size.minDimension * .10f,
            center = Offset(size.width * .68f, size.height * .28f)
        )
        drawOval(
            brush =
                Brush.radialGradient(
                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = .42f)),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = size.maxDimension * .62f
                ),
            topLeft = Offset.Zero,
            size = Size(size.width, size.height)
        )
    }
}

/** Grid line width and brightness; the 4x4 grid is finer, so it is a little fainter. */
private const val GRID_WIDTH_DP = .6f
private const val GRID_ALPHA = .45f
private const val GRID_ALPHA_FINE = .30f
private val GRID_UNDERLAY = Color.Black.copy(alpha = .30f)

@Composable
internal fun GridOverlay(mode: GridMode, modifier: Modifier) {
    if (mode == GridMode.Off) return
    val shapes = remember(mode) { GridGuides.shapes(mode) }
    Canvas(modifier) {
        // Thin line over a faint dark underlay, so it stays visible on bright and on dark scenes (upstream #126).
        val color = Color.White.copy(alpha = if (mode == GridMode.FourByFour) GRID_ALPHA_FINE else GRID_ALPHA)
        val stroke = GRID_WIDTH_DP.dp.toPx()
        val underlay = stroke + 1.dp.toPx()
        fun line(c: Color, a: Offset, b: Offset) {
            drawLine(GRID_UNDERLAY, a, b, underlay)
            drawLine(c, a, b, stroke)
        }
        val aspect = size.width / size.height
        // Diagonals and triangles depend on the frame's real shape.
        val drawn = when (mode) {
            GridMode.Diagonals -> GridGuides.diagonals45(aspect)
            GridMode.GoldenTriangles, GridMode.GoldenTrianglesMirrored -> GridGuides.triangles(aspect)
            else -> shapes
        }
        val (flipX, flipY) = GridGuides.flips(mode)
        withTransform({ scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f, pivot = center) }) {
            drawn.forEach { shape ->
                when (shape) {
                    is GridGuides.Line -> line(
                        color, Offset(shape.x0 * size.width, shape.y0 * size.height),
                        Offset(shape.x1 * size.width, shape.y1 * size.height)
                    )
                    is GridGuides.Arc -> {
                        val topLeft = Offset((shape.cx - shape.rx) * size.width, (shape.cy - shape.ry) * size.height)
                        val arcSize = Size(2 * shape.rx * size.width, 2 * shape.ry * size.height)
                        drawArc(GRID_UNDERLAY, shape.startDeg, shape.sweepDeg, useCenter = false, topLeft = topLeft,
                            size = arcSize, style = androidx.compose.ui.graphics.drawscope.Stroke(underlay))
                        drawArc(color, shape.startDeg, shape.sweepDeg, useCenter = false, topLeft = topLeft,
                            size = arcSize, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                    }
                    is GridGuides.Point -> {
                        val c = Offset(shape.x * size.width, shape.y * size.height)
                        val arm = 7.dp.toPx()
                        val strong = color.copy(alpha = .7f)
                        line(strong, Offset(c.x - arm, c.y), Offset(c.x + arm, c.y))
                        line(strong, Offset(c.x, c.y - arm), Offset(c.x, c.y + arm))
                    }
                }
            }
        }
    }
}

@Composable
internal fun MonitoringOverlay(armed: Set<OverlayMode>, falseColor: Boolean, modifier: Modifier) {
    if (armed.isEmpty() && !falseColor) return
    Canvas(modifier) {
        if (OverlayMode.Peaking in armed) {
            for (i in -size.height.toInt()..size.width.toInt() step 42) {
                drawLine(
                    CaptureColors.Accent.copy(alpha = .38f),
                    Offset(i.toFloat(), 0f),
                    Offset(i + size.height, size.height),
                    2f
                )
            }
        }

        if (OverlayMode.RawHighlights in armed) {
            drawCircle(
                CaptureColors.Danger.copy(alpha = .52f),
                size.minDimension * .07f,
                Offset(size.width * .7f, size.height * .23f)
            )
        }

        if (OverlayMode.TonemapShadows in armed) {
            // B/W diagonal zebra placeholder for the tonemap-shadow overlay.
            for (i in -size.height.toInt()..size.width.toInt() step 24) {
                drawLine(
                    Color.White.copy(alpha = .30f),
                    Offset(i.toFloat(), 0f),
                    Offset(i + size.height, size.height),
                    6f
                )
            }
            drawRect(Color.Black.copy(alpha = .18f))
        }

        if (falseColor) {
            drawRect(Color.Blue.copy(alpha = .16f))
            drawCircle(
                Color.Green.copy(alpha = .18f),
                size.minDimension * .35f,
                Offset(
                    size.width * .4f,
                    size.height * .55f
                )
            )
            drawCircle(
                Color.Red.copy(alpha = .18f),
                size.minDimension * .28f,
                Offset(
                    size.width * .76f,
                    size.height * .35f
                )
            )
        }
    }
}

/**
 * Centered self-timer countdown readout. Covers the viewfinder so taps
 * cancel the run instead of moving focus; palettes and the bottom slot stay
 * above/below via z-order at the call site.
 */
@Composable
internal fun SelfTimerCountdownOverlay(
    remainingMs: Long,
    orientation: Orientation,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val seconds = ((remainingMs + 999) / 1000).toInt().coerceAtLeast(1)
    Box(
        modifier
            .fillMaxSize()
            .testTag(CaptureTestTags.SELF_TIMER_COUNTDOWN)
            .captureClickable(shape = CircleShape, onClick = onCancel)
            .semantics {
                contentDescription = "Self timer $seconds seconds remaining. Tap to cancel."
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "$seconds",
            color = Color.White,
            fontFamily = CaptureMono,
            fontWeight = FontWeight.Bold,
            fontSize = 72.sp,
            maxLines = 1,
            style = ViewfinderTextStyle,
            modifier = Modifier.uprightInLandscape(orientation)
        )
    }
}

/** Shown while the lens's camera never produced a frame and recovery gave up. */
@Composable
internal fun LensUnavailableNotice(orientation: Orientation, modifier: Modifier = Modifier) {
    Text(
        "This lens didn't start. Its camera settings may not work on this phone. Switch lens to try again.",
        color = Color.White,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
        style = ViewfinderTextStyle,
        modifier = modifier
            .uprightInLandscape(orientation)
            .widthIn(max = 320.dp)
            .background(Color.Black.copy(alpha = .45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag(CaptureTestTags.LENS_UNAVAILABLE_NOTICE)
    )
}

/** Shown when the lens profile the app sent was refused; the previous profile is still in use. */
@Composable
internal fun ProfileErrorNotice(error: String, orientation: Orientation, modifier: Modifier = Modifier) {
    Text(
        "Lens settings not applied: $error",
        color = Color.White,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
        style = ViewfinderTextStyle,
        modifier = modifier
            .uprightInLandscape(orientation)
            .widthIn(max = 320.dp)
            .background(Color.Black.copy(alpha = .45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag(CaptureTestTags.PROFILE_ERROR_NOTICE)
    )
}

private const val FULL_SIZE_FALLBACK_NOTICE_MS = 3_000L

/**
 * The one capture status pill, in priority order: a long exposure's countdown
 * (or "Hold still" while untimed), "Hold still" until post-shutter frames are
 * in (felt as a tick at the end), "Restoring preview…", a moment's note when
 * the camera skipped full res (the counters went up), and before the press
 * what a long exposure will be (one frame, or a stacked burst with multiframe on).
 */
@Composable
internal fun CaptureStatusNotice(
    longExposure: LongExposureUiState,
    holdActive: Boolean,
    restoringPreview: Boolean,
    stacked: Boolean,
    orientation: Orientation,
    modifier: Modifier = Modifier,
    fullSizeBinnedStills: Long = 0L,
    fullSizeBurstsToSingle: Long = 0L,
    /** X14U Night Handheld: "Hold still · n / N" ahead of everything else. */
    override: String? = null,
    /** X14U Night (Dec 18, user): no "Long exposure · 10s · stacked" before the press (the row shows the frame). */
    deferredHint: Boolean = true,
    /** Video is chosen and waits for the photo being made (Dec 30). */
    finishingPhoto: Boolean = false
) {
    var seenStills by remember { mutableLongStateOf(fullSizeBinnedStills) }
    var seenBursts by remember { mutableLongStateOf(fullSizeBurstsToSingle) }
    var fallback by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(fullSizeBinnedStills, fullSizeBurstsToSingle) {
        val text = when {
            fullSizeBinnedStills > seenStills -> "Camera skipped full res · saved at 12 MP"
            fullSizeBurstsToSingle > seenBursts -> "Camera skipped full res · took a single shot"
            else -> return@LaunchedEffect
        }
        seenStills = fullSizeBinnedStills
        seenBursts = fullSizeBurstsToSingle
        fallback = text
        kotlinx.coroutines.delay(FULL_SIZE_FALLBACK_NOTICE_MS)
        fallback = null
    }
    var now by remember { mutableLongStateOf(android.os.SystemClock.uptimeMillis()) }
    if (longExposure.active) {
        LaunchedEffect(longExposure.startMs, longExposure.activeNs) {
            while (true) {
                now = android.os.SystemClock.uptimeMillis()
                kotlinx.coroutines.delay(100)
            }
        }
    }
    val text = when {
        override != null -> override
        // A timed hold (a long exposure or stacked burst) counts down; a short
        // wait (a full-size still waiting for the sensor switch) holds still.
        longExposure.active -> {
            // Never a clock older than the press: the first frame after it could show a stale 6 s or 16 s.
            val remainingMs = longExposure.remainingMs(maxOf(now, android.os.SystemClock.uptimeMillis())) ?: 0L
            // A burst of short frames holds still without seconds: its total is only known frame by frame, so the
            // countdown jumped (3.1 s, 0.7, 1.1, 0.1, 0.6).
            if ((longExposure.activeNs >= 1_000_000_000L ||
                    (longExposure.totalMs >= 1_000L && longExposure.activeNs >= 100_000_000L)) && remainingMs > 0L)
                "%.1f s".format(remainingMs / 1000.0)
            else "Hold still"
        }
        holdActive -> "Hold still"
        finishingPhoto -> "Finishing photo…"
        restoringPreview -> "Restoring preview…"
        fallback != null -> fallback
        longExposure.deferredNs > 0L && deferredHint -> buildString {
            append("Long exposure · ")
            append(ExposureFormat.formatShutterNs(longExposure.deferredNs))
            append(if (stacked) " · stacked" else " · 1 frame")
            if (longExposure.lastHonored == 0) append("\nCamera shortened the last one")
        }
        else -> null
    }
    // The fade-out keeps the last text: an emptied pill would flash.
    var shown by remember { mutableStateOf("") }
    if (text != null) shown = text
    AnimatedVisibility(visible = text != null, enter = fadeIn(tween(80)), exit = fadeOut(tween(250)), modifier = modifier) {
        Text(
            shown,
            color = Color.White,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            style = ViewfinderTextStyle,
            // X14U (Dec 4): turns with the phone in landscape (it read sideways there).
            modifier = Modifier
                .uprightLayoutInLandscape(orientation)
                .background(Color.Black.copy(alpha = .45f), RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(CaptureTestTags.BRACKET_HOLD_NOTICE)
        )
    }
}
