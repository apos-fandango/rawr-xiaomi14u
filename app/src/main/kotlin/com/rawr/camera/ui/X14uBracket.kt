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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import kotlin.math.abs
import kotlin.math.roundToInt

// ---- X14U exposure bracketing in Burst (Dec 13) ----------------------------------------------------------------------
// Idea from a friend of the user (lower / upper exposure limit, a burst spread between them). Our change (user liked
// the mockup): the limits are two handles on one ruler, not buttons under the EV control. On, the Burst shutter takes
// one set per tap; FPS / PRE beside it give way to the frames and the range, both opening the panel above the shutter.

/** The metered shutter as the badge shows it ("1/500", "0.5"). */
internal fun bracketShutterLabel(ns: Long): String {
    val s = ns / 1e9
    return if (s >= .3) "%.1f".format(java.util.Locale.US, s).removeSuffix(".0") + "s"
    else "1/" + (1.0 / s).roundToInt()
}

/** The badge at the top left in Burst with bracketing on: frames, the shutter span around the meter, the fixed ISO. */
internal fun bracketBadge(v: BracketSettings.Values, meterS: Double?, meterIso: Int?): String {
    val head = "BRACKET ${v.frames}"
    if (meterS == null || meterS <= 0.0 || meterIso == null) return head
    val ns = (meterS * 1e9).toLong()
    val lo = bracketShutterLabel(BracketSettings.shutterNs(ns, v.lowEv))
    val hi = bracketShutterLabel(BracketSettings.shutterNs(ns, v.highEv))
    return "$head · $lo–$hi · ISO $meterIso"
}

/** The panel above the shutter: the frame count chips over the two-handle ruler (-3..+3 EV in thirds). */
@Composable
internal fun bracketEditor(): X14uEditor {
    val v by BracketSettings.values.collectAsState()
    val frames = BracketSettings.FRAMES
    val span = BracketSettings.MAX_THIRDS - BracketSettings.MIN_THIRDS
    val low = v.lowThirds - BracketSettings.MIN_THIRDS
    val high = v.highThirds - BracketSettings.MIN_THIRDS
    val marks = v.evs().map { (it * 3.0 - BracketSettings.MIN_THIRDS).toFloat() }
    val value = "${BracketSettings.evLabel(v.lowThirds)} … ${BracketSettings.evLabel(v.highThirds)} EV · step " +
        BracketSettings.stepLabel(v.stepEv)
    return X14uEditor.Stacked(
        top = X14uEditor.Chips(frames.map { "$it" }, frames.indexOf(v.frames)) { i ->
            BracketSettings.update(v.copy(frames = frames[i]))
        },
        below = X14uEditor.RangeRuler(
            count = span + 1,
            low = low,
            high = high,
            valueText = value,
            label = { i -> (i + BracketSettings.MIN_THIRDS).takeIf { it % 3 == 0 }?.let { BracketSettings.evLabel(it) } },
            major = { i -> (i + BracketSettings.MIN_THIRDS) % 3 == 0 },
            center = -BracketSettings.MIN_THIRDS,
            marks = marks,
            onReset = { BracketSettings.update(v.copy(lowThirds = -6, highThirds = 6)) },
            onRange = { lo, hi ->
                BracketSettings.update(BracketSettings.values.value.copy(
                    lowThirds = lo + BracketSettings.MIN_THIRDS, highThirds = hi + BracketSettings.MIN_THIRDS))
            }
        )
    )
}

/**
 * The two-handle ruler: the whole scale in view (it doesn't scroll), drawn like [X14uRuler] (ticks, labels, the value
 * over the middle). A drag moves the handle nearer the finger; a tap brings the nearer handle there; a double tap
 * puts the default back. The handles can meet (a set at one exposure) but not cross.
 */
