package com.rawr.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.Orientation

/**
 * X14U (Dec 13): the Modes panel (swipe up on the picture). Every mode as an icon with its name: tap = open it; the
 * badge puts it on the mode strip (✓) or takes it off (+; Photo always stays, two modes at least). The strip itself
 * sits at the panel's foot as the live preview: long-press a name and drag it to move it, as on the real strip.
 * Minimal: rounded-square plates; Classic / Bronze: glass dials with a metal rim and an engraved title.
 */
@Composable
internal fun X14uModesPanel(
    current: X14uMode,
    enabled: Boolean,
    orientation: Orientation,
    onSelect: (X14uMode) -> Unit,
    onClose: () -> Unit,
    onHelp: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val modes = X14uModeOrder.offered
    Column(
        modifier
            .then(if (classic) Modifier.classicPanel(corner = 0.dp, opaque = true) else Modifier.background(X14uPanelStyle.Panel.copy(alpha = 1f)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("x14u_modes_panel")
    ) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            // Help (Dec 13): top-left, mirroring ✕; filled in the accent so it reads as Help, not a second close.
            Box(Modifier.uprightInLandscape(orientation)) { X14uHelpKnob(onHelp) }
            Text(
                if (classic) "MODES" else "Modes", fontFamily = X14uFont, fontSize = dpText(15f),
                letterSpacing = if (classic) dpText(1.5f) else dpText(0f), textAlign = TextAlign.Center,
                color = if (classic) ClassicColors.Copper else Color.White, modifier = Modifier.weight(1f)
            )
            Box(Modifier.uprightInLandscape(orientation)) { X14uTextRoundButton("✕", false, orientation, onClose) }
        }
        Spacer(Modifier.height(10.dp))
        modes.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                row.forEach { mode ->
                    ModeTile(mode, current = mode == current, enabled = enabled, classic = classic,
                        modifier = Modifier.weight(1f).uprightInLandscape(orientation),
                        onOpen = { haptics.selection(); onSelect(mode) },
                        onBadge = {
                            haptics.selection()
                            X14uModeOrder.setOnStrip(mode, mode in X14uModeOrder.hidden)
                        })
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Text(
            "Tap an icon to open the mode · ✓ / + puts it on the strip or takes it off · hold a name below and drag to move it",
            fontFamily = X14uFont, fontSize = dpText(11.5f), textAlign = TextAlign.Center,
            color = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
        )
        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(44.dp),
            contentAlignment = Alignment.Center
        ) {
            X14uModeRow(X14uModeOrder.visible, current, enabled, classic) { haptics.selection(); onSelect(it) }
        }
    }
}

/** The Help knob: the knob's size, filled in the accent with a dark ?. */
@Composable
private fun X14uHelpKnob(onHelp: () -> Unit) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    Box(
        Modifier
            .size(if (classic) 44.dp else 36.dp)
            .clip(CircleShape)
            .background(CaptureColors.Accent)
            .then(if (classic) Modifier.border(2.dp, ClassicColors.metal(0x4A), CircleShape) else Modifier)
            .clickable { haptics.selection(); onHelp() }
            .semantics { contentDescription = "Help" }
            .testTag("x14u_modes_help"),
        contentAlignment = Alignment.Center
    ) {
        Text("?", fontFamily = X14uFont, fontSize = dpText(17f), color = Color(0xFF1C1A17))
    }
}

@Composable
private fun ModeTile(
    mode: X14uMode,
    current: Boolean,
    enabled: Boolean,
    classic: Boolean,
    modifier: Modifier,
    onOpen: () -> Unit,
    onBadge: () -> Unit
) {
    val accent = CaptureColors.Accent
    val onStrip = mode !in X14uModeOrder.hidden
    val ink = when {
        current -> accent
        classic -> ClassicColors.Engraved
        else -> Color.White
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            val plate = if (classic) CircleShape else RoundedCornerShape(16.dp)
            Box(
                Modifier
                    .size(56.dp)
                    .alpha(if (onStrip) 1f else .5f)
                    .clip(plate)
                    .background(if (classic) ClassicColors.Glass else X14uPanelStyle.Track)
                    .border(
                        if (classic) 2.dp else if (current) 1.5.dp else 1.dp,
                        when {
                            current -> accent
                            classic -> ClassicColors.metal(0x4A)
                            else -> Color.White.copy(alpha = .13f)
                        },
                        plate
                    )
                    .clickable(enabled = enabled, onClick = onOpen)
                    .semantics { contentDescription = "Open ${mode.label}" }
                    .testTag("x14u_modes_open_${mode.name}"),
                contentAlignment = Alignment.Center
            ) {
                X14uModeIcon(mode, ink, Modifier.size(28.dp))
            }
            // ✓ on the strip (tap: off), + off it (tap: on); Photo has none (it always stays).
            if (mode != X14uMode.Photo) {
                val canToggle = !onStrip || X14uModeOrder.canTakeOff(mode)
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-1).dp, y = 1.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (onStrip) accent else Color(0xFF0E0D0C))
                        .then(if (onStrip) Modifier else Modifier.border(1.dp, Color.White.copy(alpha = .45f), CircleShape))
                        .alpha(if (canToggle) 1f else .45f)
                        .clickable(enabled = canToggle, onClick = onBadge)
                        .semantics { contentDescription = if (onStrip) "Take ${mode.label} off the strip" else "Put ${mode.label} on the strip" }
                        .testTag("x14u_modes_badge_${mode.name}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (onStrip) "✓" else "+", fontSize = dpText(12f),
                        color = if (onStrip) Color(0xFF1C1A17) else Color.White)
                }
            }
        }
        Text(
            mode.label, fontFamily = X14uFont, fontSize = dpText(12.5f), maxLines = 1,
            color = if (onStrip || current) ink else ink.copy(alpha = .6f)
        )
    }
}

