package com.rawr.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Dec 12 (user, mockups approved): one list of multi-frame effects, defined once, shown as the film recipe cards
 * wherever frames are combined: Long exposure's EFFECT strip, Night's PLAN strip and the burst viewer's Stack sheet,
 * each showing the effects that fit it. Same name, line, drawing and ribbon colour everywhere.
 */
internal enum class FrameEffect(val title: String, val line: String, val ribbon: Color) {
    SmoothMotion("Smooth motion", "Water, clouds and crowds blur smooth", Color(0xFF4F8FBF)),
    LightTrails("Light trails", "Moving lights draw lines", Color(0xFFD1513B)),
    /** The viewer's name for the same lighten stack: a night-sky run gives star trails. */
    LightAndStarTrails("Light and star trails", "Moving lights and stars draw lines", Color(0xFFD1513B)),
    RemoveMovers("Remove movers", "People and cars disappear", Color(0xFF5A9A6A)),
    /** Dec 23 (user): Night became Astro, so its point-stars plan is Stars. */
    Astro("Stars", "Sharp stars and a clean sky, up to 4 min", Color(0xFF6B5FC4)),
    /** Dec 17: Night's STAR TRAILS (live build-up, any length). */
    StarTrails("Star trails", "Stars draw arcs; stop when it looks right", Color(0xFF3F6FB0));
}

/** The effect a Night / Long exposure plan is. */
internal fun com.rawr.camera.night.NightPlan.effect(): FrameEffect = when (this) {
    com.rawr.camera.night.NightPlan.Astro -> FrameEffect.Astro
    com.rawr.camera.night.NightPlan.StarTrails -> FrameEffect.StarTrails
    com.rawr.camera.night.NightPlan.Smooth -> FrameEffect.SmoothMotion
    com.rawr.camera.night.NightPlan.Trails -> FrameEffect.LightTrails
}

/** Open / closed: the PLAN / EFFECT knob by the shutter toggles it, a card or another control closes it. */
internal object X14uEffectStripState {
    var open by mutableStateOf(false)
}

/**
 * Dec 12 (user): the time / length / fps / pre buttons by the shutter open a row of choices above it (the AE speed
 * row's chips) instead of cycling. One row at a time; it and the effect cards replace each other.
 */
internal object X14uPickerState {
    const val NIGHT_TIME = "pick.night_time"
    const val BURST_FPS = "pick.burst_fps"
    const val BURST_PRE = "pick.burst_pre"
    /** Jan 2: a long burst's most frames, in PRE's place. */
    const val BURST_FRAMES = "pick.burst_frames"
    /** Dec 13: exposure bracketing's panel (frames and the two-handle ruler); a tap on the picture closes it. */
    const val BURST_BRACKET = "pick.burst_bracket"
    var key by mutableStateOf<String?>(null)

    fun toggle(k: String) {
        key = if (key == k) null else k
        if (key != null) X14uEffectStripState.open = false
    }
}

