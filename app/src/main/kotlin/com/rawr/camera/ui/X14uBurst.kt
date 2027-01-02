package com.rawr.camera.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.BurstUiState
import com.rawr.camera.model.Orientation
import com.rawr.camera.ui.icons.outlined.Layers
import com.rawr.camera.ui.icons.outlined.BurstMode

/**
 * X14U Burst shutter: hold to shoot, let go to stop. Ready: a dashed ring inside the outline marks it as a burst
 * shutter. Running: the count and speed inside, an accent ring filling toward the run's limit.
 */
@Composable
internal fun X14uBurstShutter(
    burst: BurstUiState,
    fps: Int,
    orientation: Orientation,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val start by rememberUpdatedState(onStart)
    val stop by rememberUpdatedState(onStop)
    var pressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(if (pressed) .94f else 1f, tween(90), label = "burstPressScale")
    val accent = CaptureColors.Accent
    val progress = if (burst.limit > 0) (burst.shots.toFloat() / burst.limit).coerceIn(0f, 1f) else 0f
    Box(
        Modifier
            .size(CaptureDimens.ShutterOuter)
            .testTag(CaptureTestTags.SHUTTER)
            .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
            .semantics {
                role = Role.Button
                contentDescription = if (burst.running) "Burst, ${burst.shots} photos. Let go to stop."
                else "Burst shutter. Hold to shoot at $fps frames a second."
            }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    pressed = true
                    haptics.capture()
                    start()
                    try {
                        tryAwaitRelease()
                    } finally {
                        stop()
                        pressed = false
                    }
                })
            },
        contentAlignment = Alignment.Center
    ) {
        // X14U Classic: the metal shutter with a red ring; ready, a dashed ring on its collar; running, the count on the cap.
        val classic = isClassicStyle()
        Canvas(Modifier.size(CaptureDimens.ShutterOuter)) {
            val outline = 2.dp.toPx()
            val r = size.minDimension / 2f
            // Outline, as on the photo shutter; while running, the progress ring over it.
            if (classic) drawMetalKnob(center, r, ring = ClassicColors.Red, pressed = pressed)
            else drawCircle(Color.White.copy(alpha = .86f), radius = r - outline / 2f, style = Stroke(outline))
            if (burst.running) {
                val w = 4.dp.toPx()
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(w / 2f, w / 2f),
                    size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                    style = Stroke(w, cap = StrokeCap.Round)
                )
            } else {
                // Ready: the dashed burst ring between the outline and the button.
                val dash = 3.dp.toPx()
                drawCircle(
                    Color.White.copy(alpha = .9f), radius = r - 5.5.dp.toPx(),
                    style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
                )
            }
        }
        val inner = if (burst.running) CaptureDimens.ShutterInner - 6.dp else CaptureDimens.ShutterInner - 12.dp
        Box(
            Modifier.size(inner).then(
                if (classic) Modifier else Modifier.background(Color(0xFFF5F5F5).copy(alpha = if (pressed) .8f else 1f), CircleShape)
            ),
            contentAlignment = Alignment.Center
        ) {
            if (burst.running) {
                Column(Modifier.uprightInLandscape(orientation), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${burst.shots}", color = if (classic) ClassicColors.Engraved else Color(0xFF1A1A1A), fontFamily = X14uFont,
                        fontWeight = FontWeight.Medium, fontSize = dpText(18f), maxLines = 1)
                    // The speed reached (after the first moment), so a slower save path shows honestly.
                    val elapsed = android.os.SystemClock.uptimeMillis() - burst.startedAtMs
                    val rate = if (elapsed > 700L && burst.shots > 1) (burst.shots * 1000f / elapsed).toInt() else fps
                    Text("$rate fps", color = if (classic) ClassicColors.EngravedDim else Color(0xFF555555), fontFamily = X14uFont, fontSize = dpText(9f), maxLines = 1)
                }
            }
        }
    }
}

/**
 * Burst's buttons right of the shutter (Dec 2: the file format moved to the top bar): the speed (10 / 20 / 30 fps)
 * and pre-capture (off / 1 / 2 / 3 s). While pre-capture fills, Minimal shows a line under PRE; Classic / Bronze a
 * ring around its knob.
 */
