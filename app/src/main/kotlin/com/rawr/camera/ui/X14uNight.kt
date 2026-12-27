package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.rawr.camera.night.NightPlan
import com.rawr.camera.night.NightSettings
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.Timer

/**
 * X14U Night (Dec 4) and Motion (Dec 10): the buttons right of the shutter, like Burst's FPS / PRE: the TIME (Night:
 * AUTO, 30 S … 6 MIN) or LENGTH (Motion), then the plan (Night, moon: ASTRO; Motion, waves: SMOOTH / LIGHT TRAILS) in
 * the FILM button's place (user, Dec 4: film stays on its plate as in Photo; the camera switch stays left). What the
 * plan will take shows in the viewfinder. Inert while a run goes.
 */
@Composable
internal fun X14uNightToggles(enabled: Boolean, pillModifier: Modifier, @Suppress("UNUSED_PARAMETER") running: Boolean = false) {
    val plan by NightSettings.plan.collectAsState()
    val time by NightSettings.timeS.collectAsState()
    val family by NightSettings.family.collectAsState()
    val motion = family == com.rawr.camera.night.NightFamily.Motion
    // Classic / Bronze knobs carry text only (Dec 5, user): the value over its name, as Burst's "12 / FRAMES", so the
    // two knobs never read the same and long labels fit ("TRAILS").
    val classic = isClassicStyle()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        val timeLabel = NightSettings.timeLabel(time)
        val timeName = if (motion) "LENGTH" else "TIME"
        // Fixed slots (Dec 4, user): a wide label must not push the other button aside.
        androidx.compose.foundation.layout.Box(Modifier.width(NightSlotWidth), contentAlignment = Alignment.Center) {
        CompactSidePill(
            icon = Icons.Outlined.Timer,
            label = if (classic) "$timeLabel\n$timeName" else timeLabel,
            // Dec 12 (user): Long exp.'s length is always in force, so it shows in the accent colour like EFFECT.
            active = motion || time > 0,
            testTag = "capture_x14u_night_time",
            contentDescription = "${if (motion) "Length" else "Astro time"} ${timeLabel.lowercase()}. Tap to choose.",
            onClick = { if (enabled) X14uPickerState.toggle(X14uPickerState.NIGHT_TIME) },
            minWidth = SidePillWidth,
            modifier = pillModifier.wrapContentWidth(unbounded = true)
        )
        }
        androidx.compose.foundation.layout.Box(Modifier.width(NightSlotWidth), contentAlignment = Alignment.Center) {
        CompactSidePill(
            // Dec 12 (user): each effect its own icon.
            icon = if (!motion) (if (plan == NightPlan.StarTrails) X14uIcons.LightTrails else X14uIcons.Moon)
                else if (plan == com.rawr.camera.night.NightPlan.Trails) X14uIcons.LightTrails else X14uIcons.Waves,
            label = if (classic) plan.short + if (motion) "\nEFFECT" else "\nPLAN" else plan.short,
            // Dec 12 (user): the chosen effect / plan is always in force, so its button shows in the accent colour.
            active = true,
            testTag = "capture_x14u_night_plan",
            contentDescription = "${if (motion) "Effect" else "Astro plan"} ${plan.label.lowercase()}. Tap to choose.",
            // Dec 12 (user): the knob opens the plan / effect cards (X14uEffectStrip) instead of cycling.
            onClick = {
                if (enabled) {
                    X14uEffectStripState.open = !X14uEffectStripState.open
                    if (X14uEffectStripState.open) X14uPickerState.key = null
                }
            },
            minWidth = SidePillWidth,
            modifier = pillModifier.wrapContentWidth(unbounded = true)
        )
        }
    }
}

/** Night's side buttons: one width for every label (AUTO … LOW LIGHT), so neither moves. */
private val NightSlotWidth = 64.dp

/** Night run colour (mockup v2: everything dim red while a run goes). */
internal val NightRed = androidx.compose.ui.graphics.Color(0xFFB8352B)

/**
 * Night run (Dec 4, mockup v2): takes the readout row and the mode strip, as a pano set does: time left, frames,
 * frame shutter and ISO, and a bar of the frames. Progress comes from the native long-exposure ring (its start and
 * predicted total), so the count is the frames expected done by now.
 */
