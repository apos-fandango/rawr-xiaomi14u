package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rawr.camera.night.AstroFlatRequest
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Night Astro flat calibration screen (Dec 10, user-approved mockup): over the live viewfinder, the lens and aperture
 * it is for, how to light it, live checks (even light, brightness) from the native sampler, and a shutter that only
 * takes it when both pass. The shutter averages 16 frames; the result is stored per lens and aperture and Astro uses
 * it from the next shot. ✕ closes without saving.
 */
@Composable
internal fun X14uAstroFlatScreen(preview: CapturePreview, modifier: Modifier = Modifier) {
    val open by AstroFlatRequest.open.collectAsState()
    if (!open) return
    val haptics = LocalCaptureHaptics.current
    var status by remember { mutableStateOf(JSONObject()) }
    var closing by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        preview.astroFlatCommand(1)
        onDispose { preview.astroFlatCommand(0) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            status = runCatching { JSONObject(preview.astroFlatStatus()) }.getOrDefault(JSONObject())
            // The camera may still be reopening after Settings: (re)start the live checks until they run.
            if (!status.optBoolean("active") && !closing) preview.astroFlatCommand(1)
            if (status.optBoolean("saved") && !closing) {
                closing = true
                haptics.selection()
                delay(1500)
                AstroFlatRequest.open.value = false
            }
        }
    }
    val capturing = status.optBoolean("capturing")
    val saved = status.optBoolean("saved")
    val ok = status.optBoolean("ok")
    val reason = status.optString("reason")
    val error = status.optString("error")
    val lens = status.optString("lens").ifEmpty { "lens" }
    val aperture = status.optDouble("aperture", 0.0)
    val title = if (aperture > 0) "Flat · $lens f/${"%.2f".format(aperture).trimEnd('0').trimEnd('.')}" else "Flat · $lens"
    val evenText = when (reason) {
        "uneven" -> "Uneven: a fold or a spot?"
        "side_light" -> "Light from one side"
        "no_falloff" -> "Check the cover"
        else -> if (status.has("reason")) "Good" else "…"
    }
    val evenOk = reason.isEmpty() || reason == "too_dark" || reason == "too_bright"
    val levelPct = (status.optDouble("level", 0.0) * 100).let { if (it.isNaN()) 0.0 else it }
    val brightText = when (reason) {
        "too_dark" -> "Too dark (${"%.0f".format(levelPct)}%): brighter light"
        "too_bright" -> "Too bright: dimmer light"
        else -> if (status.has("reason")) "Good (${"%.0f".format(levelPct)}%)" else "…"
    }
    val brightOk = reason != "too_dark" && reason != "too_bright"
    val good = Color(0xFF5BD16A)
    val warn = CaptureColors.Accent
    // Full screen, opaque (Dec 10, user screenshot: the camera's controls showed through and its shutter sat under
    // this one): nothing of the camera screen shows or takes touches while it is open.
    Box(
        modifier.testTag("x14u_astro_flat").background(Color.Black)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
    ) {
        // Top: what it is for, and close.
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding()
                .background(Color.Black.copy(alpha = .6f)).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontFamily = X14uFont, fontSize = dpText(13f), color = Color.White, modifier = Modifier.weight(1f))
            Box(
                Modifier.size(30.dp).background(Color.Black.copy(alpha = .6f), CircleShape)
                    .captureClickable(shape = CircleShape) {
                        haptics.selection()
                        AstroFlatRequest.open.value = false
                    }
                    .semantics { contentDescription = "Close flat calibration" }
                    .testTag("x14u_astro_flat_close"),
                contentAlignment = Alignment.Center
            ) { Text("✕", fontFamily = X14uFont, fontSize = dpText(14f), color = Color.White) }
        }
        // Middle: the light level the checks read (the RAW, share of white; 3% is enough, more is better).
        Column(
            Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Light level", fontFamily = X14uFont, fontSize = dpText(12f), color = Color.White.copy(alpha = .6f))
            Box(Modifier.fillMaxWidth().height(8.dp).background(Color.White.copy(alpha = .15f), RoundedCornerShape(4.dp))) {
                val frac = (levelPct / 100.0).coerceIn(0.0, 1.0).toFloat()
                Box(
                    Modifier.fillMaxWidth(frac).height(8.dp)
                        .background(if (brightOk && status.has("reason")) good else warn, RoundedCornerShape(4.dp))
                )
            }
        }
        // Bottom: how, the checks, the shutter.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .background(Color.Black.copy(alpha = .7f)).padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Cover the lens with a white T-shirt or paper",
                fontFamily = X14uFont, fontSize = dpText(13f), color = Color.White, textAlign = TextAlign.Center
            )
            Text(
                "Point it at an even light: dusk sky or a white screen",
                fontFamily = X14uFont, fontSize = dpText(11.5f), color = Color.White.copy(alpha = .6f),
                textAlign = TextAlign.Center
            )
            Column(
                Modifier.fillMaxWidth().background(Color.White.copy(alpha = .07f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                CheckLine("Even light", evenText, if (evenOk) good else warn)
                CheckLine("Brightness", brightText, if (brightOk) good else warn)
            }
            val message = when {
                saved -> "Saved. Astro uses it from the next shot."
                capturing -> "Capturing ${status.optInt("frames")} / ${status.optInt("target", 16)}… hold still"
                error.isNotEmpty() -> "Not saved: " + when (error) {
                    "uneven" -> "the light changed or isn't even. Try again."
                    "side_light" -> "light from one side. Try again."
                    "too_dark", "too_bright" -> "the light changed. Try again."
                    "unsupported_lens" -> "this lens can't be calibrated."
                    "no_aperture" -> "the camera reports no aperture."
                    else -> error
                }
                else -> null
            }
            if (message != null)
                Text(message, fontFamily = X14uFont, fontSize = dpText(12f), color = if (saved) good else Color.White,
                    textAlign = TextAlign.Center)
            val canShoot = ok && !capturing && !saved
            Box(
                Modifier.size(64.dp).border(3.dp, Color.White.copy(alpha = if (canShoot) 1f else .35f), CircleShape)
                    .padding(6.dp)
                    .background(Color.White.copy(alpha = if (canShoot) 1f else .25f), CircleShape)
                    .captureClickable(shape = CircleShape, enabled = canShoot) {
                        haptics.selection()
                        preview.astroFlatCommand(2)
                    }
                    .semantics { contentDescription = "Capture flat" }
                    .testTag("x14u_astro_flat_shutter")
            )
            Spacer(Modifier.height(2.dp))
        }
    }
}

@Composable
private fun CheckLine(label: String, value: String, colour: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontFamily = X14uFont, fontSize = dpText(12f), color = Color.White, modifier = Modifier.weight(1f))
        Text(value, fontFamily = X14uFont, fontSize = dpText(12f), color = colour)
    }
}
