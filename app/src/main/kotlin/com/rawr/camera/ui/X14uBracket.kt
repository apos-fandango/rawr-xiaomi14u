package com.rawr.camera.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
// one set per tap; FPS / PRE beside it give way to the frames and the step, both opening the panel (Dec 13: a sheet
// like Timed burst, also opened by the top-bar icon).

/** The metered shutter as the badge shows it ("1/500", "0.5"). */
internal fun bracketShutterLabel(ns: Long): String {
    val s = ns / 1e9
    return if (s >= .3) "%.1f".format(java.util.Locale.US, s).removeSuffix(".0") + "s"
    else "1/" + (1.0 / s).roundToInt()
}

/** The badge at the top left in Burst with bracketing on: frames, step, the shutter span around the meter, ISO. */
internal fun bracketBadge(v: BracketSettings.Values, meterS: Double?, meterIso: Int?): String {
    val head = "BRACKET ${v.frames} · ${BracketSettings.stepLabel(v.stepThirds)} EV" +
        if (!v.centred) " · ${BracketSettings.evLabel(v.lowThirds)}…${BracketSettings.evLabel(v.highThirds)}" else ""
    if (meterS == null || meterS <= 0.0 || meterIso == null) return head
    val ns = (meterS * 1e9).toLong()
    val lo = bracketShutterLabel(BracketSettings.shutterNs(ns, v.lowThirds / 3.0))
    val hi = bracketShutterLabel(BracketSettings.shutterNs(ns, v.highThirds / 3.0))
    return "$head · $lo–$hi · ISO $meterIso"
}

/**
 * The bracket panel (Dec 13, user's third mockup): the same sheet as Timed burst, opened by the top-bar icon or the
 * FR / EV pills beside the shutter. Off / On, FRAMES and STEP chips, Tripod | Handheld (OIS), and the ruler where the
 * frames fall: a drag or tap slides the whole set (an extra: left at 0, nothing changes). A step too wide for the
 * frame count (past ±4 EV) is dimmed. Landscape: two columns, the ruler on the right at full height.
 */
/** X14U bracket preview (Dec 13): the frame held on the ruler (its EV from the meter), for the badge and the panel. */
internal object BracketPreviewUi {
    var ev by mutableStateOf<Double?>(null)
}

@Composable
internal fun X14uBracketPanel(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    /** Dec 13 (Oleg Seknin): a held frame's EV for the viewfinder preview; null = released. */
    onPreview: (Double?) -> Unit = {}
) {
    val v by BracketSettings.values.collectAsState()
    val frames = BracketSettings.FRAMES
    val steps = BracketSettings.STEPS
    // While a frame is held the panel clears away but for the ruler (left in place under the finger), so the picture
    // shows that frame's exposure.
    val previewing = BracketPreviewUi.ev != null
    val fade = Modifier.alpha(if (previewing) 0f else 1f)
    val chips: @Composable () -> Unit = {
        Column(fade, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Dec 13: a trimmed / extended set can have any count 2..9; the chips regroup it where it is.
            X14uSheetLabel(if (v.frames in frames) "Frames" else "Frames (now ${v.frames})")
            X14uSegments(frames.map { "$it" }, frames.indexOf(v.frames).takeIf { it >= 0 },
                { BracketSettings.update(v.regrouped(frames[it], v.stepThirds)) })
            X14uSheetLabel("Step EV")
            X14uSegments(steps.map { BracketSettings.stepLabel(it) }, steps.indexOf(v.stepThirds),
                { BracketSettings.update(v.regrouped(v.frames, steps[it])) },
                enabled = { BracketSettings.fits(v.frames, steps[it]) })
            X14uSheetLabel("Held")
            X14uSegments(listOf("Tripod", "Handheld"), if (v.tripod) 0 else 1, { BracketSettings.update(v.copy(tripod = it == 0)) })
        }
    }
    val rulerLabel: @Composable () -> Unit = { Box(fade) { X14uSheetLabel("Set · hold an end to see it, a frame to trim, outside to add") } }
    X14uSheet("EXPOSURE BRACKET", onClose, modifier.testTag("x14u_bracket_panel"), icon = X14uIcons.Bracket, clear = previewing) {
        Box(fade) {
            X14uSegments(listOf("Off", "On"), if (v.enabled) 1 else 0, { BracketSettings.setEnabled(it == 1) })
        }
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f)) { chips() }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rulerLabel()
                    X14uBracketRuler(v, Modifier.fillMaxWidth().height(120.dp), onPreview)
                }
            }
        } else {
            chips()
            rulerLabel()
            X14uBracketRuler(v, Modifier.fillMaxWidth().height(96.dp), onPreview)
        }
        Box(fade) { X14uSheetDivider() }
        Text(
            if (v.tripod) "Tripod: OIS off and a short settle before the first frame." else "Handheld: OIS as set; merge with Align Handheld.",
            color = Color.White.copy(alpha = .45f), fontFamily = X14uFont, fontSize = dpText(11f), modifier = fade
        )
    }
}

