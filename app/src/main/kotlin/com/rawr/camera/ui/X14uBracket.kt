package com.rawr.camera.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.rawr.camera.burst.BracketSettings
import com.rawr.camera.model.BurstUiState
import com.rawr.camera.model.Orientation
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.Layers
import kotlin.math.roundToInt

// ---- X14U exposure bracketing in Burst (Dec 13) ----------------------------------------------------------------------
// Idea from Oleg Seknin (lower / upper exposure limit, a burst spread between them). Our change (user liked
// the mockup): the limits are two handles on one ruler, not buttons under the EV control. On, the Burst shutter takes
// one set per tap; FPS / PRE beside it give way to the frames and the range, both opening the panel above the shutter.

/** The metered shutter as the badge shows it ("1/500", "0.5"). */
internal fun bracketShutterLabel(ns: Long): String {
    val s = ns / 1e9
    return if (s >= .3) "%.1f".format(java.util.Locale.US, s).removeSuffix(".0") + "s"
    else "1/" + (1.0 / s).roundToInt()
}

/** The badge at the top left in Burst with bracketing on: frames, step, the shutter span around the meter, ISO. */
internal fun bracketBadge(v: BracketSettings.Values, meterS: Double?, meterIso: Int?): String {
    val head = "BRACKET ${v.frames} · ${BracketSettings.stepLabel(v.stepThirds)} EV" +
        if (v.centerThirds != 0) " · ${BracketSettings.evLabel(v.centerThirds)}" else ""
    if (meterS == null || meterS <= 0.0 || meterIso == null) return head
    val ns = (meterS * 1e9).toLong()
    val lo = bracketShutterLabel(BracketSettings.shutterNs(ns, v.lowThirds / 3.0))
    val hi = bracketShutterLabel(BracketSettings.shutterNs(ns, v.highThirds / 3.0))
    return "$head · $lo–$hi · ISO $meterIso"
}

/**
 * The bracket panel (Dec 13, user's second mockup): it takes the exposure row and the slot above the shutter (the row
 * is hidden while it is open). FRAMES and STEP chips set the set; the ruler below shows where the frames fall, and a
 * drag or tap on it slides the whole set (an extra: left at 0, nothing changes). A step too wide for the frame count
 * (past ±4 EV) is dimmed. A tap on the picture closes the panel.
 */
