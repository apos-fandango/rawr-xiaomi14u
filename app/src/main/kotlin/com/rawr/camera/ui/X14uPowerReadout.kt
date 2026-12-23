package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.rawr.camera.integration.PowerReading
import java.util.Locale

/**
 * X14U power readout (Dec 22, user's mockup): a box the size of the compact histogram, mirroring it on the left, with
 * the heat dot and watts over the battery temperature and Rawr's CPU share; a tap opens the full card. Follows the
 * Classic / Bronze lettering and the style's accent. Null while Settings > Debug > Power Readout is off.
 */
@Composable
internal fun rememberPowerReadout(): ScopeReadout? {
    val extras = LocalCaptureExtras.current
    val readings = extras.powerReading ?: return null
    val settings = extras.lookRefSettings ?: return null
    val enabled by settings.collectAsState()
    if (!enabled.powerReadoutEnabled) return null
    val skip = extras.llfIdleSkip
    val onSkip = extras.onLlfIdleSkip
    return remember(readings, skip) {
        ScopeReadout(
            compact = { val r by readings.collectAsState(); PowerCompact(r) },
            card = {
                val r by readings.collectAsState()
                val skipOn = skip?.collectAsState()?.value
                PowerCard(r, skipOn, onSkip)
            }
        )
    }
}

private class PowerColors(val text: Color, val dim: Color, val accent: Color)

@Composable
private fun powerColors(): PowerColors {
    val classic = isClassicStyle()
    return PowerColors(
        text = if (classic) ClassicColors.Engraved else Color.White,
        dim = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f),
        accent = CaptureColors.Accent
    )
}

/** Android's thermal status as a dot: none dim, light the accent, moderate orange, severe and worse red. */
private fun heatColor(heat: Int, c: PowerColors): Color = when {
    heat <= 0 -> c.dim
    heat == 1 -> c.accent
    heat == 2 -> Color(0xFFFF8A3D)
    else -> Color(0xFFE5483B)
}

private fun heatName(heat: Int): String = when (heat) {
    0 -> "none"
    1 -> "light"
    2 -> "moderate"
    3 -> "severe"
    4 -> "critical"
    5 -> "emergency"
    6 -> "shutdown"
    else -> "unknown"
}

private fun fmt(v: Float, digits: Int = 1) = "%.${digits}f".format(Locale.ROOT, v)

private val Panel = Color(0xFF0C0B0A)

@Composable
private fun PowerCompact(r: PowerReading?) {
    val c = powerColors()
    val size = dpText(9f)
    Box(
        Modifier.fillMaxSize().background(Panel.copy(alpha = .78f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Column {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = heatColor(r?.heat ?: -1, c))) { append("● ") }
                    append(
                        when {
                            r == null -> "…"
                            r.plugged -> "USB"
                            r.watts == null -> "– W"
                            else -> fmt(r.watts) + " W"
                        }
                    )
                },
                color = c.text, fontSize = size, fontFamily = FontFamily.Monospace, maxLines = 1, lineHeight = dpText(11f)
            )
            Text(
                if (r == null) "" else (r.batteryC?.let { fmt(it) + "°" } ?: "–°") + " " + fmt(r.cpu, 0) + "%",
                color = c.dim, fontSize = size, fontFamily = FontFamily.Monospace, maxLines = 1, lineHeight = dpText(11f)
            )
        }
    }
}

@Composable
private fun PowerCard(r: PowerReading?, skipOn: Boolean? = null, onSkip: (Boolean) -> Unit = {}) {
    val c = powerColors()
    val size = dpText(11f)
    @Composable
    fun row(label: String, value: @Composable () -> Unit) {
        Row(Modifier.fillMaxWidth().height(19.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = c.dim, fontSize = size, fontFamily = FontFamily.Monospace, maxLines = 1)
            value()
        }
    }
    @Composable
    fun value(text: String, color: Color = c.text) =
        Text(text, color = color, fontSize = size, fontFamily = FontFamily.Monospace, maxLines = 1)
    Column(
        Modifier.width(248.dp).background(Panel.copy(alpha = .92f), RoundedCornerShape(4.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("POWER", color = if (isClassicStyle()) ClassicColors.Copper else c.text, fontSize = size, fontFamily = FontFamily.Monospace)
            Text("10 s avg", color = c.dim, fontSize = size, fontFamily = FontFamily.Monospace)
        }
        if (r == null) {
            value("Reading…", c.dim)
            return@Column
        }
        row("Draw") {
            when {
                r.plugged -> value("charging (USB)", c.dim)
                r.watts == null -> value("unknown", c.dim)
                else -> Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = c.accent)) { append(fmt(r.watts) + " W") }
                        r.milliamps?.let { append(" · $it mA") }
                    },
                    color = c.text, fontSize = size, fontFamily = FontFamily.Monospace, maxLines = 1
                )
            }
        }
        row("Heat") {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = heatColor(r.heat, c))) { append("● ") }
                    append(heatName(r.heat))
                    if (!r.headroom.isNaN()) append(" · room " + fmt(r.headroom, 2))
                },
                color = c.text, fontSize = size, fontFamily = FontFamily.Monospace, maxLines = 1
            )
        }
        row("Battery") { value(r.batteryC?.let { fmt(it) + " °C" } ?: "–") }
        row("CPU") { value(fmt(r.cpu, 0) + " % of ${r.cores} cores") }
        row("Memory") { value(r.memoryMb?.let { "$it MB" } ?: "–") }
        if (r.nativeMb != null || r.graphicsMb != null) {
            row("") { value("native ${r.nativeMb ?: "–"} · GPU ${r.graphicsMb ?: "–"}", c.dim) }
        }
        // Dec 23: the kernel's count of this app's GPU memory (most Vulkan memory is missing from the line above).
        r.gpuMemMb?.let { mb -> row("GPU mem") { value(if (mb >= 1024) fmt(mb / 1024f, 2) + " GB" else "$mb MB") } }
        // Dec 23: the phone's available memory; it shows what Rawr's GPU memory takes from other apps.
        r.freeRamMb?.let { mb ->
            row("Free RAM") { value(fmt(mb / 1024f, 1) + " GB" + (r.totalRamMb?.let { " of " + fmt(it / 1024f, 1) } ?: "")) }
        }
        row("View") { value(if (r.fps < 0.5f) "resting" else fmt(r.fps, 0) + " fps") }
        // Dec 22: did a saving idle the GPU or only clock it down? Null where the kernel files aren't readable.
        row("GPU") {
            value(
                if (r.gpuMhz == null && r.gpuBusy == null) "not readable"
                else listOfNotNull(r.gpuMhz?.let { "$it MHz" }, r.gpuBusy?.let { "$it % busy" }).joinToString(" · "),
                if (r.gpuMhz == null && r.gpuBusy == null) c.dim else c.text
            )
        }
        // A bench aid (Dec 22): Local tone measures 1 frame in 3 while it has nothing to compress; tap to compare.
        if (skipOn != null) {
            row("LT skip") {
                Text(
                    if (skipOn) "On" else "Off",
                    color = if (skipOn) c.accent else c.dim, fontSize = size, fontFamily = FontFamily.Monospace, maxLines = 1,
                    modifier = Modifier
                        .background((if (skipOn) c.accent else c.dim).copy(alpha = .18f), RoundedCornerShape(50))
                        .clickable { onSkip(!skipOn) }
                        .padding(horizontal = 10.dp, vertical = 1.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp).fillMaxWidth())
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.dim.copy(alpha = .4f)))
        Text(
            "On: " + r.on, color = c.dim, fontSize = size, fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}