/**
 * The scale −4..+4 EV in thirds, all in view (it doesn't scroll), in the WB / exposure rulers' style (Classic and
 * Bronze: behind the glass window with knurled ends): the range written at the top, the stop labels under it, the
 * ticks at the bottom with an accent mark per frame (the middle one taller). Dec 13 (user): taller than the first
 * panel's so it reads easily.
 * Touch: a tap centres the set there, a double tap puts it back on the meter, a drag slides it. Dec 13 (Oleg Seknin:
 * see the extremes): press and hold (~0.3 s) previews the nearest frame in the viewfinder ([onPreview]); dragging
 * while held slides the set and the preview follows; release ends it.
 */
@Composable
private fun X14uBracketRuler(v: BracketSettings.Values, modifier: Modifier, onPreview: (Double?) -> Unit) {
    val haptics = LocalCaptureHaptics.current
    val measurer = rememberTextMeasurer()
    val preview by rememberUpdatedState(onPreview)
    var dragging by remember { mutableStateOf(false) }
    var heldIndex by remember { mutableStateOf<Int?>(null) }
    val labelStyle = TextStyle(fontFamily = X14uFont, fontSize = dpText(11f))
    val max = BracketSettings.MAX_THIRDS
    val count = 2 * max + 1
    val classic = isClassicStyle()
    val knurl = if (classic) 30.dp else 0.dp
    // Dec 13 (Oleg: the held frame's preview didn't follow a slide): the settings' current values, not the composed
    // [v] (that one only catches up on the next recomposition, so a drag compared and previewed stale values).
    fun now() = BracketSettings.values.value
    // The set's low end to [low] (kept on the ruler).
    fun slideLowTo(low: Int) {
        val now = now()
        val next = now.slid(low - now.lowThirds)
        if (next.lowThirds != now.lowThirds) {
            if (next.lowThirds % 3 == 0) haptics.detent() else haptics.sliderTick()
            BracketSettings.update(next)
        }
    }
    // A tap: the set's middle there.
    fun centreAt(at: Int) {
        val now = now()
        slideLowTo(Math.floorDiv(2 * at - now.spanThirds, 2))
    }
    fun showHeld() {
        val i = heldIndex ?: return
        val ev = now().evs().getOrNull(i) ?: return
        BracketPreviewUi.ev = ev
        preview(ev)
    }
    // Released, closed or gone: the viewfinder goes back to normal.
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            if (BracketPreviewUi.ev != null) {
                BracketPreviewUi.ev = null
                preview(null)
            }
        }
    }
    Box(
        modifier.then(
            if (classic) Modifier.classicWindow()
            else Modifier.background(X14uPanelStyle.Track, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
        )
    ) {
        Text(
            "${BracketSettings.evLabel(v.lowThirds)} … ${BracketSettings.evLabel(v.highThirds)} EV" +
                (if (v.frames !in BracketSettings.FRAMES) " · ${v.frames} frames" else "") +
                (heldIndex?.let { i -> v.evs().getOrNull(i)?.let { " · seeing %+.1f".format(java.util.Locale.US, it).replace("-", "−") } } ?: ""),
            fontFamily = X14uFont, fontSize = dpText(13f), maxLines = 1, color = CaptureColors.Accent,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp)
        )
        Canvas(
            Modifier
                .fillMaxSize()
                .padding(horizontal = knurl)
                .pointerInput(Unit) {
                    val inset = 14.dp.toPx()
                    fun thirdsAt(x: Float): Int {
                        val step = (size.width - 2 * inset) / (count - 1)
                        return ((x - inset) / step).roundToInt().coerceIn(0, count - 1) - max
                    }
                    var lastTapMs = 0L
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        // Up, a move past the slop, or (null) still held after 300 ms.
                        val first: String? = withTimeoutOrNull(300L) {
                            var outcome: String? = null
                            while (outcome == null) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                outcome = when {
                                    c == null || !c.pressed -> "up"
                                    (c.position - down.position).getDistance() > slop -> "move"
                                    else -> null
                                }
                            }
                            outcome
                        }
                        when (first) {
                            "up" -> {
                                val now = android.os.SystemClock.uptimeMillis()
                                if (now - lastTapMs < 300L) {
                                    haptics.selection()
                                    BracketSettings.update(now().copy(low = null))
                                    lastTapMs = 0L
                                } else {
                                    centreAt(thirdsAt(down.position.x))
                                    lastTapMs = now
                                }
                            }
                            else -> {
                                val held = first == null
                                if (held) {
                                    // Dec 13 (Oleg Seknin): held on an end = see it; on a frame inside = the set ends
                                    // there on that side (the rest dropped); outside = frames added at the step out to
                                    // there. Either way the new end is previewed.
                                    val at = thirdsAt(down.position.x)
                                    val cur = now()
                                    val step = cur.stepThirds
                                    when {
                                        at < cur.lowThirds - (step + 1) / 2 -> {
                                            val room = minOf((cur.lowThirds - at + step - 1) / step,
                                                (cur.lowThirds + max) / step, BracketSettings.MAX_FRAMES - cur.frames)
                                            if (room > 0) BracketSettings.update(cur.copy(frames = cur.frames + room,
                                                low = cur.lowThirds - room * step))
                                            heldIndex = 0
                                        }
                                        at > cur.highThirds + (step + 1) / 2 -> {
                                            val room = minOf((at - cur.highThirds + step - 1) / step,
                                                (max - cur.highThirds) / step, BracketSettings.MAX_FRAMES - cur.frames)
                                            if (room > 0) BracketSettings.update(cur.copy(frames = cur.frames + room,
                                                low = cur.lowThirds))
                                            heldIndex = now().frames - 1
                                        }
                                        else -> {
                                            val i = ((at - cur.lowThirds).toDouble() / step).roundToInt().coerceIn(0, cur.frames - 1)
                                            val last = cur.frames - 1
                                            // A frame inside belongs to the nearer end's side (the middle one: the side
                                            // the finger is on).
                                            val lowSide = i < last - i || (i == last - i && at < cur.lowThirds + i * step)
                                            heldIndex = when {
                                                i == 0 || i == last -> i
                                                lowSide && cur.frames - i >= BracketSettings.MIN_FRAMES -> {
                                                    BracketSettings.update(cur.copy(frames = cur.frames - i, low = cur.lowThirds + i * step))
                                                    0
                                                }
                                                !lowSide && i + 1 >= BracketSettings.MIN_FRAMES -> {
                                                    BracketSettings.update(cur.copy(frames = i + 1, low = cur.lowThirds))
                                                    i
                                                }
                                                else -> i
                                            }
                                        }
                                    }
                                    haptics.detent()
                                    showHeld()
                                }
                                val grabOffset = now().lowThirds - thirdsAt(down.position.x)

                                dragging = true
                                try {
                                    while (true) {
                                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        if (!c.pressed) break
                                        c.consume()
                                        val before = now().lowThirds
                                        slideLowTo(thirdsAt(c.position.x) + grabOffset)
                                        if (held && now().lowThirds != before) showHeld()
                                    }
                                } finally {
                                    dragging = false
                                    if (heldIndex != null) {
                                        heldIndex = null
                                        BracketPreviewUi.ev = null
                                        preview(null)
                                    }
                                }
                            }
                        }
                    }
                }
                .semantics { contentDescription = "Bracket set from ${BracketSettings.evLabel(v.lowThirds)} to ${BracketSettings.evLabel(v.highThirds)} EV. Hold a frame to see it." }
        ) {
            val inset = 14.dp.toPx()
            val step = (size.width - 2 * inset) / (count - 1)
            fun xOf(thirds: Float) = inset + (thirds + max) * step
            val accent = CaptureColors.Accent
            val tickBottom = size.height - 8.dp.toPx()
            val labelTop = 28.dp.toPx()
            val lo = xOf(v.lowThirds.toFloat())
            val hi = xOf(v.highThirds.toFloat())
            val bandTop = tickBottom - 26.dp.toPx()
            drawRoundRect(accent.copy(alpha = if (dragging) .26f else .14f), Offset(lo - 6.dp.toPx(), bandTop),
                Size(hi - lo + 12.dp.toPx(), tickBottom - bandTop),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx(), 4.dp.toPx()))
            for (t in -max..max) {
                val x = xOf(t.toFloat())
                val major = t % 3 == 0
                val h = if (major) 14.dp.toPx() else 8.dp.toPx()
                drawLine(
                    Color.White.copy(alpha = if (major) .8f else .4f),
                    Offset(x, tickBottom - h), Offset(x, tickBottom),
                    strokeWidth = if (major) 1.5.dp.toPx() else 1.dp.toPx()
                )
                if (major) {
                    val layout = measurer.measure(BracketSettings.evLabel(t), labelStyle)
                    drawText(layout, color = Color.White.copy(alpha = if (t == 0) .85f else .5f),
                        topLeft = Offset(x - layout.size.width / 2f, labelTop))
                }
            }
            // An accent mark where each frame falls, the middle frame's taller; the held one thick, the rest dimmed.
            val evs = v.evs()
            val held = heldIndex
            evs.forEachIndexed { i, ev ->
                val x = xOf((ev * 3).toFloat())
                val mid = i == evs.size / 2
                val isHeld = held == i
                if (isHeld) drawCircle(accent.copy(alpha = .3f), 11.dp.toPx(), Offset(x, tickBottom - 13.dp.toPx()))
                drawLine(accent.copy(alpha = if (held == null || isHeld) 1f else .4f),
                    Offset(x, tickBottom - (if (mid || isHeld) 26.dp else 20.dp).toPx()), Offset(x, tickBottom),
                    strokeWidth = (if (isHeld) 4.dp else if (mid) 3.dp else 2.dp).toPx(), cap = StrokeCap.Round)
            }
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