/** One effect card: ribbon, drawing, name, line. The film recipe card's shape and colours. */
@Composable
internal fun X14uEffectCard(
    effect: FrameEffect,
    selected: Boolean,
    enabled: Boolean,
    width: Dp?,
    modifier: Modifier = Modifier,
    /** Dec 17: a toggle chip on the drawing (STAR TRAILS' "+ build-up video"): its label, on, and the toggle. */
    chip: Triple<String, Boolean, () -> Unit>? = null,
    /** Dec 18: the card's line where it means something else (the burst viewer's Star trails / Astro stacks). */
    line: String = effect.line,
    onClick: () -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    val cardFill = if (classic) Color(0xEB0A0A0A) else X14uPanelStyle.Track
    val engraved = if (classic) ClassicColors.Engraved else Color.White
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .then(if (width != null) Modifier.width(width) else Modifier)
            .heightIn(max = 120.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(cardFill)
            .cardRibbon(effect.ribbon.copy(alpha = if (classic) .75f else 1f))
            .then(
                if (selected) Modifier.border(1.2.dp, CaptureColors.Accent, shape)
                else Modifier.border(1.dp, Color.White.copy(alpha = .13f), shape)
            )
            .clickable(enabled = enabled) { haptics.selection(); onClick() }
            .testTag("x14u_effect_${effect.name}")
            .semantics { contentDescription = "${effect.title}: ${effect.line}" + if (selected) ". Selected" else "" }
    ) {
        Spacer(Modifier.height(CARD_RIBBON))
        // Clipped: the arcs reach past the drawing (they ran over the text, Dec 17).
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
            Canvas(Modifier.fillMaxSize()) { drawEffect(effect) }
        }
        // Dec 17 (user's screenshot): on a short card the drawing is a few dp tall and squashed the chip to an empty
        // line, so the chip sits on the title row.
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 5.dp, top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                effect.title, fontFamily = X14uFont, fontSize = dpText(12.5f),
                color = if (selected) CaptureColors.Accent else engraved, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            chip?.let { (label, on, toggle) ->
                Text(
                    (if (on) "✓ " else "+ ") + label, fontFamily = X14uFont, fontSize = dpText(10f),
                    color = if (on) Color(0xFF111111) else CaptureColors.Accent, maxLines = 1, softWrap = false,
                    modifier = Modifier.padding(start = 4.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (on) CaptureColors.Accent else Color.Black.copy(alpha = .55f))
                        .border(1.dp, CaptureColors.Accent, RoundedCornerShape(9.dp))
                        .clickable(enabled = enabled) { haptics.selection(); toggle() }
                        .padding(horizontal = 6.dp, vertical = 1.dp)
                        .testTag("x14u_effect_chip_${effect.name}")
                        .semantics { contentDescription = "Build-up $label: " + if (on) "on" else "off" }
                )
            }
        }
        Text(
            line, fontFamily = X14uFont, fontSize = dpText(10.5f), color = engraved.copy(alpha = .55f),
            maxLines = 2, lineHeight = dpText(13f),
            modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 1.dp, bottom = 7.dp)
        )
    }
}

/** A strip of effect cards under a title, as the film recipe strip (the readout row and the slot under it). */
@Composable
internal fun X14uEffectStrip(
    title: String,
    effects: List<FrameEffect>,
    selected: FrameEffect?,
    enabled: Boolean,
    chipFor: (FrameEffect) -> Triple<String, Boolean, () -> Unit>? = { null },
    onPick: (FrameEffect) -> Unit
) {
    val engraved = if (isClassicStyle()) ClassicColors.Engraved else Color.White
    Column(Modifier.fillMaxSize().testTag("x14u_effect_strip")) {
        Box(Modifier.fillMaxWidth().height(36.dp)) {
            Text(title, fontFamily = X14uFont, fontSize = dpText(15f), color = engraved, modifier = Modifier.align(Alignment.Center))
        }
        Row(
            Modifier.fillMaxWidth().weight(1f).horizontalScroll(rememberScrollState())
                .padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            effects.forEach { e ->
                X14uEffectCard(e, selected = e == selected, enabled = enabled, width = 150.dp, chip = chipFor(e)) { onPick(e) }
            }
        }
    }
}

