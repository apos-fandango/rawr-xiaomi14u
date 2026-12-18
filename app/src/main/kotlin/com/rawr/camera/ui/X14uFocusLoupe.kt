package com.rawr.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.Orientation
import com.rawr.camera.settings.model.FocusLoupeSettings

/**
 * X14U focus loupe: the live view around [center] (viewfinder fractions) magnified into a small rounded window in
 * a corner of the viewfinder, drawn natively (with peaking when it's on); a dashed box marks the spot. The focus
 * meter under it rises toward best focus, with a tick at the highest level since the loupe opened.
 * Drag the window to move it anywhere in the frame (Dec 4, user: it stays where it is let go; it opens in
 * [startCorner]). Drag the dashed box to move the magnified spot.
 * It never affects the photo.
 */
@Composable
internal fun X14uFocusLoupe(
    center: Offset,
    settings: FocusLoupeSettings,
    preview: CapturePreview,
    distanceLabel: String?,
    orientation: Orientation,
    onClose: () -> Unit,
    onMoveCenter: (Offset) -> Unit,
    /** The dashed box was let go at this spot (viewfinder fractions). */
    onMoveEnd: (Offset) -> Unit = {},
    modifier: Modifier = Modifier,
    /** The corner it opens in (0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right, on screen). */
    startCorner: Int = 0,
    /** Extra room above it when it opens in a top corner (Dec 9: Astro in portrait opens under the status line). */
    startTopInset: Dp = 0.dp,
    /** X14U Night Astro (Dec 4): − / + fine focus steps (-1 / +1) at the window's sides; null: none. */
    onFineFocus: ((Int) -> Unit)? = null,
    /**
     * X14U Night star peaking (Dec 18): the lens position asked (dioptres) while it measures the stars under the box on
     * the RAW; null: off. Each star measured well enough gets a ring, red (soft) → yellow → green (sharpest).
     */
    starFocusD: Float? = null,
    /**
     * X14U Night split view (Dec 18, user's mockup): the live frame drawn smaller in the top two thirds (centred), a
     * square loupe centred in the bottom third with − (near) and + (far) at its sides. Not movable.
     */
    split: Boolean = false
) {
    val haptics = LocalCaptureHaptics.current
    // 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right.
    val corner = startCorner
    // Where it was moved to (top-left, dp in the frame); null: the start corner. A turn of the phone starts over.
    var moved by remember(orientation) { mutableStateOf<Pair<Dp, Dp>?>(null) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val fw = maxWidth
        val fh = maxHeight
        // Landscape: the window turns with the phone (tall on screen), and so does the magnified spot's box.
        val landscape = orientation == Orientation.Landscape
        val long = fw * .56f
        val short = long * .66f
        val margin = 8.dp
        // Split: the frame keeps the viewfinder's shape (so the window fractions below mean the same), the loupe is a
        // square as big as the bottom third allows, at most 42% of the width (room for − / + at its sides).
        val frW = if (split) fw * SPLIT_FRAME else fw
        val frH = if (split) fh * SPLIT_FRAME else fh
        val frX = (fw - frW) / 2f
        val frY = 0.dp
        val side = minOf(fh - frH - margin * 2f, fw * .42f)
        val w = if (split) side else if (landscape) short else long
        val h = if (split) side else if (landscape) long else short
        val zoom = settings.zoom.coerceAtLeast(1).toFloat()
        // Source window, kept inside the frame.
        val ww = (w / zoom) / fw
        val wh = (h / zoom) / fh
        val cx = center.x.coerceIn(ww / 2f, 1f - ww / 2f)
        val cy = center.y.coerceIn(wh / 2f, 1f - wh / 2f)
        val window = floatArrayOf(cx - ww / 2f, cy - wh / 2f, cx + ww / 2f, cy + wh / 2f)
        // The chosen corner, unless the spot being magnified sits under it: then the other side.
        fun cornerOrigin(c: Int): Pair<Dp, Dp> =
            (if (c % 2 == 0) margin else fw - w - margin) to (if (c < 2) margin + startTopInset else fh - h - margin)
        val chosen = run {
            val (x, y) = cornerOrigin(corner)
            val overlaps = window[2] * fw.value > x.value && window[0] * fw.value < (x + w).value &&
                window[3] * fh.value > y.value && window[1] * fh.value < (y + h).value
            if (overlaps) corner xor 1 else corner
        }
        val (ox, oy) = cornerOrigin(chosen)
        val x = if (split) (fw - w) / 2f else (moved?.first ?: ox).coerceIn(margin, (fw - w - margin).coerceAtLeast(margin))
        val y = if (split) frH + (fh - frH - h) / 2f
            else (moved?.second ?: oy).coerceIn(margin, (fh - h - margin).coerceAtLeast(margin))
        val density = androidx.compose.ui.platform.LocalDensity.current
        val currentPos by rememberUpdatedState(x to y)
        val values = floatArrayOf(
            x / fw, y / fh, w / fw, h / fh,
            window[0], window[1], window[2], window[3],
            (12.dp / minOf(w, h)),
            if (split) frX / fw else 0f, if (split) frY / fh else 0f, if (split) SPLIT_FRAME else 0f,
            if (split) SPLIT_FRAME else 0f
        )
        val latestOnLoupe by rememberUpdatedState(preview.onLoupe)
        // Astro has no meter: none measured.
        val meterOn = settings.meter && onFineFocus == null
        LaunchedEffect(values.toList(), meterOn) { latestOnLoupe(values, meterOn) }
        DisposableEffect(Unit) { onDispose { latestOnLoupe(null, false) } }
        // Star peaking: on with the lens position (a new one restarts the average natively), read ~6 times a second.
        val starOn = starFocusD != null
        val latestStarPeak by rememberUpdatedState(preview.onStarPeak)
        val latestStars by rememberUpdatedState(preview.starPeak)
        LaunchedEffect(starOn, starFocusD) { latestStarPeak(starOn, starFocusD ?: Float.NaN) }
        DisposableEffect(starOn) { onDispose { if (starOn) latestStarPeak(false, Float.NaN) } }
        var stars by remember { mutableStateOf<List<StarRing>>(emptyList()) }
        LaunchedEffect(starOn) {
            stars = emptyList()
            var seq = -1L
            while (starOn) {
                val read = parseStarRings(latestStars())
                if (read == null) stars = emptyList()
                else if (read.first != seq) {
                    seq = read.first
                    stars = read.second
                }
                kotlinx.coroutines.delay(160L)
            }
        }

        // The magnified spot on the main view (split: on the smaller frame).
        Canvas(Modifier.offset(frX, frY).size(frW, frH)) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
            drawRect(
                Color.White.copy(alpha = .9f),
                topLeft = Offset(window[0] * size.width, window[1] * size.height),
                size = Size((window[2] - window[0]) * size.width, (window[3] - window[1]) * size.height),
                style = Stroke(1.2.dp.toPx(), pathEffect = dash)
            )
        }
        // Drag handle over the dashed box, padded to a comfortable touch target.
        val latestCenter by rememberUpdatedState(Offset(cx, cy))
        val latestMove by rememberUpdatedState(onMoveCenter)
        val latestMoveEnd by rememberUpdatedState(onMoveEnd)
        val boxW = frW * (window[2] - window[0])
        val boxH = frH * (window[3] - window[1])
        val padX = ((48.dp - boxW) / 2f).coerceAtLeast(10.dp)
        val padY = ((48.dp - boxH) / 2f).coerceAtLeast(10.dp)
        Box(
            Modifier
                .offset(frX + frW * window[0] - padX, frY + frH * window[1] - padY)
                .size(boxW + padX * 2f, boxH + padY * 2f)
                .pointerInput(ww, wh, split) {
                    val fwPx = frW.toPx()
                    val fhPx = frH.toPx()
                    var last = latestCenter
                    detectDragGestures(
                        onDragStart = { last = latestCenter },
                        onDragEnd = {
                            haptics.selection()
                            latestMoveEnd(last)
                        }
                    ) { change, delta ->
                        change.consume()
                        last = Offset(
                            (last.x + delta.x / fwPx).coerceIn(ww / 2f, 1f - ww / 2f),
                            (last.y + delta.y / fhPx).coerceIn(wh / 2f, 1f - wh / 2f)
                        )
                        latestMove(last)
                    }
                }
                .testTag("x14u_focus_loupe_spot")
                .semantics { contentDescription = "Magnified spot, drag to move" }
        )
        if (starOn && stars.isNotEmpty()) {
            // Rings over the magnified stars: the window maps the box's spot linearly onto [x, x+w] × [y, y+h].
            Canvas(Modifier.offset(x, y).size(w, h)) {
                val stroke = 2.dp.toPx()
                val minR = 9.dp.toPx()
                for (s in stars) {
                    val r = (minR + s.radius * size.width).coerceAtMost(size.minDimension * .3f)
                    drawCircle(starRingColour(s.colour), radius = r, center = Offset(s.u * size.width, s.v * size.height),
                        style = Stroke(stroke))
                }
            }
        }
        // Frame, labels and meter over the natively drawn window.
        Box(
            Modifier
                .offset(x, y)
                .size(w, h)
                .border(2.dp, Color.White.copy(alpha = .85f), RoundedCornerShape(12.dp))
                .then(if (split) Modifier else Modifier.pointerInput(w, h, fw, fh) {
                    var px = 0f
                    var py = 0f
                    detectDragGestures(
                        onDragStart = {
                            px = currentPos.first.toPx()
                            py = currentPos.second.toPx()
                        },
                        onDragEnd = { haptics.selection() }
                    ) { change, delta ->
                        change.consume()
                        // Free: kept inside the frame, left where it is let go.
                        px = (px + delta.x).coerceIn(margin.toPx(), (fw - w - margin).toPx().coerceAtLeast(margin.toPx()))
                        py = (py + delta.y).coerceIn(margin.toPx(), (fh - h - margin).toPx().coerceAtLeast(margin.toPx()))
                        moved = with(density) { px.toDp() to py.toDp() }
                    }
                })
                .testTag("x14u_focus_loupe")
                .semantics { contentDescription = "Focus loupe, ${settings.zoom} times" }
        ) {
          // The labels, close button and meter sit as the phone is held.
          Box(Modifier.fillMaxSize().uprightLayoutInLandscape(orientation)) {
            Text(
                "${settings.zoom}×",
                fontFamily = X14uFont,
                fontSize = dpText(12f),
                color = CaptureColors.Accent,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .background(Color.Black.copy(alpha = .6f), CircleShape)
                    .captureClickable(shape = CircleShape) {
                        haptics.selection()
                        onClose()
                    }
                    .semantics { contentDescription = "Close loupe" },
                contentAlignment = Alignment.Center
            ) {
                Text("✕", fontFamily = X14uFont, fontSize = dpText(13f), color = Color.White)
            }
            if (split && distanceLabel != null) {
                // Split (Dec 18 mockup): the lens position at the top centre, between the zoom and the close button.
                Text(
                    distanceLabel,
                    fontFamily = X14uFont,
                    fontSize = dpText(12f),
                    color = CaptureColors.Accent,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 7.dp)
                        .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(7.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
            if (starOn) {
                // The rings' key (Dec 18 mockup): soft ▬ sharpest.
                androidx.compose.foundation.layout.Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (split) 8.dp else 44.dp)
                        .background(Color.Black.copy(alpha = .5f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("soft", fontFamily = X14uFont, fontSize = dpText(10f), color = Color.White.copy(alpha = .8f))
                    Box(
                        Modifier
                            .padding(horizontal = 5.dp)
                            .size(54.dp, 5.dp)
                            .background(
                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                    listOf(StarRed, StarYellow, StarGreen)
                                ),
                                RoundedCornerShape(3.dp)
                            )
                    )
                    Text("sharpest", fontFamily = X14uFont, fontSize = dpText(10f), color = Color.White.copy(alpha = .8f))
                }
            }
            if (split) Unit
            else if (onFineFocus != null) {
                // Astro (Dec 4, user): no sharpness bar (dark sky and noise swamp it); one row instead:
                // [ − ]  ★ 1.62 m  [ + ], the preview above it left clear.
                androidx.compose.foundation.layout.Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(40.dp)
                        .background(Color.Black.copy(alpha = .5f), RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween
                ) {
                    listOf(-1, 1).forEach { dir ->
                        if (dir > 0) Text(
                            distanceLabel ?: "",
                            fontFamily = X14uFont,
                            fontSize = dpText(12f),
                            color = CaptureColors.Accent,
                            maxLines = 1
                        )
                        Box(
                            Modifier
                                .size(32.dp)
                                .background(Color.Black.copy(alpha = .6f), CircleShape)
                                .border(1.dp, CaptureColors.Accent, CircleShape)
                                .captureClickable(shape = CircleShape) {
                                    haptics.selection()
                                    onFineFocus(dir)
                                }
                                .semantics { contentDescription = if (dir < 0) "Focus nearer" else "Focus farther" },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(if (dir < 0) "−" else "+", fontFamily = X14uFont, fontSize = dpText(17f), color = CaptureColors.Accent)
                        }
                    }
                }
            } else {
            if (distanceLabel != null && !settings.meter) {
                Text(
                    distanceLabel,
                    fontFamily = X14uFont,
                    fontSize = dpText(11f),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(7.dp)
                        .background(Color.Black.copy(alpha = .45f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            if (settings.meter) X14uFocusMeter(preview, distanceLabel, Modifier.align(Alignment.BottomCenter))
            }
          }
        }
        if (split && onFineFocus != null) {
            // − (near) and + (far) centred in the room at the loupe's sides. Landscape: + above as held, − below (the
            // screen's sides swap with the way the phone is turned).
            val plusOnRight = orientation != Orientation.Landscape || DeviceLandscapeSide.turnDegrees > 0f
            val sideW = x
            listOf(-1, 1).forEach { dir ->
                val right = (dir > 0) == plusOnRight
                Box(
                    Modifier
                        .offset(if (right) x + w else 0.dp, y)
                        .size(sideW, h)
                        .uprightLayoutInLandscape(orientation),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier
                                .size(56.dp)
                                .background(Color.Black.copy(alpha = .6f), CircleShape)
                                .border(1.5.dp, CaptureColors.Accent, CircleShape)
                                .captureClickable(shape = CircleShape) {
                                    haptics.selection()
                                    onFineFocus(dir)
                                }
                                .testTag(if (dir < 0) "x14u_night_focus_near" else "x14u_night_focus_far")
                                .semantics { contentDescription = if (dir < 0) "Focus nearer" else "Focus farther" },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(if (dir < 0) "−" else "+", fontFamily = X14uFont, fontSize = dpText(26f),
                                color = CaptureColors.Accent)
                        }
                        Text(if (dir < 0) "near" else "far", fontFamily = X14uFont, fontSize = dpText(11f),
                            color = Color.White.copy(alpha = .6f), modifier = Modifier.padding(top = 5.dp))
                    }
                }
            }
        }
    }
}

/** Night split view: the live frame's share of the viewfinder's width and height (Dec 18 mockup: two thirds). */
internal const val SPLIT_FRAME = 2f / 3f

/** Sharpness of the loupe area (relative), with a tick at the highest level since the loupe opened. */
@Composable
private fun X14uFocusMeter(preview: CapturePreview, distanceLabel: String?, modifier: Modifier) {
    var level by remember { mutableFloatStateOf(0f) }
    var peak by remember { mutableFloatStateOf(0f) }
    val read by rememberUpdatedState(preview.focusMeter)
    LaunchedEffect(Unit) {
        while (true) {
            val v = read()
            if (v >= 0f) {
                // Light smoothing against frame noise.
                level = if (level <= 0f) v else level + .45f * (v - level)
                if (level > peak) peak = level
            }
            kotlinx.coroutines.delay(66L)
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(30.dp)
            .background(Color.Black.copy(alpha = .45f), RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
            .padding(start = 10.dp, end = 10.dp)
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val labelW = if (distanceLabel != null) 58.dp.toPx() else 0f
            val barW = size.width - labelW
            val scale = (peak * 1.12f).coerceAtLeast(1e-3f)
            val fill = (level / scale).coerceIn(0f, 1f)
            val bh = 5.dp.toPx()
            val top = (size.height - bh) / 2f
            drawRoundRect(Color.White.copy(alpha = .22f), Offset(0f, top), Size(barW, bh),
                androidx.compose.ui.geometry.CornerRadius(bh / 2f))
            drawRoundRect(if (fill > .97f / 1.12f) Color(0xFF5BD16A) else Color.White.copy(alpha = .9f), Offset(0f, top),
                Size(barW * fill, bh), androidx.compose.ui.geometry.CornerRadius(bh / 2f))
            if (peak > 0f) {
                val px = barW / 1.12f
                drawLine(CaptureColors.Accent, Offset(px, top - 4.dp.toPx()), Offset(px, top + bh + 4.dp.toPx()), 2.dp.toPx())
            }
        }
        if (distanceLabel != null) {
            Text(distanceLabel, fontFamily = X14uFont, fontSize = dpText(10.5f), color = Color.White,
                maxLines = 1, softWrap = false,
                modifier = Modifier.align(Alignment.CenterEnd))
        }
    }
}

/** A star under the loupe (Dec 18): place in the window (0..1), ring size (share of the window's width), colour 0..1. */
internal data class StarRing(val u: Float, val v: Float, val radius: Float, val colour: Float, val compared: Boolean)

private val StarRed = Color(0xFFD9534F)
private val StarYellow = Color(0xFFE8C14A)
private val StarGreen = Color(0xFF4CAF50)

/** 0 red → 0.5 yellow → 1 green. */
private fun starRingColour(t: Float): Color {
    val k = t.coerceIn(0f, 1f)
    return if (k < .5f) androidx.compose.ui.graphics.lerp(StarRed, StarYellow, k * 2f)
    else androidx.compose.ui.graphics.lerp(StarYellow, StarGreen, (k - .5f) * 2f)
}

/** The native snapshot (NativePreviewEngine.starPeakSnapshot) → (reading number, rings); null: none yet. */
internal fun parseStarRings(json: String): Pair<Long, List<StarRing>>? = runCatching {
    val o = org.json.JSONObject(json)
    if (!o.has("seq")) return@runCatching null
    val a = o.getJSONArray("stars")
    o.getLong("seq") to (0 until a.length()).map { i ->
        val s = a.getJSONArray(i)
        StarRing(s.getDouble(0).toFloat(), s.getDouble(1).toFloat(), s.getDouble(2).toFloat(), s.getDouble(3).toFloat(),
            s.getInt(4) == 1)
    }
}.getOrNull()