@Composable
internal fun X14uNightStrip(
    run: com.rawr.camera.night.NightRun.Run,
    longExposure: com.rawr.camera.model.LongExposureUiState,
    orientation: com.rawr.camera.model.Orientation,
    modifier: Modifier
) {
    var now by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(android.os.SystemClock.uptimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            now = android.os.SystemClock.uptimeMillis()
            kotlinx.coroutines.delay(250L)
        }
    }
    val shot = run.shot
    if (shot.plan == NightPlan.StarTrails) {
        TrailsStrip(run, orientation, modifier, now)
        return
    }
    val totalMs = (shot.totalS * 1000).toLong()
    val leftMs = longExposure.remainingMs(now) ?: (totalMs - (now - run.startedAtMs)).coerceIn(0L, totalMs)
    val done = when {
        run.acquired -> shot.frames
        longExposure.active -> (longExposure.progressAt(now) * shot.frames).toInt().coerceIn(0, shot.frames)
        else -> 0
    }
    val left = ((leftMs + 999) / 1000).toInt()
    val temp by rememberPhoneTemperature()
    androidx.compose.foundation.layout.Box(
        modifier.background(androidx.compose.ui.graphics.Color.Black),
        contentAlignment = Alignment.Center
    ) {
        // Landscape: each value turns in its own place (as the exposure row does); the bar stays across.
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                NightCell(if (run.stopping) "…" else "${left / 60}:${(left % 60).toString().padStart(2, '0')}",
                    if (run.stopping) "STOPPING" else "LEFT", orientation)
                NightCell("$done / ${shot.frames}", "FRAMES", orientation)
                NightCell(com.rawr.camera.night.NightPlanner.shutterLabel(shot.frameShutterS), "S", orientation)
                NightCell("${shot.iso}", "ISO", orientation)
                temp?.let { t ->
                    // Amber from 40 °C, red from 45 °C (the rest is the run's dim red).
                    NightCell("${t.toInt()}°", "PHONE", orientation, color = when {
                        t >= 45f -> androidx.compose.ui.graphics.Color(0xFFE5483B)
                        t >= 40f -> androidx.compose.ui.graphics.Color(0xFFE08A3C)
                        else -> NightRed
                    })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(shot.frames) { i ->
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(if (shot.frames > 20) 9.dp else 14.dp, 5.dp)
                            .background(if (i < done) NightRed else NightRed.copy(alpha = .25f),
                                androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                    )
                }
            }
        }
    }
}

/**
 * STAR TRAILS run (mockup Dec 17): LEFT (or ELAPSED when it runs until stopped) · FRAMES · S · ISO · PHONE °C over a
 * progress bar; the frames are the ones in the combine. Its temperature goes to the run, which stops itself at 45 °C.
 */
@Composable
private fun TrailsStrip(run: com.rawr.camera.night.NightRun.Run, orientation: com.rawr.camera.model.Orientation,
                       modifier: Modifier, now: Long) {
    val shot = run.shot
    val live by com.rawr.camera.night.NightRun.trails.collectAsState()
    val temp by rememberPhoneTemperature()
    androidx.compose.runtime.LaunchedEffect(temp) { temp?.let { com.rawr.camera.night.NightRun.phoneTempC = it } }
    val elapsedMs = (now - run.startedAtMs).coerceAtLeast(0L)
    val totalMs = (shot.frames * shot.frameShutterS * 1000).toLong()
    val frames = live?.frames ?: 0
    fun clock(ms: Long): String {
        val s = (ms / 1000).toInt()
        return if (s >= 3600) "${s / 3600}:${(s / 60 % 60).toString().padStart(2, '0')}:${(s % 60).toString().padStart(2, '0')}"
        else "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }
    val finishing = run.stopping || live?.finishing == true
    androidx.compose.foundation.layout.Box(modifier.background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                when {
                    finishing -> NightCell("…", "SAVING", orientation)
                    shot.frames > 0 -> NightCell(clock((totalMs - elapsedMs).coerceAtLeast(0L) + 999), "LEFT", orientation)
                    else -> NightCell(clock(elapsedMs), "ELAPSED", orientation)
                }
                NightCell(if (shot.frames > 0) "$frames / ${shot.frames}" else "$frames", "FRAMES", orientation)
                NightCell(com.rawr.camera.night.NightPlanner.shutterLabel(shot.frameShutterS), "S", orientation)
                NightCell("${shot.iso}", "ISO", orientation)
                temp?.let { t ->
                    NightCell("${t.toInt()}°", "PHONE", orientation, color = when {
                        t >= 45f -> androidx.compose.ui.graphics.Color(0xFFE5483B)
                        t >= 40f -> androidx.compose.ui.graphics.Color(0xFFE08A3C)
                        else -> NightRed
                    })
                }
            }
            // The time's bar (until stopped: none, the elapsed time counts up).
            if (shot.frames > 0) {
                val share = (elapsedMs.toFloat() / totalMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(.8f).height(5.dp)
                    .background(NightRed.copy(alpha = .25f), androidx.compose.foundation.shape.RoundedCornerShape(2.dp))) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(share).height(5.dp)
                        .background(NightRed, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
                }
            }
        }
    }
}

/**
 * STAR TRAILS (Dec 17, the OM System way): the live build-up in true colour over the viewfinder, the screen at its
 * lowest brightness; the label in the run's red. The combine's preview is the sensor's way up: turned for portrait.
 */