@Composable
internal fun X14uRangeRuler(editor: X14uEditor.RangeRuler, modifier: Modifier) {
    val count = editor.count
    if (count < 2) return
    val haptics = LocalCaptureHaptics.current
    val measurer = rememberTextMeasurer()
    val latest by rememberUpdatedState(editor)
    // 0 = low, 1 = high while dragging; -1 none.
    var grabbed by remember { mutableIntStateOf(-1) }
    val labelStyle = TextStyle(fontFamily = X14uFont, fontSize = dpText(10f))
    val enabled = editor.enabled
    val classic = isClassicStyle()
    Box(modifier.fillMaxHeight()) {
        Text(
            editor.valueText,
            fontFamily = X14uFont,
            fontSize = dpText(13f),
            color = when {
                !enabled -> Color.White.copy(alpha = .4f)
                classic -> CaptureColors.Accent
                else -> Color.White
            },
            maxLines = 1,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 2.dp)
        )
        Canvas(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .pointerInput(enabled, count) {
                    if (!enabled) return@pointerInput
                    val inset = 14.dp.toPx()
                    fun indexAt(x: Float): Int {
                        val step = (size.width - 2 * inset) / (count - 1)
                        return ((x - inset) / step).roundToInt().coerceIn(0, count - 1)
                    }
                    detectTapGestures(
                        onDoubleTap = { haptics.selection(); latest.onReset() },
                        onTap = { pos ->
                            val i = indexAt(pos.x)
                            val r = latest
                            // The nearer handle comes to the tap (the low one when they meet and the tap is left of them).
                            val moveLow = abs(i - r.low) < abs(i - r.high) || (r.low == r.high && i < r.low)
                            val lo = if (moveLow) minOf(i, r.high) else r.low
                            val hi = if (moveLow) r.high else maxOf(i, r.low)
                            if (lo != r.low || hi != r.high) {
                                haptics.detent()
                                r.onRange(lo, hi)
                            }
                        }
                    )
                }
                .pointerInput(enabled, count) {
                    if (!enabled) return@pointerInput
                    val inset = 14.dp.toPx()
                    fun indexAt(x: Float): Int {
                        val step = (size.width - 2 * inset) / (count - 1)
                        return ((x - inset) / step).roundToInt().coerceIn(0, count - 1)
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { pos ->
                            val i = indexAt(pos.x)
                            val r = latest
                            grabbed = when {
                                r.low == r.high -> if (i < r.low) 0 else 1
                                abs(i - r.low) <= abs(i - r.high) -> 0
                                else -> 1
                            }
                        },
                        onDragEnd = { grabbed = -1 },
                        onDragCancel = { grabbed = -1 }
                    ) { change, _ ->
                        change.consume()
                        val i = indexAt(change.position.x)
                        val r = latest
                        val lo = if (grabbed == 0) minOf(i, r.high) else r.low
                        val hi = if (grabbed == 1) maxOf(i, r.low) else r.high
                        if (lo != r.low || hi != r.high) {
                            val moved = if (grabbed == 0) lo else hi
                            if (r.major(moved)) haptics.detent() else haptics.sliderTick()
                            r.onRange(lo, hi)
                        }
                    }
                }
                .semantics { contentDescription = "Bracket range ${editor.valueText}" }
        ) {
            val inset = 14.dp.toPx()
            val step = (size.width - 2 * inset) / (count - 1)
            fun xOf(i: Float) = inset + i * step
            val tickBottom = size.height - 12.dp.toPx()
            val labelY = tickBottom - 30.dp.toPx()
            val dim = if (enabled) 1f else .4f
            val accent = CaptureColors.Accent
            // The range between the handles.
            val bandTop = tickBottom - 16.dp.toPx()
            drawRect(accent.copy(alpha = .18f * dim), Offset(xOf(editor.low.toFloat()), bandTop),
                Size(xOf(editor.high.toFloat()) - xOf(editor.low.toFloat()), tickBottom - bandTop))
            for (i in 0 until count) {
                val x = xOf(i.toFloat())
                val isMajor = editor.major(i)
                val isCenter = i == editor.center
                val h = when { isCenter -> 18.dp.toPx(); isMajor -> 13.dp.toPx(); else -> 8.dp.toPx() }
                drawLine(
                    Color.White.copy(alpha = (if (isCenter) 1f else if (isMajor) .9f else .5f) * dim),
                    Offset(x, tickBottom - h), Offset(x, tickBottom),
                    strokeWidth = if (isMajor || isCenter) 1.6.dp.toPx() else 1.dp.toPx()
                )
                editor.label(i)?.let { text ->
                    val layout = measurer.measure(text, labelStyle)
                    drawText(layout, color = Color.White.copy(alpha = .5f * dim),
                        topLeft = Offset(x - layout.size.width / 2f, labelY))
                }
            }
            // A dot under the scale where each frame falls.
            for (m in editor.marks) drawCircle(accent.copy(alpha = dim), 2.6.dp.toPx(), Offset(xOf(m), tickBottom + 6.dp.toPx()))
            // The handles: rounded bars over the scale, the one in hand a little wider.
            for ((k, i) in listOf(editor.low, editor.high).withIndex()) {
                val w = (if (grabbed == k) 8.dp else 6.dp).toPx()
                val top = tickBottom - 22.dp.toPx()
                drawRoundRect(accent.copy(alpha = dim), Offset(xOf(i.toFloat()) - w / 2f, top), Size(w, tickBottom + 2.dp.toPx() - top),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w / 2f, w / 2f))
            }
        }
    }
}

/** Beside the shutter while bracketing is on (FPS / PRE give way): the frame count and the range; both open the panel. */
@Composable
internal fun X14uBracketToggles(enabled: Boolean, pillModifier: Modifier) {
    val v by BracketSettings.values.collectAsState()
    val open = { if (enabled) X14uPickerState.toggle(X14uPickerState.BURST_BRACKET) }
    val range = if (v.lowThirds == -v.highThirds) "±${BracketSettings.evLabel(v.highThirds).removePrefix("+")}"
        else "${BracketSettings.evLabel(v.lowThirds)}/${BracketSettings.evLabel(v.highThirds)}"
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
            label = "$range EV",
            active = true,
            testTag = "capture_x14u_bracket_range",
            contentDescription = "Bracket from ${BracketSettings.evLabel(v.lowThirds)} to ${BracketSettings.evLabel(v.highThirds)} EV. Tap for the bracket panel.",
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