@Composable
internal fun X14uBurstToggles(
    enabled: Boolean,
    pillModifier: Modifier,
    preFill: Float = 0f
) {
    // Jan 2 (user, approved mockup): long bursts: their own speeds, and how many frames in PRE's place.
    val long = com.rawr.camera.burst.BurstSettings.format.collectAsState().value == com.rawr.camera.burst.BurstFormat.Long
    val longFrames by com.rawr.camera.burst.BurstSettings.longFrames.collectAsState()
    val fps by (if (long) com.rawr.camera.burst.BurstSettings.longFps else com.rawr.camera.burst.BurstSettings.fps).collectAsState()
    val pre by com.rawr.camera.burst.BurstSettings.pre.collectAsState()
    val classic = isClassicStyle()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        CompactSidePill(
            icon = com.rawr.camera.ui.icons.Icons.Outlined.BurstMode,
            label = "$fps FPS",
            active = true,
            testTag = "capture_x14u_burst_fps",
            contentDescription = "Burst speed $fps frames a second. Tap to choose.",
            onClick = { if (enabled) X14uPickerState.toggle(X14uPickerState.BURST_FPS) },
            minWidth = SidePillWidth,
            modifier = pillModifier
        )
        if (long) CompactSidePill(
            icon = com.rawr.camera.ui.icons.Icons.Outlined.Layers,
            // Two lines on a Classic / Bronze cap, as Photo's FRAMES (the user's screenshot, Jan 2: cut off on one).
            label = if (classic) "$longFrames\nFRAMES" else "$longFrames FRAMES",
            active = true,
            testTag = "capture_x14u_burst_frames",
            contentDescription = "Long burst, $longFrames frames at most. Tap to choose.",
            onClick = { if (enabled) X14uPickerState.toggle(X14uPickerState.BURST_FRAMES) },
            minWidth = SidePillWidth,
            modifier = pillModifier
        )
        val fill = if (pre > 0) preFill.coerceIn(0f, 1f) else 0f
        if (!long) Box(contentAlignment = if (classic) Alignment.Center else Alignment.BottomCenter) {
            CompactSidePill(
                icon = X14uIcons.History,
                label = if (pre > 0) "PRE ${pre}S" else "PRE OFF",
                active = pre > 0,
                testTag = "capture_x14u_burst_pre",
                contentDescription = if (pre > 0) "Pre-capture $pre seconds before the press. Tap to choose."
                else "Pre-capture off. Tap to choose frames kept from before the press.",
                onClick = { if (enabled) X14uPickerState.toggle(X14uPickerState.BURST_PRE) },
                minWidth = SidePillWidth,
                modifier = pillModifier
            )
            if (pre > 0) {
                if (classic) {
                    // Classic / Bronze: a ring around the metal knob fills as the pre-capture buffer does.
                    val accent = CaptureColors.Accent
                    Canvas(Modifier.size(60.dp)) {
                        val w = 2.5.dp.toPx()
                        drawCircle(Color.White.copy(alpha = .18f), radius = size.minDimension / 2f - w / 2f, style = Stroke(w))
                        drawArc(
                            color = accent, startAngle = -90f, sweepAngle = 360f * fill, useCenter = false,
                            topLeft = androidx.compose.ui.geometry.Offset(w / 2f, w / 2f),
                            size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                            style = Stroke(w, cap = StrokeCap.Round)
                        )
                    }
                } else {
                    Box(
                        Modifier.padding(bottom = 1.dp).size(28.dp, 2.dp)
                            .background(Color.White.copy(alpha = .25f), androidx.compose.foundation.shape.RoundedCornerShape(1.dp)),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(fill)
                            .background(CaptureColors.Accent, androidx.compose.foundation.shape.RoundedCornerShape(1.dp)))
                    }
                }
            }
        }
    }
}

/** Burst running: the count and the speed reached, large, in the control area above the shutter. */
@Composable
internal fun X14uBurstCounter(burst: BurstUiState, orientation: Orientation, bracket: Boolean = false) {
    val elapsed = android.os.SystemClock.uptimeMillis() - burst.startedAtMs
    val rate = if (elapsed > 700L && burst.shots > 1) (burst.shots * 1000f / elapsed).toInt() else burst.fps
    Row(
        Modifier.uprightInLandscape(orientation)
            .background(Color.Black.copy(alpha = .55f), androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
            .padding(horizontal = 18.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("${burst.shots}", color = CaptureColors.Accent, fontFamily = X14uFont, fontWeight = FontWeight.Medium,
            fontSize = dpText(30f), maxLines = 1)
        Column {
            Text("of ${burst.limit}", color = Color.White.copy(alpha = .75f), fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1)
            // Dec 13: an exposure bracket set goes frame by frame (no speed to show).
            Text(if (bracket) "bracket" else "$rate fps", color = Color.White, fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1)
        }
    }
}