@Composable
internal fun X14uTrailsLive(live: com.rawr.camera.night.NightRun.Trails, portrait: Boolean, modifier: Modifier) {
    val bitmap = androidx.compose.runtime.remember(live.version) {
        live.argb?.takeIf { live.width > 0 && live.height > 0 && it.size >= live.width * live.height }?.let { px ->
            val b = android.graphics.Bitmap.createBitmap(px, live.width, live.height, android.graphics.Bitmap.Config.ARGB_8888)
            if (!portrait) b else android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, b.height,
                android.graphics.Matrix().apply { postRotate(90f) }, true)
        }
    }
    androidx.compose.foundation.layout.Box(modifier.background(androidx.compose.ui.graphics.Color.Black)) {
        bitmap?.let {
            androidx.compose.foundation.Image(it.asImageBitmap(), contentDescription = "Star trails so far",
                modifier = Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        }
        val s = (live.elapsedMs / 1000).toInt()
        androidx.compose.material3.Text("LIVE · ${live.frames} frames · ${s / 60}:${(s % 60).toString().padStart(2, '0')}",
            color = NightRed, fontFamily = X14uFont, fontSize = dpText(12f),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .5f), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun NightCell(value: String, label: String, orientation: com.rawr.camera.model.Orientation,
                      color: androidx.compose.ui.graphics.Color = NightRed) {
    androidx.compose.foundation.layout.Column(Modifier.uprightLayoutInLandscape(orientation),
        horizontalAlignment = Alignment.CenterHorizontally) {
        androidx.compose.material3.Text(value, color = color, fontFamily = X14uFont, fontSize = dpText(18f), maxLines = 1)
        androidx.compose.material3.Text(label, color = color.copy(alpha = .8f), fontFamily = X14uFont, fontSize = dpText(10.5f), maxLines = 1)
    }
}

/**
 * Night: the phone is still (gyro under ~0.9 deg/s for 1.5 s): the STEADY tag ("TRIPOD NEEDED" otherwise); the press
 * waits for it (up to 2 s). The smoothed rate goes to [com.rawr.camera.night.NightMotion] too. Without a gyro: steady.
 */
@Composable
internal fun rememberNightSteady(enabled: Boolean): androidx.compose.runtime.State<Boolean> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val steady = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // Only while the capture screen shows: the gyro ran on behind a dark screen in Astro and Long exp. (Dec 27).
    androidx.lifecycle.compose.LifecycleStartEffect(enabled) {
        val manager = context.getSystemService(android.content.Context.SENSOR_SERVICE) as? android.hardware.SensorManager
        val gyro = manager?.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE)
        if (!enabled || manager == null || gyro == null) {
            steady.value = enabled
            com.rawr.camera.night.NightMotion.update(com.rawr.camera.night.NightMotion.Reading(enabled, null))
            return@LifecycleStartEffect onStopOrDispose { }
        }
        var stillSinceNs = 0L
        var shake = -1.0
        var lastNs = 0L
        var lastPublishNs = 0L
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(event: android.hardware.SensorEvent) {
                val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
                val rate = kotlin.math.sqrt(x * x + y * y + z * z)
                // Shake: the rate smoothed over about half a second.
                val dt = if (lastNs == 0L) 0.0 else (event.timestamp - lastNs) / 1e9
                lastNs = event.timestamp
                shake = if (shake < 0) rate.toDouble() else shake + (rate - shake) * (dt / 0.5).coerceIn(0.0, 1.0)
                if (rate > NIGHT_STEADY_RAD_S) {
                    stillSinceNs = 0L
                    steady.value = false
                } else {
                    if (stillSinceNs == 0L) stillSinceNs = event.timestamp
                    if (event.timestamp - stillSinceNs >= NIGHT_STEADY_HOLD_NS) steady.value = true
                }
                if (event.timestamp - lastPublishNs >= 200_000_000L) {
                    lastPublishNs = event.timestamp
                    com.rawr.camera.night.NightMotion.update(com.rawr.camera.night.NightMotion.Reading(steady.value, shake))
                }
            }
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) = Unit
        }
        manager.registerListener(listener, gyro, android.hardware.SensorManager.SENSOR_DELAY_GAME)
        onStopOrDispose {
            manager.unregisterListener(listener)
            steady.value = false
        }
    }
    return steady
}

private const val NIGHT_STEADY_RAD_S = 0.015f   // ~0.9 °/s
private const val NIGHT_STEADY_HOLD_NS = 1_500_000_000L

/** Night Astro run (mockup v4): the phone's temperature (°C, battery); Android gives apps no camera-sensor one. */
@Composable
internal fun rememberPhoneTemperature(): androidx.compose.runtime.State<Float?> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val temp = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Float?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val intent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            temp.value = intent?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }
            kotlinx.coroutines.delay(5_000L)
            com.rawr.camera.integration.AppVisibility.awaitVisible()
        }
    }
    return temp
}