/** Simple drawings (no photos): what each effect does to a scene. */
private fun DrawScope.drawEffect(effect: FrameEffect) {
    val w = size.width
    val h = size.height
    fun wave(y: Float, amp: Float, color: Color, stroke: Float) {
        val p = Path().apply {
            moveTo(0f, y)
            cubicTo(w * .17f, y - amp, w * .33f, y + amp, w * .5f, y)
            cubicTo(w * .67f, y - amp, w * .83f, y + amp, w, y)
        }
        drawPath(p, color, style = Stroke(stroke))
    }
    when (effect) {
        FrameEffect.SmoothMotion -> {
            drawRect(Color(0xFF1D2A33))
            wave(h * .25f, h * .12f, Color(0xFF9FB6C4).copy(alpha = .35f), h * .16f)
            wave(h * .7f, h * .14f, Color(0xFFCFE3EF).copy(alpha = .5f), h * .13f)
            wave(h * .88f, h * .1f, Color(0xFFCFE3EF).copy(alpha = .4f), h * .07f)
        }
        FrameEffect.LightTrails, FrameEffect.LightAndStarTrails -> {
            drawRect(Color(0xFF141418))
            listOf(Triple(.82f, Color(0xFFE0533A), 3f), Triple(.92f, Color(0xFFF2B84B), 2.5f), Triple(.7f, Color(0xFFF6F0E0), 2f))
                .forEach { (y0, c, sw) ->
                    val p = Path().apply {
                        moveTo(-4f, h * y0)
                        cubicTo(w * .3f, h * (y0 - .08f), w * .6f, h * (y0 - .35f), w + 4f, h * (y0 - .6f))
                    }
                    drawPath(p, c, style = Stroke(sw * density))
                }
            if (effect == FrameEffect.LightAndStarTrails) {
                for (k in 0 until 3) drawArc(
                    Color.White.copy(alpha = .6f), 200f, 70f, false,
                    topLeft = Offset(w * (.55f - k * .08f), h * (-.4f - k * .08f)),
                    size = Size(w * (.5f + k * .16f), h * (1f + k * .16f)), style = Stroke(1.2f * density)
                )
            }
        }
        FrameEffect.RemoveMovers -> {
            drawRect(Color(0xFF1C2420))
            drawRect(Color(0xFF6F8A76), topLeft = Offset(w * .36f, h * .2f), size = Size(w * .28f, h * .7f))
            drawCircle(Color(0xFFCCCCCC).copy(alpha = .22f), h * .12f, Offset(w * .2f, h * .68f))
            drawCircle(Color(0xFFCCCCCC).copy(alpha = .22f), h * .12f, Offset(w * .8f, h * .64f))
        }
        FrameEffect.StarTrails -> {
            drawRect(Color(0xFF0E1220))
            // Arcs around a pole above the top left, as a real trails photo turns.
            val pole = Offset(w * .2f, -h * .15f)
            listOf(.35f to Color(0xFFDDE4FF), .55f to Color(0xFFFFE2B8), .75f to Color.White, .95f to Color(0xFFC9D4FF), 1.15f to Color(0xFFFFFFFF))
                .forEachIndexed { k, (r, c) ->
                    val rad = w * r
                    drawArc(c.copy(alpha = .85f), 35f + k * 4, 45f, false,
                        topLeft = Offset(pole.x - rad, pole.y - rad), size = Size(rad * 2, rad * 2), style = Stroke((1.1f + k % 2 * .5f) * density))
                }
            val ground = Path().apply {
                moveTo(0f, h * .9f); lineTo(w * .3f, h * .78f); lineTo(w * .55f, h * .86f); lineTo(w * .8f, h * .74f)
                lineTo(w, h * .82f); lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(ground, Color(0xFF262626))
        }
        FrameEffect.Astro -> {
            drawRect(Color(0xFF11131C))
            listOf(.13f to .2f, .32f to .45f, .53f to .15f, .73f to .35f, .88f to .14f, .43f to .6f, .62f to .52f)
                .forEach { (x, y) -> drawCircle(Color.White, 1.3f * density, Offset(w * x, h * y)) }
            val ground = Path().apply {
                moveTo(0f, h * .88f); lineTo(w * .2f, h * .74f); lineTo(w * .37f, h * .85f); lineTo(w * .57f, h * .66f)
                lineTo(w * .77f, h * .81f); lineTo(w, h * .7f); lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(ground, Color(0xFF2A2A2A))
        }
    }
}