@Composable
internal fun X14uBracketPanel(orientation: Orientation, modifier: Modifier = Modifier) {
    val v by BracketSettings.values.collectAsState()
    val frames = BracketSettings.FRAMES
    val steps = BracketSettings.STEPS
    val labelColor = Color.White.copy(alpha = .55f)
    Column(modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("FRAMES", color = labelColor, fontFamily = X14uFont, fontSize = dpText(10f), maxLines = 1,
                modifier = Modifier.width(52.dp))
            X14uChoiceChips(frames.map { "$it" }, frames.indexOf(v.frames), true, orientation,
                Modifier.weight(1f).height(32.dp), { i -> BracketSettings.update(v.copy(frames = frames[i])) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("STEP EV", color = labelColor, fontFamily = X14uFont, fontSize = dpText(10f), maxLines = 1,
                modifier = Modifier.width(52.dp))
            val tooWide = steps.indices.filter { !BracketSettings.fits(v.frames, steps[it]) }.toSet()
            X14uChoiceChips(steps.map { BracketSettings.stepLabel(it) }, steps.indexOf(v.stepThirds), true, orientation,
                Modifier.weight(1f).height(32.dp), { i ->
                    if (i !in tooWide) BracketSettings.update(v.copy(stepThirds = steps[i]))
                }, dim = tooWide)
        }
        X14uBracketRuler(v, Modifier.fillMaxWidth().weight(1f))
    }
}

/**
 * The scale −4..+4 EV in thirds, all in view (it doesn't scroll), drawn like [X14uRuler]'s ticks and labels: the set's
 * range lit, a dot per frame, a taller tick at the meter, the range written above the scale (clear of the labels).
 * A drag slides the whole set by thirds; a tap centres it there; a double tap puts it back on the meter.
 */
@Composable
private fun X14uBracketRuler(v: BracketSettings.Values, modifier: Modifier) {
    val haptics = LocalCaptureHaptics.current
    val measurer = rememberTextMeasurer()
    val latest by rememberUpdatedState(v)
    var dragging by remember { mutableStateOf(false) }
    val labelStyle = TextStyle(fontFamily = X14uFont, fontSize = dpText(10f))
    val max = BracketSettings.MAX_THIRDS
    val count = 2 * max + 1
    val classic = isClassicStyle()
    fun slideTo(center: Int) {
        val now = latest
        val room = max - now.halfSpanThirds
        val c = center.coerceIn(-room, room)
        if (c != now.centerThirds) {
            if (c % 3 == 0) haptics.detent() else haptics.sliderTick()
            BracketSettings.update(now.copy(centerThirds = c))
        }
    }
    Column(modifier) {
        Text(
            "${BracketSettings.evLabel(v.lowThirds)} … ${BracketSettings.evLabel(v.highThirds)} EV" +
                if (v.centerThirds != 0) " · set at ${BracketSettings.evLabel(v.centerThirds)}" else "",
            fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1,
            color = if (classic) CaptureColors.Accent else Color.White,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Canvas(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(Unit) {
                    val inset = 14.dp.toPx()
                    fun thirdsAt(x: Float): Int {
                        val step = (size.width - 2 * inset) / (count - 1)
                        return ((x - inset) / step).roundToInt().coerceIn(0, count - 1) - max
                    }
                    detectTapGestures(
                        onDoubleTap = { haptics.selection(); BracketSettings.update(latest.copy(centerThirds = 0)) },
                        onTap = { pos -> slideTo(thirdsAt(pos.x)) }
                    )
                }
                .pointerInput(Unit) {
                    val inset = 14.dp.toPx()
                    var grabOffset = 0
                    fun thirdsAt(x: Float): Int {
                        val step = (size.width - 2 * inset) / (count - 1)
                        return ((x - inset) / step).roundToInt().coerceIn(0, count - 1) - max
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { pos ->
                            dragging = true
                            // The set keeps its place under the finger (grabbed anywhere, not jumping to it).
                            grabOffset = latest.centerThirds - thirdsAt(pos.x)
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false }
                    ) { change, _ ->
                        change.consume()
                        slideTo(thirdsAt(change.position.x) + grabOffset)
                    }
                }
                .semantics { contentDescription = "Bracket set from ${BracketSettings.evLabel(v.lowThirds)} to ${BracketSettings.evLabel(v.highThirds)} EV" }
        ) {
            val inset = 14.dp.toPx()
            val step = (size.width - 2 * inset) / (count - 1)
            fun xOf(thirds: Float) = inset + (thirds + max) * step
            val tickBottom = size.height - 16.dp.toPx()
            val accent = CaptureColors.Accent
            val bandTop = tickBottom - 16.dp.toPx()
            val lo = xOf(v.lowThirds.toFloat())
            val hi = xOf(v.highThirds.toFloat())
            drawRoundRect(accent.copy(alpha = if (dragging) .3f else .18f), Offset(lo - 5.dp.toPx(), bandTop),
                Size(hi - lo + 10.dp.toPx(), tickBottom - bandTop),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx(), 4.dp.toPx()))
            for (t in -max..max) {
                val x = xOf(t.toFloat())
                val major = t % 3 == 0
                val center = t == 0
                val h = when { center -> 18.dp.toPx(); major -> 12.dp.toPx(); else -> 7.dp.toPx() }
                drawLine(
                    Color.White.copy(alpha = if (center) 1f else if (major) .85f else .45f),
                    Offset(x, tickBottom - h), Offset(x, tickBottom),
                    strokeWidth = if (major || center) 1.6.dp.toPx() else 1.dp.toPx()
                )
                // Labels under the scale every whole stop (−4 … +4): clear of the range text above.
                if (major) {
                    val layout = measurer.measure(BracketSettings.evLabel(t), labelStyle)
                    drawText(layout, color = Color.White.copy(alpha = .5f),
                        topLeft = Offset(x - layout.size.width / 2f, tickBottom + 3.dp.toPx()))
                }
            }
            // A dot on the scale where each frame falls.
            for (ev in v.evs()) drawCircle(accent, 4.dp.toPx(), Offset(xOf((ev * 3).toFloat()), bandTop + 4.dp.toPx()))
        }
    }
}

/** Beside the shutter while bracketing is on (FPS / PRE give way): the frame count and the step; both open the panel. */
@Composable
internal fun X14uBracketToggles(enabled: Boolean, pillModifier: Modifier) {
    val v by BracketSettings.values.collectAsState()
    val open = { if (enabled) X14uPickerState.toggle(X14uPickerState.BURST_BRACKET) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        CompactSidePill(
            icon = Icons.Outlined.Layers,
            label = "${v.frames} FR",
            active = true,
            testTag = "capture_x14u_bracket_frames",
            contentDescription = "Bracket of ${v.frames} frames. Tap for the bracket panel.",
            onClick = open,
            minWidth = SidePillWidth,
            modifier = pillModifier
        )
        CompactSidePill(
            icon = X14uIcons.Sun,
            label = "${BracketSettings.stepLabel(v.stepThirds)} EV",
            active = true,
            testTag = "capture_x14u_bracket_step",
            contentDescription = "Bracket steps of ${BracketSettings.stepLabel(v.stepThirds)} EV. Tap for the bracket panel.",
            onClick = open,
            minWidth = SidePillWidth,
            modifier = pillModifier
        )
    }
}

/**
 * The Burst shutter while bracketing is on: a tap takes one set (user's choice: no repeat on hold). Ready, the frame
 * count on the button inside the dashed burst ring; running, the ring fills frame by frame.
 */
@Composable
internal fun X14uBracketShutter(burst: BurstUiState, frames: Int, orientation: Orientation, onShoot: () -> Unit) {
    val haptics = LocalCaptureHaptics.current
    val shoot by rememberUpdatedState(onShoot)
    val running by rememberUpdatedState(burst.running)
    var pressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(if (pressed) .94f else 1f, tween(90), label = "bracketPressScale")
    val accent = CaptureColors.Accent
    val classic = isClassicStyle()
    val total = if (burst.running) burst.limit.coerceAtLeast(1) else frames
    val progress = if (burst.running) (burst.shots.toFloat() / total).coerceIn(0f, 1f) else 0f
    Box(
        Modifier
            .size(CaptureDimens.ShutterOuter)
            .testTag(CaptureTestTags.SHUTTER)
            .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
            .semantics {
                role = Role.Button
                contentDescription = if (burst.running) "Bracket, ${burst.shots} of $total photos."
                else "Bracket shutter. Tap to take a set of $frames photos."
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        if (!running) {
                            haptics.capture()
                            shoot()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(CaptureDimens.ShutterOuter)) {
            val outline = 2.dp.toPx()
            val r = size.minDimension / 2f
            if (classic) drawMetalKnob(center, r, ring = ClassicColors.Red, pressed = pressed)
            else drawCircle(Color.White.copy(alpha = .86f), radius = r - outline / 2f, style = Stroke(outline))
            if (burst.running) {
                val w = 4.dp.toPx()
                drawArc(accent, -90f, 360f * progress, false, Offset(w / 2f, w / 2f), Size(size.width - w, size.height - w),
                    style = Stroke(w, cap = StrokeCap.Round))
            } else {
                val dash = 3.dp.toPx()
                drawCircle(Color.White.copy(alpha = .9f), radius = r - 5.5.dp.toPx(),
                    style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
            }
        }
        val inner = if (burst.running) CaptureDimens.ShutterInner - 6.dp else CaptureDimens.ShutterInner - 12.dp
        Box(
            Modifier.size(inner).then(
                if (classic) Modifier else Modifier.background(Color(0xFFF5F5F5).copy(alpha = if (pressed) .8f else 1f), CircleShape)
            ),
            contentAlignment = Alignment.Center
        ) {
            Column(Modifier.uprightInLandscape(orientation), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (burst.running) "${burst.shots}/$total" else "$frames",
                    color = if (classic) ClassicColors.Engraved else Color(0xFF1A1A1A), fontFamily = X14uFont,
                    fontWeight = FontWeight.Medium, fontSize = dpText(if (burst.running) 15f else 18f), maxLines = 1
                )
                Text(
                    "BKT", color = if (classic) ClassicColors.EngravedDim else Color(0xFF555555), fontFamily = X14uFont,
                    fontSize = dpText(9f), maxLines = 1
                )
            }
        }
    }
}