/** The modes' own icons, drawn on a 24-unit grid (outline, round caps). */
@Composable
internal fun X14uModeIcon(mode: X14uMode, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            val s = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (mode) {
                X14uMode.Night -> night(color, s)
                X14uMode.Motion -> lightTrails(color, s)
                X14uMode.Photo -> camera(color, s)
                X14uMode.Pro -> aperture(color, s)
                X14uMode.Video -> video(color, s)
                X14uMode.Burst -> burst(color, s)
                X14uMode.Pano -> pano(color, s)
            }
        }
    }
}

private fun DrawScope.night(c: Color, s: Stroke) {
    // Crescent: an outer arc and an inner arc meeting at the tips.
    val p = Path().apply {
        moveTo(15.5f, 4.2f)
        cubicTo(9.6f, 4.6f, 6.2f, 9.8f, 7.4f, 14.6f)
        cubicTo(8.6f, 19.4f, 14.4f, 21.8f, 19.2f, 18.6f)
        cubicTo(13.8f, 18.8f, 10.6f, 13.4f, 12.4f, 9.0f)
        cubicTo(13.0f, 7.2f, 14.0f, 5.6f, 15.5f, 4.2f)
        close()
    }
    drawPath(p, c, style = s)
    // Two small stars.
    fun star(x: Float, y: Float, r: Float) {
        drawLine(c, Offset(x - r, y), Offset(x + r, y), s.width * .85f, StrokeCap.Round)
        drawLine(c, Offset(x, y - r), Offset(x, y + r), s.width * .85f, StrokeCap.Round)
    }
    star(18.6f, 6.6f, 1.6f)
    star(20.4f, 12.0f, 1.1f)
}

private fun DrawScope.lightTrails(c: Color, s: Stroke) {
    // Car lights over time: three trails, the lead one ending in its light.
    fun trail(a: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, ex: Float, ey: Float) {
        val p = Path().apply { moveTo(2.2f, y0); cubicTo(x1, y1, x2, y2, ex, ey) }
        drawPath(p, c.copy(alpha = c.alpha * a), style = s)
    }
    trail(1f, 16.5f, 7.5f, 16.5f, 10.5f, 9f, 21.8f, 7.5f)
    trail(.65f, 19.5f, 8.2f, 19.5f, 12f, 12.8f, 21.8f, 11.2f)
    trail(.4f, 13.5f, 6.8f, 13.5f, 9f, 6f, 16.5f, 4.5f)
    drawCircle(c, 1.3f, Offset(21.8f, 7.5f))
}

private fun DrawScope.camera(c: Color, s: Stroke) {
    val body = Path().apply {
        moveTo(3f, 8.5f); lineTo(7.5f, 8.5f); lineTo(9f, 6f); lineTo(15f, 6f); lineTo(16.5f, 8.5f); lineTo(21f, 8.5f)
        lineTo(21f, 18.5f); lineTo(3f, 18.5f); close()
    }
    drawPath(body, c, style = s)
    drawCircle(c, 3.6f, Offset(12f, 13.3f), style = s)
}

private fun DrawScope.aperture(c: Color, s: Stroke) {
    // B1 (Dec 13, user): six straight blades round a hexagonal opening.
    val k = 24f / 34f
    fun o(x: Float, y: Float) = Offset(x * k, y * k)
    drawCircle(c, 14f * k, o(17f, 17f), style = s)
    val hex = listOf(o(17f, 11f), o(22.2f, 14f), o(22.2f, 20f), o(17f, 23f), o(11.8f, 20f), o(11.8f, 14f))
    drawPath(Path().apply { moveTo(hex[0].x, hex[0].y); hex.drop(1).forEach { lineTo(it.x, it.y) }; close() }, c, style = s)
    val ends = listOf(o(29.1f, 9.8f), o(26.5f, 26.4f), o(12.2f, 30.2f), o(4.9f, 24.2f), o(7.5f, 7.6f), o(21.8f, 3.8f))
    hex.zip(ends).forEach { (a, b) -> drawLine(c, a, b, s.width, StrokeCap.Round) }
}

private fun DrawScope.video(c: Color, s: Stroke) {
    drawRoundRect(c, Offset(2.5f, 7f), Size(13.5f, 10f), CornerRadius(2f), style = s)
    drawPath(Path().apply { moveTo(16f, 10.5f); lineTo(21.5f, 7.8f); lineTo(21.5f, 16.2f); lineTo(16f, 13.5f); close() }, c, style = s)
}

private fun DrawScope.burst(c: Color, s: Stroke) {
    // Three frames fanned behind each other.
    drawRoundRect(c.copy(alpha = c.alpha * .45f), Offset(8.5f, 3.5f), Size(12.5f, 9.5f), CornerRadius(1.6f), style = s)
    drawRoundRect(c.copy(alpha = c.alpha * .7f), Offset(5.8f, 6.8f), Size(12.5f, 9.5f), CornerRadius(1.6f), style = s)
    drawRoundRect(c, Offset(3f, 10f), Size(12.5f, 9.5f), CornerRadius(1.6f), style = s)
}

private fun DrawScope.pano(c: Color, s: Stroke) {
    // A wide frame whose long sides bow in, as a stitched panorama.
    val p = Path().apply {
        moveTo(2.5f, 6.5f)
        quadraticTo(12f, 9.5f, 21.5f, 6.5f)
        lineTo(21.5f, 17.5f)
        quadraticTo(12f, 14.5f, 2.5f, 17.5f)
        close()
    }
    drawPath(p, c, style = s)
}
