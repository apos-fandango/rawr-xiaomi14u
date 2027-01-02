package com.rawr.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.FilmSimQuickParam
import com.rawr.camera.model.Orientation
import com.rawr.camera.settings.model.AgxLookData
import com.rawr.camera.settings.model.AgxPreset
import com.rawr.camera.settings.model.CurvePoint
import com.rawr.camera.settings.model.GradingCurves
import com.rawr.camera.settings.model.LookControl
import com.rawr.camera.settings.model.LookSettings
import com.rawr.camera.settings.model.LookTab
import com.rawr.camera.settings.model.LookTonemap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * X14U Rextone step 4 (Dec 22, design agreed with the user): the tone look editor, in the film recipe editor's frame
 * (header ✕ / number and name / hold to compare / ✓, sections, parts, one row per setting with its own slider).
 * Sections follow Ed's look builder tabs: SPATIAL (Local tone, Dehaze), COLOUR (wheels, balance, equalizer, limit),
 * CURVES (L R G B in stops), TONEMAP (the tone mapper and its settings), LUT. Every change goes to the picture at once
 * ([onChange]); ✕ puts the look back as it was, ✓ saves it (a built-in look asks for a name). Classic and Bronze draw it
 * in their own colours (metal panel, engraved lettering), as the film editor.
 */
internal data class ToneLut(val id: String, val name: String)

/**
 * X14U Rextone (Dec 22, user's mockup): the live picture's histograms behind the curves, from the scene meter: L
 * (luminance) and AP1 R, G, B, each [BINS] shares over [MIN]..[MAX] stops from mid-grey after the render gain (the
 * curves' own axis), each channel's clipped share, and where clipping starts in stops.
 */
class LookHistogram(
    val bins: List<FloatArray>,
    val clipped: FloatArray,
    val clipStops: Float,
    /**
     * X14U (Dec 22, user's mockup): the finished picture's histogram (display luma, black to white, [RESULT_BINS]
     * shares) and its share with a channel at full white; null when not measured.
     */
    val result: FloatArray? = null,
    val resultClipped: Float = 0f
) {
    companion object {
        const val BINS = 72
        const val MIN = -10f
        const val MAX = 8f
        const val RESULT_BINS = 50

        /**
         * From the native layout (4 x [BINS] bins, 4 clipped shares, the clip point, then optionally [RESULT_BINS]
         * result shares and the result's clipped share); null when empty.
         */
        fun fromNative(values: FloatArray): LookHistogram? {
            val base = 4 * BINS + 5
            if (values.size != base && values.size != base + RESULT_BINS + 1) return null
            val result = if (values.size > base) values.copyOfRange(base, base + RESULT_BINS) else null
            return LookHistogram(
                bins = (0 until 4).map { c -> values.copyOfRange(c * BINS, (c + 1) * BINS) },
                clipped = values.copyOfRange(4 * BINS, 4 * BINS + 4),
                clipStops = values[4 * BINS + 4],
                result = result,
                resultClipped = if (result != null) values[base + RESULT_BINS] else 0f
            )
        }
    }
}

internal enum class ToneSection(val title: String, val tab: LookTab, val parts: List<String>) {
    Spatial("SPATIAL", LookTab.Spatial, listOf("Local tone", "Dehaze")),
    Colour("COLOUR", LookTab.Colour, listOf("Wheels", "Balance", "Equalizer", "Limit")),
    Curves("CURVES", LookTab.Curves, emptyList()),
    Tonemap("TONEMAP", LookTab.Tonemap, emptyList()),
    Lut("LUT", LookTab.LookLut, emptyList())
}

/** One setting of the tone editor as a row. */
internal sealed interface ToneRow {
    val key: String
    val label: String
    val changed: Boolean

    data class Slider(
        override val key: String,
        override val label: String,
        val value: Float,
        val default: Float,
        val min: Float,
        val max: Float,
        val step: Float,
        val decimals: Int,
        val unit: String = "",
        /** What the value reads as (×100 for a 0..1 strength shown in %). */
        val scale: Float = 1f,
        val set: (LookSettings, Float) -> LookSettings
    ) : ToneRow {
        override val changed get() = value != default
    }

    data class Switch(
        override val key: String,
        override val label: String,
        val on: Boolean,
        val default: Boolean,
        val toggle: (LookSettings) -> LookSettings
    ) : ToneRow {
        override val changed get() = on != default
    }

    /** A small heading over the rows that follow (AgX's groups, SPATIAL's two stages in the film editor). */
    data class Header(override val label: String) : ToneRow {
        override val key get() = "header_$label"
        override val changed get() = false
    }

    data class Choice(
        override val key: String,
        override val label: String,
        val options: List<String>,
        val selected: Int,
        val default: Int,
        val pick: (LookSettings, Int) -> LookSettings
    ) : ToneRow {
        override val changed get() = selected != default
    }
}

private fun fmt(v: Float, decimals: Int) = String.format(Locale.US, "%.${decimals}f", v)

/** A [LookControl] as its row: switches for Off / On, lists for other choices, sliders otherwise. */
private fun LookSettings.row(c: LookControl, label: String, unit: String = "", decimals: Int = 0): ToneRow {
    val v = this[c]
    val choices = c.choices
    return when {
        choices != null && choices == listOf("Off", "On") ->
            ToneRow.Switch(c.key, label, v >= .5f, c.default >= .5f) { it.with(c, if (it[c] >= .5f) 0f else 1f) }
        choices != null -> ToneRow.Choice(c.key, label, choices, v.roundToInt(), c.default.roundToInt()) { l, i -> l.with(c, i.toFloat()) }
        else -> {
            val range = c.max - c.min
            val step = when {
                decimals == 0 -> 1f
                range <= 2f -> .01f
                range <= 40f -> .05f
                else -> .1f
            }
            ToneRow.Slider(c.key, label, v, c.default, c.min, c.max, step, decimals, unit) { l, x -> l.with(c, x) }
        }
    }
}

internal val EqColours = listOf("Red", "Orange", "Yellow", "Green", "Cyan", "Blue", "Lavender", "Magenta")
/** The equalizer's nodes on the hue strip (degrees, darktable's default placement) and their swatches. */
private val EqHues = listOf(20f, 50f, 90f, 140f, 190f, 230f, 270f, 320f)

internal fun eqControl(mode: Int, colour: Int): LookControl =
    LookControl.valueOf(listOf("EqHue", "EqSat", "EqBright")[mode] + EqColours[colour])

/** How far out (0..1) a wheel draws a chroma: its square root, so the small chromas used most get the room. */
private fun wheelRadius(chroma: Float) = kotlin.math.sqrt((chroma / 100f).coerceIn(0f, 1f))

/** The large wheel's dot moves at this share of the finger's speed. */
private const val WHEEL_SPEED = .35f

/** The colour wheels: Global, Shadows, Mid (darktable "power"), Highlights. */
private val WheelNames = listOf("Global", "Shadows", "Mid", "Highs")
private val WheelKeys = listOf("Global", "Shadows", "Power", "Highlights")
internal fun wheelControl(wheel: Int, what: String) = LookControl.valueOf("Cb" + WheelKeys[wheel] + what)

@Composable
internal fun X14uToneEditorPanel(
    look: LookSettings,
    luts: List<ToneLut>,
    /** "L3": the look's number. */
    label: String,
    title: String,
    /** Unsaved changes (the dot after the name). */
    modified: Boolean,
    orientation: Orientation,
    onChange: (LookSettings) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    /** Hold to compare: true while the look as it was should show. */
    onCompare: (Boolean) -> Unit = {},
    /** The live picture's histograms (CURVES). */
    histogram: LookHistogram? = null,
    /** X14U (Dec 22): the section to open at ("CURVES"); null = SPATIAL. */
    startSection: String? = null,
    modifier: Modifier = Modifier
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val engraved = if (classic) ClassicColors.Engraved else Color.White
    val dimText = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f)
    var section by remember { mutableStateOf(ToneSection.entries.firstOrNull { it.title == startSection } ?: ToneSection.Spatial) }
    var partIndex by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf<String?>(null) }
    var wheel by remember { mutableIntStateOf(0) }
    var eqMode by remember { mutableIntStateOf(0) }
    var eqColour by remember { mutableIntStateOf(0) }
    var curveChannel by remember { mutableIntStateOf(0) }
    val latest by rememberUpdatedState(look)
    val change by rememberUpdatedState(onChange)
    // X14U (Dec 23, user, Lightroom's undo menu): the session's steps, step 0 the look as the editor opened. A burst
    // of edits to one setting (a slider drag, a curve point moved) is one step: a pause of over half a second or
    // another setting starts the next. Undo / redo / History move along them; a new edit drops the steps ahead.
    // Up to 50 steps; ✕ still puts the look back as it was.
    val history = remember { androidx.compose.runtime.mutableStateListOf(ToneStep(look, "Opened", "")) }
    var at by remember { mutableIntStateOf(0) }
    var lastEditAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var historyOpen by remember { mutableStateOf(false) }
    val record: (LookSettings, LookSettings, String, String) -> Unit = { before, after, name, value ->
        val now = android.os.SystemClock.uptimeMillis()
        if (at == history.lastIndex && at > 0 && history[at].name == name && now - lastEditAt <= 500L) {
            history[at] = ToneStep(after, name, value)
        } else {
            while (history.lastIndex > at) history.removeAt(history.lastIndex)
            if (history.isEmpty()) history.add(ToneStep(before, "Opened", ""))
            history.add(ToneStep(after, name, value))
            if (history.size > 51) history.removeAt(1)
            at = history.lastIndex
        }
        lastEditAt = now
    }
    val edit: ((LookSettings) -> LookSettings) -> Unit = { f ->
        val before = latest
        val after = f(before)
        if (after != before) {
            val openPart = section.parts.getOrNull(partIndex.coerceIn(0, (section.parts.size - 1).coerceAtLeast(0)))
            val (name, value) = stepLabel(before, after, section, openPart, luts, wheel, eqMode, eqColour, curveChannel)
            record(before, after, name, value)
        }
        change(after)
    }
    val jump: (Int) -> Unit = { i ->
        if (i in history.indices && i != at) {
            at = i
            lastEditAt = 0L
            change(history[i].look)
        }
    }
    val reset: () -> Unit = {
        val opened = history.first().look
        if (latest != opened) {
            record(latest, opened, "Reset", "")
            lastEditAt = 0L
            change(opened)
        }
    }
    val part = section.parts.getOrNull(partIndex.coerceIn(0, (section.parts.size - 1).coerceAtLeast(0)))

    Column(
        modifier
            .then(if (classic) Modifier.classicPanel(corner = 0.dp, opaque = true) else Modifier.background(X14uPanelStyle.Panel.copy(alpha = 1f)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("x14u_tone_editor")
    ) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            X14uTextRoundButton("✕", false, orientation, onCancel)
            Row(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontFamily = CaptureMono, fontSize = dpText(14f), color = accent)
                Spacer(Modifier.width(8.dp))
                Text(title, fontFamily = X14uFont, fontSize = dpText(14f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (classic) ClassicColors.Copper else Color.White)
                if (modified) {
                    Spacer(Modifier.width(5.dp))
                    Box(Modifier.size(6.dp).background(accent, CircleShape))
                }
            }
            ToneUndoButton(
                canUndo = at > 0, canRedo = at < history.lastIndex, canReset = look != history.first().look,
                steps = history.size - 1,
                onUndo = { jump(at - 1) }, onRedo = { jump(at + 1) }, onReset = reset,
                onHistory = { historyOpen = true; picking = null }
            )
            Spacer(Modifier.width(8.dp))
            FilmCompareKnob(onCompare)
            Spacer(Modifier.width(8.dp))
            X14uTextRoundButton("✓", true, orientation, onSave)
        }
        // Sections, the open one underlined, a dot after those that differ from their defaults.
        Row(Modifier.fillMaxWidth().padding(top = 4.dp).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically) {
            ToneSection.entries.forEach { s ->
                val open = s == section
                Row(
                    Modifier
                        .clickable { haptics.selection(); section = s; partIndex = 0; picking = null; historyOpen = false }
                        .drawBehind { if (open) drawRect(accent, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
                        .padding(horizontal = 9.dp, vertical = 9.dp)
                        .testTag("x14u_tone_editor_section_${s.name.lowercase()}"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(s.title, fontFamily = CaptureMono, fontSize = dpText(11.5f), maxLines = 1, color = if (open) engraved else dimText)
                    if (look.isTabChanged(s.tab)) {
                        Spacer(Modifier.width(4.dp))
                        Box(Modifier.size(5.dp).background(accent, CircleShape))
                    }
                }
            }
        }
        if (section.parts.size > 1 && picking == null) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                section.parts.forEachIndexed { i, name ->
                    Text(name, fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1,
                        color = if (name == part) accent else dimText,
                        modifier = Modifier.clickable { haptics.selection(); partIndex = i; picking = null }
                            .padding(horizontal = 9.dp, vertical = 7.dp)
                            .testTag("x14u_tone_editor_part_$i"))
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 2.dp).height(1.dp).background(Color.White.copy(alpha = .1f)))
        if (historyOpen) {
            ToneHistoryList(history, at, engraved, dimText, Modifier.fillMaxWidth().weight(1f),
                onClose = { historyOpen = false }) { i -> jump(i) }
        } else Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
            val rows = toneRows(look, section, part, luts, wheel, eqMode, eqColour)
            val pickRow = rows.firstOrNull { it.key == picking } as? ToneRow.Choice
            if (pickRow != null) {
                FilmEditorOptions(pickRow.label, pickRow.options, pickRow.selected, ribbons = false, onBack = { picking = null }) { i ->
                    edit { pickRow.pick(it, i) }
                    picking = null
                }
            } else ToneEditorBody(look, section, part, rows, wheel, eqMode, eqColour, curveChannel, engraved, dimText,
                onWheel = { wheel = it }, onEqMode = { eqMode = it }, onEqColour = { eqColour = it },
                onCurveChannel = { curveChannel = it }, onOpenList = { picking = it }, histogram = histogram, edit = edit)
        }
    }
}

/** The open part: its drawn control (wheels, equalizer strip, curve graph), then its rows. */
@Composable
private fun ToneEditorBody(
    look: LookSettings,
    section: ToneSection,
    part: String?,
    rows: List<ToneRow>,
    wheel: Int,
    eqMode: Int,
    eqColour: Int,
    curveChannel: Int,
    engraved: Color,
    dimText: Color,
    onWheel: (Int) -> Unit,
    onEqMode: (Int) -> Unit,
    onEqColour: (Int) -> Unit,
    onCurveChannel: (Int) -> Unit,
    onOpenList: (String) -> Unit,
    histogram: LookHistogram?,
    edit: ((LookSettings) -> LookSettings) -> Unit
) {
        // The drawn parts sit over their rows.
        when {
            section == ToneSection.Colour && part == "Wheels" -> ToneWheels(look, wheel, onWheel) { h, c ->
                edit { it.with(wheelControl(wheel, "Hue"), h).with(wheelControl(wheel, "Chroma"), c) }
            }
            section == ToneSection.Colour && part == "Equalizer" -> {
                ToneChips(listOf("HUE", "SATURATION", "BRIGHTNESS"), eqMode, onEqMode)
                ToneEqualizerStrip(look, eqMode, eqColour, onEqColour) { colour, v -> edit { it.with(eqControl(eqMode, colour), v) } }
            }
            section == ToneSection.Curves -> {
                ToneChips(listOf("L", "R", "G", "B"), curveChannel, onCurveChannel)
                ToneCurveGraph(
                    points = look.curves.channel(curveChannel),
                    identity = GradingCurves.IDENTITY,
                    span = GradingCurves.SPAN_MIN..GradingCurves.SPAN_MAX,
                    maxPoints = GradingCurves.MAX_POINTS,
                    ink = listOf(engraved, Color(0xFFE5564B), Color(0xFF5BC26A), Color(0xFF5A8DEB))[curveChannel],
                    grid = 2f,
                    histogram = histogram?.bins?.getOrNull(curveChannel),
                    clipAt = histogram?.clipStops,
                    stops = true,
                    result = histogram?.result,
                    resultClipped = histogram?.resultClipped ?: 0f
                ) { pts -> edit { it.copy(curves = it.curves.with(curveChannel, pts)) } }
                Text("Tap adds a point · drag moves it · drag it out removes it · double tap straightens",
                    fontFamily = X14uFont, fontSize = dpText(10.5f), color = dimText, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp))
            }
            section == ToneSection.Tonemap && look.tonemap == LookTonemap.CustomCurve -> {
                ToneCurveGraph(
                    points = look.baseCurvePoints,
                    identity = LookSettings.BASE_CURVE_NEUTRAL,
                    span = 0f..1f,
                    maxPoints = LookSettings.BASE_CURVE_MAX,
                    ink = engraved,
                    grid = .25f
                ) { pts -> edit { it.withBaseCurve(pts) } }
            }
        }
        if (section == ToneSection.Tonemap && look.tonemap == LookTonemap.Ntrl)
            Text("${look.tonemap.label} has no settings of its own.", fontFamily = X14uFont, fontSize = dpText(12f),
                color = dimText, modifier = Modifier.padding(vertical = 10.dp, horizontal = 2.dp))
        // A switched-off stage's settings show dim (touching one switches the stage on, as in the film editor).
        val stageOff = when {
            section == ToneSection.Spatial && part == "Dehaze" -> !look.dehazeOn
            section == ToneSection.Spatial -> !look.localToneOn
            section == ToneSection.Colour && part == "Limit" -> look[LookControl.LimitOn] < .5f
            else -> false
        }
        val masters = setOf("dehazeOn", "localToneOn", LookControl.LimitOn.key)
        rows.forEach { r ->
            ToneEditorRow(r, dim = stageOff && r.key !in masters, onSet = { v -> edit { (r as ToneRow.Slider).set(it, v) } },
                onReset = {
                    when (r) {
                        is ToneRow.Slider -> edit { r.set(it, r.default) }
                        is ToneRow.Choice -> if (r.default in r.options.indices) edit { r.pick(it, r.default) }
                        is ToneRow.Switch, is ToneRow.Header -> Unit
                    }
                },
                onToggle = { edit { (r as ToneRow.Switch).toggle(it) } },
                onOpenList = { onOpenList(r.key) })
        }
}

/** The rows of a section's part (the drawn wheels, strip and graphs come with their own). */
internal fun toneRows(
    look: LookSettings,
    section: ToneSection,
    part: String?,
    luts: List<ToneLut>,
    wheel: Int,
    eqMode: Int,
    eqColour: Int
): List<ToneRow> = when (section) {
    ToneSection.Spatial -> if (part == "Dehaze") listOf(
        ToneRow.Switch("dehazeOn", "Dehaze", look.dehazeOn, false) { it.copy(dehazeOn = !it.dehazeOn) },
        ToneRow.Slider("dehaze", "Strength", look.dehaze, .2f, 0f, 1f, .01f, 0, "%", 100f) { l, v -> l.copy(dehaze = v, dehazeOn = true) },
        ToneRow.Slider("dehazeDistance", "Distance", look.dehazeDistance, .2f, 0f, 1f, .01f, 2) { l, v -> l.copy(dehazeDistance = v, dehazeOn = true) },
        ToneRow.Switch("dehazeInVideo", "In video", look.dehazeInVideo, true) { it.copy(dehazeInVideo = !it.dehazeInVideo) }
    ) else listOf(
        ToneRow.Switch("localToneOn", "Local tone", look.localToneOn, true) { it.copy(localToneOn = !it.localToneOn) },
        ToneRow.Switch("localToneAuto", "Automatic", look.localToneAuto, true) { it.copy(localToneAuto = !it.localToneAuto, localToneOn = true) },
        ToneRow.Slider("localToneTarget", "Range", look.localToneTarget, LookSettings().localToneTarget, 3f, 12f, .5f, 1, " st") { l, v ->
            l.copy(localToneTarget = v, localToneOn = true, localToneAuto = true)
        },
        ToneRow.Slider("localToneShadows", "Shadows", look.localToneShadows, 0f, -100f, 100f, 1f, 0) { l, v -> l.copy(localToneShadows = v, localToneOn = true) },
        ToneRow.Slider("localToneHighlights", "Highlights", look.localToneHighlights, 0f, -100f, 100f, 1f, 0) { l, v -> l.copy(localToneHighlights = v, localToneOn = true) },
        ToneRow.Slider("localToneDetail", "Local contrast", look.localToneDetail, 0f, -100f, 100f, 1f, 0) { l, v -> l.copy(localToneDetail = v, localToneOn = true) },
        ToneRow.Switch("localToneInVideo", "In video", look.localToneInVideo, true) { it.copy(localToneInVideo = !it.localToneInVideo) }
    )
    ToneSection.Colour -> when (part) {
        "Wheels" -> listOf(
            look.row(wheelControl(wheel, "Luminance"), "Luminance", "%"),
            look.row(wheelControl(wheel, "Hue"), "Hue", "°"),
            (look.row(wheelControl(wheel, "Chroma"), "Chroma", "%", 1) as ToneRow.Slider).let {
                it.copy(max = maxOf(30f, it.value), step = .1f)
            }
        )
        "Equalizer" -> listOf(
            look.row(eqControl(eqMode, eqColour), EqColours[eqColour], if (eqMode == 0) "°" else "%"),
            look.row(LookControl.EqNodePlacement, "Node placement", "°", 1),
            look.row(LookControl.EqHueSmoothing, "Hue smoothing", "", 2),
            look.row(LookControl.EqWhiteLevel, "White level", " EV", 2)
        )
        "Limit" -> listOf(
            look.row(LookControl.LimitOn, "Gamut limit"),
            (look.row(LookControl.LimitGamut, "Compression", "", 2) as ToneRow.Slider).let { r ->
                // Touching it switches the limit on (as Local tone and Dehaze).
                r.copy(set = { l, v -> l.with(LookControl.LimitGamut, v).with(LookControl.LimitOn, 1f) })
            },
            look.row(LookControl.LimitClip, "Clip negatives")
        )
        else -> listOf(
            ToneRow.Slider("chroma", "Chroma", look.chroma, 0f, -100f, 100f, 1f, 0, "%") { l, v -> l.copy(chroma = v) },
            ToneRow.Slider("vibrance", "Vibrance", look.vibrance, 0f, -100f, 100f, 1f, 0, "%") { l, v -> l.copy(vibrance = v) },
            ToneRow.Slider("saturation", "Saturation", look.saturation, 0f, -100f, 100f, 1f, 0, "%") { l, v -> l.copy(saturation = v) },
            ToneRow.Slider("brilliance", "Brilliance", look.brilliance, 0f, -100f, 100f, 1f, 0, "%") { l, v -> l.copy(brilliance = v) },
            look.row(LookControl.CbContrast, "Contrast", "%"),
            look.row(LookControl.CbHueShift, "Hue shift", "°"),
            look.row(LookControl.CbChromaShadows, "Chroma shadows", "%"),
            look.row(LookControl.CbChromaMidtones, "Chroma mids", "%"),
            look.row(LookControl.CbChromaHighlights, "Chroma highs", "%"),
            look.row(LookControl.CbSaturationShadows, "Sat. shadows", "%"),
            look.row(LookControl.CbSaturationMidtones, "Sat. mids", "%"),
            look.row(LookControl.CbSaturationHighlights, "Sat. highs", "%"),
            look.row(LookControl.CbBrillianceShadows, "Brill. shadows", "%"),
            look.row(LookControl.CbBrillianceMidtones, "Brill. mids", "%"),
            look.row(LookControl.CbBrillianceHighlights, "Brill. highs", "%"),
            look.row(LookControl.CbShadowsWeight, "Shadows weight", "%"),
            look.row(LookControl.CbHighlightsWeight, "Highs weight", "%"),
            look.row(LookControl.CbMaskGreyFulcrum, "Mask fulcrum", "%", 2),
            look.row(LookControl.CbWhiteFulcrum, "White fulcrum", " EV", 2),
            look.row(LookControl.CbGreyFulcrum, "Contrast fulcrum", "%", 2)
        )
    }
    ToneSection.Curves -> emptyList()
    ToneSection.Tonemap -> {
        val maps = LookTonemap.entries.filter { it != LookTonemap.TechnicalLut || luts.isNotEmpty() }
        val mapper = ToneRow.Choice("tonemap", "Tone mapper", maps.map { it.label }, maps.indexOf(look.tonemap).coerceAtLeast(0),
            maps.indexOf(LookTonemap.Ntrl)) { l, i ->
            val t = maps[i]
            l.copy(tonemap = t, agx = if (t == LookTonemap.AgX) l.agx ?: AgxLookData.Rawr else l.agx)
        }
        listOf<ToneRow>(mapper) + when (look.tonemap) {
            LookTonemap.AgX -> {
                val presets = AgxPreset.entries
                val agx = look.agx ?: AgxLookData.Rawr
                val at = presets.indexOf(agx.preset)
                val preset = ToneRow.Choice("agxPreset", "AgX preset", presets.map { it.label }, at, presets.indexOf(AgxPreset.Rawr)) { l, i ->
                    l.copy(agx = AgxLookData(presets[i], presets[i].defaults))
                }
                // Every AgX setting under its group (darktable's sections), changed against the preset's own values.
                listOf<ToneRow>(preset) + com.rawr.camera.settings.model.AgxGroup.entries.flatMap { g ->
                    val specs = com.rawr.camera.settings.model.AgxCatalog.group(g)
                    if (specs.isEmpty()) emptyList() else listOf<ToneRow>(ToneRow.Header(g.title)) + specs.map { spec ->
                        ToneRow.Slider(
                            key = "agx_${spec.jsonKey}",
                            label = spec.longLabel.replace("Relative Exposure", "exp.").replace("Target ", "T. "),
                            value = agx.values.valueOf(spec.parameter),
                            default = agx.preset.defaults.valueOf(spec.parameter),
                            min = minOf(spec.minimum, spec.maximum),
                            max = maxOf(spec.minimum, spec.maximum),
                            step = spec.step,
                            decimals = spec.decimals,
                            unit = spec.unit,
                            scale = spec.displayScale
                        ) { l, v ->
                            val d = l.agx ?: AgxLookData.Rawr
                            l.copy(agx = d.copy(values = d.values.with(spec.parameter, v)))
                        }
                    }
                }
            }
            LookTonemap.Sigmoid -> listOf(
                ToneRow.Slider("sigmoidContrast", "Contrast", look.sigmoidContrast, 1.5f, .1f, 10f, .01f, 2) { l, v -> l.copy(sigmoidContrast = v) },
                ToneRow.Slider("sigmoidSkew", "Skew", look.sigmoidSkew, 0f, -1f, 1f, .01f, 2) { l, v -> l.copy(sigmoidSkew = v) },
                look.row(LookControl.SigmoidWhite, "Target white", "%", 1),
                look.row(LookControl.SigmoidBlack, "Target black", "%", 4),
                look.row(LookControl.SigmoidMethod, "Method"),
                look.row(LookControl.SigmoidHuePreservation, "Preserve hue", "%"),
                look.row(LookControl.SigmoidRedInset, "Red inset", "%"),
                look.row(LookControl.SigmoidGreenInset, "Green inset", "%"),
                look.row(LookControl.SigmoidBlueInset, "Blue inset", "%"),
                look.row(LookControl.SigmoidRedRotation, "Red rotation", "°", 1),
                look.row(LookControl.SigmoidGreenRotation, "Green rotation", "°", 1),
                look.row(LookControl.SigmoidBlueRotation, "Blue rotation", "°", 1),
                look.row(LookControl.SigmoidPurity, "Purity", "%")
            )
            LookTonemap.Filmic -> listOf(
                ToneRow.Slider("filmicWhite", "White", look.filmicWhite, 4.56f, 2f, 10f, .01f, 2, " EV") { l, v -> l.copy(filmicWhite = v) },
                ToneRow.Slider("filmicBlack", "Black", look.filmicBlack, -7.65f, -14f, -3f, .01f, 2, " EV") { l, v -> l.copy(filmicBlack = v) },
                ToneRow.Slider("filmicContrast", "Contrast", look.filmicContrast, 1f, .5f, 3f, .01f, 2) { l, v -> l.copy(filmicContrast = v) },
                ToneRow.Slider("filmicLatitude", "Latitude", look.filmicLatitude, .01f, .01f, 50f, .1f, 1, "%") { l, v -> l.copy(filmicLatitude = v) },
                look.row(LookControl.FilmicGreySource, "Grey source", "%", 2),
                look.row(LookControl.FilmicGreyTarget, "Grey target", "%", 2),
                look.row(LookControl.FilmicBlackTarget, "Black target", "%", 3),
                look.row(LookControl.FilmicWhiteTarget, "White target", "%", 1),
                look.row(LookControl.FilmicHardness, "Hardness", "", 2),
                look.row(LookControl.FilmicSaturation, "Saturation", "%"),
                look.row(LookControl.FilmicBalance, "Balance", "%"),
                look.row(LookControl.FilmicAutoHardness, "Auto hardness"),
                look.row(LookControl.FilmicCustomGrey, "Custom grey"),
                look.row(LookControl.FilmicShadows, "Shadows"),
                look.row(LookControl.FilmicHighlights, "Highlights")
            )
            LookTonemap.CustomCurve -> listOf(
                ToneRow.Choice("curvePreserve", "Preserve colours",
                    listOf("None", "Luminance", "Max RGB", "Average", "Sum", "Norm", "Power"), look.curvePreserve, 1) { l, i ->
                    l.copy(curvePreserve = i)
                }
            )
            LookTonemap.ProfileCurve -> listOf(
                look.row(LookControl.ProfileExposure, "Exposure", " EV", 2),
                look.row(LookControl.ProfileShadows, "Shadows", "", 1)
            )
            LookTonemap.TechnicalLut -> {
                val at = luts.indexOfFirst { it.id == look.technicalLutId }
                listOf(ToneRow.Choice("technicalLut", "LUT", luts.map { it.name }, at, -1) { l, i -> l.copy(technicalLutId = luts[i].id) })
            }
            LookTonemap.Ntrl -> emptyList()
        }
    }
    ToneSection.Lut -> listOf(
        ToneRow.Choice("lookLut", "Look LUT", listOf("None") + luts.map { it.name },
            luts.indexOfFirst { it.id == look.lookLutId } + 1, 0) { l, i -> l.copy(lookLutId = if (i == 0) null else luts[i - 1].id) },
        ToneRow.Slider("lookLutStrength", "Strength", look.lookLutStrength, 1f, 0f, 1f, .01f, 0, "%", 100f) { l, v -> l.copy(lookLutStrength = v) }
    )
}

/** One row: name, its own slider and value (as the film editor's rows); switches toggle, lists open with ›. */
@Composable
private fun ToneEditorRow(
    r: ToneRow,
    dim: Boolean,
    onSet: (Float) -> Unit,
    onReset: () -> Unit,
    onToggle: () -> Unit,
    onOpenList: () -> Unit
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val labelColor = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .7f)
    val valueColor = when {
        r.changed -> accent
        classic -> ClassicColors.Engraved
        else -> Color.White
    }
    val toggle by rememberUpdatedState(onToggle)
    val open by rememberUpdatedState(onOpenList)
    val reset by rememberUpdatedState(onReset)
    if (r is ToneRow.Header) {
        Text(r.label.uppercase(), fontFamily = CaptureMono, fontSize = dpText(10.5f), maxLines = 1,
            color = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .45f),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp, start = 2.dp))
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .alpha(if (dim) .45f else 1f)
            .pointerInput(r.key) {
                detectTapGestures(
                    onDoubleTap = { haptics.selection(); reset() },
                    onTap = {
                        when (r) {
                            is ToneRow.Switch -> { haptics.selection(); toggle() }
                            is ToneRow.Choice -> { haptics.selection(); open() }
                            is ToneRow.Slider, is ToneRow.Header -> Unit
                        }
                    }
                )
            }
            .padding(horizontal = 2.dp)
            .testTag("x14u_tone_row_${r.key}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(r.label, fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = labelColor, modifier = Modifier.width(104.dp))
        when (r) {
            is ToneRow.Slider -> {
                val shown = fmt(r.value * r.scale, r.decimals) + r.unit
                val p = FilmSimQuickParam(
                    key = r.key, shortLabel = r.label, value = r.value, defaultValue = r.default,
                    minimum = r.min, maximum = r.max, step = r.step, decimals = r.decimals,
                    displayValue = shown, isDefault = !r.changed
                )
                FilmRowSlider(p, {}, onSet, Modifier.weight(1f).fillMaxHeight())
                Text(shown, fontFamily = CaptureMono, fontSize = dpText(12f), maxLines = 1, textAlign = TextAlign.End,
                    color = valueColor, modifier = Modifier.width(60.dp))
            }
            is ToneRow.Switch -> {
                Spacer(Modifier.weight(1f))
                Text(if (r.on) "On" else "Off", fontFamily = X14uFont, fontSize = dpText(12f),
                    color = if (r.on) accent else labelColor,
                    modifier = Modifier
                        .background(if (r.on) accent.copy(alpha = .18f) else Color.White.copy(alpha = .08f), RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 4.dp))
            }
            is ToneRow.Choice -> {
                Text(r.options.getOrNull(r.selected) ?: "—", fontFamily = X14uFont, fontSize = dpText(12.5f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = valueColor, modifier = Modifier.weight(1f))
                Text("›", fontSize = dpText(16f), color = labelColor, modifier = Modifier.padding(horizontal = 6.dp))
            }
            is ToneRow.Header -> Unit
        }
    }
}

/** A small row of even chips (L R G B, HUE / SATURATION / BRIGHTNESS). */
@Composable
internal fun ToneChips(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEachIndexed { i, l ->
            val on = i == selected
            val shape = RoundedCornerShape(8.dp)
            Box(
                Modifier.weight(1f).height(30.dp)
                    .background(if (classic) ClassicColors.Glass else X14uPanelStyle.Track, shape)
                    .border(1.dp, if (on) accent else Color.White.copy(alpha = .12f), shape)
                    .clickable { haptics.selection(); onPick(i) }
                    .testTag("x14u_tone_chip_$l"),
                contentAlignment = Alignment.Center
            ) {
                Text(l, fontFamily = CaptureMono, fontSize = dpText(11f), maxLines = 1,
                    color = if (on) accent else if (classic) ClassicColors.Engraved else Color.White)
            }
        }
    }
}

private fun hueColor(deg: Float, sat: Float = .75f, value: Float = .9f) =
    Color.hsv(((deg % 360f) + 360f) % 360f, sat.coerceIn(0f, 1f), value)

/**
 * The colour wheels: four small ones to choose (Global, Shadows, Mid, Highs; a dot shows where each is pushed), and the
 * chosen one large: drag to push it toward a hue (angle) by a chroma (distance from the centre); double tap centres it.
 * Its luminance, hue and chroma are rows under it for exact values.
 */
@Composable
internal fun ToneWheels(look: LookSettings, wheel: Int, onWheel: (Int) -> Unit, onPush: (Float, Float) -> Unit) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val ring = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .35f)
    val wheelAlpha = if (classic) .7f else .9f
    val hueSweep = remember { Brush.sweepGradient((0..12).map { hueColor(it * 30f) }) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        WheelNames.forEachIndexed { i, name ->
            val h = look[wheelControl(i, "Hue")]
            val c = look[wheelControl(i, "Chroma")]
            Column(
                Modifier.weight(1f).clickable { haptics.selection(); onWheel(i) }.testTag("x14u_tone_wheel_$i"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Canvas(Modifier.size(38.dp)) {
                    val r = size.minDimension / 2f
                    drawCircle(hueSweep, r, alpha = wheelAlpha * .55f)
                    drawCircle(if (i == wheel) accent else ring, r, style = Stroke(if (i == wheel) 2.dp.toPx() else 1.dp.toPx()))
                    val a = Math.toRadians(h.toDouble())
                    val d = r * wheelRadius(c)
                    drawCircle(Color.White, 2.5.dp.toPx(), center + Offset((cos(a) * d).toFloat(), (-sin(a) * d).toFloat()))
                }
                Text(name, fontFamily = X14uFont, fontSize = dpText(10.5f), maxLines = 1,
                    color = if (i == wheel) accent else if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .6f))
            }
        }
    }
    val hue = look[wheelControl(wheel, "Hue")]
    val chroma = look[wheelControl(wheel, "Chroma")]
    val push by rememberUpdatedState(onPush)
    val latestHue by rememberUpdatedState(hue)
    val latestChroma by rememberUpdatedState(chroma)
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.size(160.dp)
                .pointerInput(wheel) {
                    // User (Dec 22): the wheel moved too much for a slight touch. The dot now follows the finger's
                    // movement, not its spot (a touch alone changes nothing), at a third of the finger's speed, and the
                    // distance from the centre is the square root of the chroma, so small chromas get most of the wheel.
                    var dot = Offset.Zero
                    detectDragGestures(onDragStart = {
                        val d = wheelRadius(latestChroma)
                        val a = Math.toRadians(latestHue.toDouble())
                        dot = Offset((cos(a) * d).toFloat(), (-sin(a) * d).toFloat())
                    }) { change, drag ->
                        change.consume()
                        val r = size.width / 2f
                        dot += drag / r * WHEEL_SPEED
                        val len = hypot(dot.x, dot.y)
                        if (len > 1f) dot /= len
                        val deg = ((Math.toDegrees(atan2(-dot.y, dot.x).toDouble()).toFloat()) + 360f) % 360f
                        val c = (len.coerceAtMost(1f).let { it * it } * 100f)
                        // Near the centre the hue would spin with every tiny move: keep it until the dot is out a little.
                        push(if (len < .04f) latestHue else (deg * 10f).roundToInt() / 10f, (c * 10f).roundToInt() / 10f)
                    }
                }
                .pointerInput(wheel) { detectTapGestures(onDoubleTap = { haptics.selection(); push(0f, 0f) }) }
                .semantics { contentDescription = "${WheelNames[wheel]} wheel: hue ${hue.roundToInt()}°, chroma ${chroma.roundToInt()} %" }
                .testTag("x14u_tone_wheel_big")
        ) {
            val r = size.minDimension / 2f
            drawCircle(hueSweep, r, alpha = wheelAlpha)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF808080), Color(0x00808080)), center, r), r)
            drawCircle(ring, r, style = Stroke(1.5.dp.toPx()))
            drawLine(ring.copy(alpha = .4f), Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1.dp.toPx())
            drawLine(ring.copy(alpha = .4f), Offset(center.x, center.y - r), Offset(center.x, center.y + r), 1.dp.toPx())
            val a = Math.toRadians(hue.toDouble())
            val d = r * wheelRadius(chroma)
            val dot = center + Offset((cos(a) * d).toFloat(), (-sin(a) * d).toFloat())
            drawLine(accent.copy(alpha = .7f), center, dot, 1.5.dp.toPx(), StrokeCap.Round)
            drawCircle(Color.White, 7.dp.toPx(), dot)
            drawCircle(accent, 7.dp.toPx(), dot, style = Stroke(2.dp.toPx()))
        }
    }
}

/**
 * The equalizer: the eight colours as nodes on a hue strip; a node's height is its value in the chosen mode (centre
 * line = unchanged). Tap a node to choose it (its row below gives the exact value), drag one up or down to change it.
 */
@Composable
internal fun ToneEqualizerStrip(look: LookSettings, mode: Int, selected: Int, onSelect: (Int) -> Unit, onSet: (Int, Float) -> Unit) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val ring = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .35f)
    val values = EqColours.indices.map { look[eqControl(mode, it)] }
    val latestValues by rememberUpdatedState(values)
    val set by rememberUpdatedState(onSet)
    val select by rememberUpdatedState(onSelect)
    val hueStrip = remember { Brush.horizontalGradient((0..12).map { hueColor(it * 30f, .6f, .75f) }) }
    fun nodeX(i: Int, w: Float) = w * (i + .5f) / EqColours.size
    Canvas(
        Modifier.fillMaxWidth().height(120.dp).padding(vertical = 4.dp)
            .pointerInput(mode) {
                detectTapGestures { p ->
                    val i = (p.x / size.width * EqColours.size).toInt().coerceIn(0, EqColours.size - 1)
                    haptics.selection(); select(i)
                }
            }
            .pointerInput(mode) {
                var node = 0
                var value = 0f
                detectDragGestures(onDragStart = { p ->
                    node = (p.x / size.width * EqColours.size).toInt().coerceIn(0, EqColours.size - 1)
                    value = latestValues[node]
                    select(node)
                }) { change, drag ->
                    change.consume()
                    val c = eqControl(mode, node)
                    val half = size.height / 2f - 10.dp.toPx()
                    value = (value - drag.y / half * (c.max - c.min) / 2f).coerceIn(c.min, c.max)
                    set(node, value.roundToInt().toFloat())
                }
            }
            .testTag("x14u_tone_equalizer")
    ) {
        val mid = size.height / 2f
        val bandH = 6.dp.toPx()
        drawRect(hueStrip, Offset(0f, mid - bandH / 2f), Size(size.width, bandH), alpha = if (classic) .6f else .8f)
        EqColours.indices.forEach { i ->
            val c = eqControl(mode, i)
            val x = nodeX(i, size.width)
            val half = mid - 10.dp.toPx()
            val y = mid - values[i] / ((c.max - c.min) / 2f) * half
            drawLine(ring.copy(alpha = .3f), Offset(x, 6.dp.toPx()), Offset(x, size.height - 6.dp.toPx()), 1.dp.toPx())
            if (values[i] != 0f) drawLine(accent.copy(alpha = .6f), Offset(x, mid), Offset(x, y), 2.dp.toPx(), StrokeCap.Round)
            drawCircle(hueColor(EqHues[i]), 6.dp.toPx(), Offset(x, y))
            drawCircle(if (i == selected) accent else ring, 7.dp.toPx(), Offset(x, y),
                style = Stroke(if (i == selected) 2.dp.toPx() else 1.dp.toPx()))
        }
    }
}

/**
 * A curve in a square: [points] over [span] on both axes, a grid every [grid], the straight line dim. Tap adds a point
 * on the tapped spot, drag moves the nearest point, dragging it out of the square removes it (down to two), double
 * tap straightens the curve ([identity]).
 */
@Composable
internal fun ToneCurveGraph(
    points: List<CurvePoint>,
    identity: List<CurvePoint>,
    span: ClosedFloatingPointRange<Float>,
    maxPoints: Int,
    ink: Color,
    grid: Float,
    /** X14U (Dec 22): the live picture's histogram for this curve, [LookHistogram.BINS] shares over the span. */
    histogram: FloatArray? = null,
    /** Where clipping starts, in the curve's units (a thin accent bar). */
    clipAt: Float? = null,
    /** Mid-grey (0 stops) as a dashed line, and the dragged point's in → out readout in stops. */
    stops: Boolean = false,
    /** The finished picture's histogram (black to white) and its clipped share: the RESULT strip above the square. */
    result: FloatArray? = null,
    resultClipped: Float = 0f,
    onChange: (List<CurvePoint>) -> Unit
) {
    var dragged by remember { mutableStateOf<CurvePoint?>(null) }
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val line = if (classic) ClassicColors.EngravedDim else Color.White
    val latest by rememberUpdatedState(points)
    val change by rememberUpdatedState(onChange)
    val lo = span.start
    val hi = span.endInclusive
    val w = hi - lo
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        // An explicit square (user, Dec 22: width-led sizing let it grow over the L R G B buttons).
        val side = minOf(maxWidth * .8f, 240.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (stops && result != null) ToneResultStrip(result, resultClipped, ink, Modifier.width(side).padding(bottom = 6.dp))
        Canvas(
            Modifier.size(side)
                .background(if (classic) ClassicColors.Glass else X14uPanelStyle.Track, RoundedCornerShape(6.dp))
                .pointerInput(span) {
                    fun toValue(p: Offset) = CurvePoint(lo + p.x / size.width * w, lo + (1f - p.y / size.height) * w)
                    detectTapGestures(
                        onDoubleTap = { haptics.selection(); change(identity) },
                        onTap = { p ->
                            if (latest.size >= maxPoints) return@detectTapGestures
                            haptics.selection()
                            change((latest + toValue(p)).sortedBy { it.x })
                        }
                    )
                }
                .pointerInput(span) {
                    var index = -1
                    detectDragGestures(
                        onDragStart = { p ->
                            val pts = latest
                            index = pts.indices.minByOrNull { k ->
                                val q = Offset((pts[k].x - lo) / w * size.width, (1f - (pts[k].y - lo) / w) * size.height)
                                (q - p).getDistance()
                            } ?: -1
                        },
                        onDragEnd = { index = -1; dragged = null },
                        onDragCancel = { index = -1; dragged = null }
                    ) { ch, _ ->
                        ch.consume()
                        val pts = latest
                        if (index !in pts.indices) return@detectDragGestures
                        val p = ch.position
                        val margin = 28.dp.toPx()
                        val out = p.x < -margin || p.y < -margin || p.x > size.width + margin || p.y > size.height + margin
                        if (out && pts.size > 2) {
                            haptics.selection()
                            change(pts.filterIndexed { k, _ -> k != index })
                            index = -1
                            dragged = null
                            return@detectDragGestures
                        }
                        val x = (lo + p.x / size.width * w).coerceIn(lo, hi)
                        val y = (lo + (1f - p.y / size.height) * w).coerceIn(lo, hi)
                        // Between its neighbours, so the order holds while dragging.
                        val minX = pts.getOrNull(index - 1)?.x?.plus(w * .01f) ?: lo
                        val maxX = pts.getOrNull(index + 1)?.x?.minus(w * .01f) ?: hi
                        val moved = CurvePoint(x.coerceIn(minX, maxX), y)
                        dragged = moved
                        change(pts.mapIndexed { k, q -> if (k == index) moved else q })
                    }
                }
                .testTag("x14u_tone_curve")
        ) {
            fun pos(p: CurvePoint) = Offset((p.x - lo) / w * size.width, (1f - (p.y - lo) / w) * size.height)
            // The live histogram first, under everything (the tallest bin at 42% of the square's height).
            if (histogram != null && histogram.isNotEmpty()) {
                val peak = histogram.max().takeIf { it > 0f }
                if (peak != null) {
                    val bw = size.width / histogram.size
                    val hist = Path().apply {
                        moveTo(0f, size.height)
                        histogram.forEachIndexed { k, v ->
                            val y = size.height - (v / peak).coerceIn(0f, 1f) * size.height * .42f
                            lineTo(k * bw, y)
                            lineTo((k + 1) * bw, y)
                        }
                        lineTo(size.width, size.height)
                        close()
                    }
                    drawPath(hist, ink, alpha = if (ink == line) .16f else .24f)
                    // X14U (Dec 22, user's mockup): the same tones after the curve, along the left edge (output axis),
                    // so a dragged point shows where it sends them.
                    val sorted = points.sortedBy { it.x }
                    if (stops && sorted.size >= 2) {
                        val samples = monotoneSamples(sorted, lo, hi, histogram.size * 4)
                        val out = FloatArray(histogram.size)
                        histogram.forEachIndexed { k, v ->
                            val xIn = lo + (k + .5f) / histogram.size * w
                            val t = ((xIn - lo) / w * (samples.size - 1)).coerceIn(0f, (samples.size - 1).toFloat())
                            val i0 = t.toInt().coerceAtMost(samples.size - 2)
                            val yOut = samples[i0].y + (samples[i0 + 1].y - samples[i0].y) * (t - i0)
                            val o = ((yOut - lo) / w * out.size).toInt()
                            if (o in out.indices) out[o] += v
                        }
                        val outPeak = out.max().takeIf { it > 0f }
                        if (outPeak != null) {
                            val bh = size.height / out.size
                            val reach = size.width * .16f
                            val sidePath = Path().apply {
                                moveTo(0f, size.height)
                                out.forEachIndexed { k, v ->
                                    val x = (v / outPeak).coerceIn(0f, 1f) * reach
                                    lineTo(x, size.height - k * bh)
                                    lineTo(x, size.height - (k + 1) * bh)
                                }
                                lineTo(0f, 0f)
                                close()
                            }
                            drawPath(sidePath, accent, alpha = .5f)
                        }
                    }
                }
            }
            var g = lo + grid
            while (g < hi - 1e-4f) {
                val f = (g - lo) / w
                drawLine(line.copy(alpha = .1f), Offset(f * size.width, 0f), Offset(f * size.width, size.height), 1f)
                drawLine(line.copy(alpha = .1f), Offset(0f, (1f - f) * size.height), Offset(size.width, (1f - f) * size.height), 1f)
                g += grid
            }
            drawLine(line.copy(alpha = .25f), Offset(0f, size.height), Offset(size.width, 0f), 1.dp.toPx())
            if (stops && 0f in span) {
                val gx = (0f - lo) / w * size.width
                drawLine(accent.copy(alpha = .45f), Offset(gx, 0f), Offset(gx, size.height), 1.dp.toPx(),
                    pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
            }
            clipAt?.takeIf { it < hi }?.let { c ->
                val cx = ((c - lo) / w * size.width).coerceIn(0f, size.width)
                drawRect(accent.copy(alpha = .3f), Offset(cx, 0f), Size(size.width - cx, size.height))
                drawRect(accent.copy(alpha = .6f), Offset(cx, 0f), Size(2.dp.toPx(), size.height))
            }
            val pts = points.sortedBy { it.x }
            if (pts.size >= 2) {
                val path = Path()
                monotoneSamples(pts, lo, hi, 96).forEachIndexed { k, p -> pos(p).let { if (k == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
                drawPath(path, ink, style = Stroke(2.dp.toPx()))
            }
            pts.forEach { p ->
                drawCircle(Color.Black.copy(alpha = .5f), 6.dp.toPx(), pos(p))
                drawCircle(accent, 5.dp.toPx(), pos(p), style = Stroke(2.dp.toPx()))
            }
        }
        }
    }
    if (stops) {
        // The dragged point, exactly (user's mockup, Dec 22).
        val shown = dragged?.let { "in ${signedStops(it.x)} st → out ${signedStops(it.y)} st" } ?: ""
        Text(shown, fontFamily = CaptureMono, fontSize = dpText(11.5f), textAlign = TextAlign.Center, maxLines = 1,
            color = if (classic) ClassicColors.Engraved else Color.White,
            modifier = Modifier.fillMaxWidth().height(18.dp).testTag("x14u_tone_curve_readout"))
    }
}

private fun signedStops(v: Float) = (if (v >= 0f) "+" else "−") + fmt(abs(v), 1)

/**
 * Points along a monotone cubic through [pts] (Fritsch–Carlson; flat beyond the end points), for drawing only — the
 * engine interpolates on its own.
 */
private fun monotoneSamples(pts: List<CurvePoint>, lo: Float, hi: Float, n: Int): List<CurvePoint> {
    val k = pts.size
    val dx = FloatArray(k - 1) { pts[it + 1].x - pts[it].x }
    val sl = FloatArray(k - 1) { if (dx[it] == 0f) 0f else (pts[it + 1].y - pts[it].y) / dx[it] }
    val m = FloatArray(k) { i ->
        when (i) {
            0 -> sl[0]
            k - 1 -> sl[k - 2]
            else -> if (sl[i - 1] * sl[i] <= 0f) 0f else (sl[i - 1] + sl[i]) / 2f
        }
    }
    for (i in 0 until k - 1) {
        if (sl[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; continue }
        val a = m[i] / sl[i]
        val b = m[i + 1] / sl[i]
        val s = a * a + b * b
        if (s > 9f) { val t = 3f / kotlin.math.sqrt(s); m[i] = t * a * sl[i]; m[i + 1] = t * b * sl[i] }
    }
    return (0..n).map { j ->
        val x = lo + (hi - lo) * j / n
        val y = when {
            x <= pts.first().x -> pts.first().y
            x >= pts.last().x -> pts.last().y
            else -> {
                var i = 0
                while (i < k - 2 && x > pts[i + 1].x) i++
                val h = dx[i]
                val t = (x - pts[i].x) / h
                val t2 = t * t
                val t3 = t2 * t
                (2 * t3 - 3 * t2 + 1) * pts[i].y + (t3 - 2 * t2 + t) * h * m[i] + (-2 * t3 + 3 * t2) * pts[i + 1].y + (t3 - t2) * h * m[i + 1]
            }
        }
        CurvePoint(x, y.coerceIn(lo, hi))
    }
}

/**
 * X14U Rextone (Dec 22): the film look editor's SPATIAL section: Local tone and Dehaze of the look in use, the tone
 * editor's own rows under two headings (they run before the film).
 */
@Composable
internal fun ToneSpatialRows(look: LookSettings, onChange: (LookSettings) -> Unit) {
    val latest by rememberUpdatedState(look)
    val change by rememberUpdatedState(onChange)
    val edit: ((LookSettings) -> LookSettings) -> Unit = { f -> change(f(latest)) }
    listOf("Local tone", "Dehaze").forEach { part ->
        val off = if (part == "Dehaze") !look.dehazeOn else !look.localToneOn
        (listOf<ToneRow>(ToneRow.Header(part)) + toneRows(look, ToneSection.Spatial, part, emptyList(), 0, 0, 0)).forEach { r ->
            ToneEditorRow(r, dim = off && r.key != "dehazeOn" && r.key != "localToneOn",
                onSet = { v -> edit { (r as ToneRow.Slider).set(it, v) } },
                onReset = { if (r is ToneRow.Slider) edit { r.set(it, r.default) } },
                onToggle = { edit { (r as ToneRow.Switch).toggle(it) } },
                onOpenList = {})
        }
    }
}

/** Whether the look's SPATIAL settings differ from a new look's (the film editor's section dot). */
internal fun LookSettings.spatialChanged(): Boolean = isTabChanged(LookTab.Spatial)

/**
 * X14U (Dec 22, user's mockup): the finished picture's histogram, black to white, over the curve: a spike in the
 * last bar (accent) and the percentage show pure white in the output.
 */
@Composable
private fun ToneResultStrip(result: FloatArray, clipped: Float, ink: Color, modifier: Modifier = Modifier) {
    val classic = isClassicStyle()
    val accent = CaptureColors.Accent
    val dim = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f)
    Row(modifier.height(30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("RESULT", fontFamily = CaptureMono, fontSize = dpText(10f), color = dim, modifier = Modifier.width(48.dp))
        Canvas(
            Modifier.weight(1f).fillMaxHeight()
                .background(if (classic) ClassicColors.Glass else X14uPanelStyle.Track, RoundedCornerShape(4.dp))
                .semantics { contentDescription = "Finished picture histogram, ${fmt(clipped * 100f, 1)} % at full white" }
                .testTag("x14u_tone_result")
        ) {
            val peak = result.max().takeIf { it > 0f } ?: return@Canvas
            val bw = size.width / result.size
            result.forEachIndexed { k, v ->
                val h = (v / peak).coerceIn(0f, 1f) * (size.height - 4.dp.toPx())
                val last = k == result.size - 1
                drawRect(if (last) accent else ink, Offset(k * bw, size.height - h), Size(bw, h), alpha = if (last) .9f else .35f)
            }
        }
        Text(if (clipped >= .001f) "${fmt(clipped * 100f, 1)}%" else "", fontFamily = CaptureMono, fontSize = dpText(10f),
            color = accent, textAlign = TextAlign.End, modifier = Modifier.width(44.dp))
    }
}

/**
 * X14U (Dec 22, user's mockup): the capture screen's TONE row under Rextone for tone mappers other than RAWR NTRL and
 * AgX (those keep their own rows): the main TONEMAP settings of the look, with short labels. A cell edits the look.
 */
internal data class ToneQuickCell(
    val key: String,
    val label: String,
    val value: String,
    val changed: Boolean,
    /** A choice (or Off / On); null: a slider over [min]..[max]. */
    val options: List<String>? = null,
    val selected: Int = 0,
    val raw: Float = 0f,
    val default: Float = 0f,
    val min: Float = 0f,
    val max: Float = 1f,
    val step: Float = 1f,
    val decimals: Int = 0,
    val unit: String = "",
    val scale: Float = 1f,
    val apply: (LookSettings, Float) -> LookSettings
)

/** TONE: CON (the colour balance's tonal contrast around mid-grey, every tone look), then the mapper's main settings. */
private val QuickTone: Map<LookTonemap, List<Pair<String, String>>> = mapOf(
    LookTonemap.AgX to listOf("agx_contrast" to "CURVE", "agx_shoulderPower" to "SHLDR", "agx_toePower" to "TOE"),
    LookTonemap.Sigmoid to listOf("sigmoidContrast" to "CURVE", "sigmoidSkew" to "SKEW", "sigmoidWhite" to "WHITE"),
    LookTonemap.Filmic to listOf("filmicWhite" to "WHITE", "filmicBlack" to "BLACK", "filmicContrast" to "CURVE"),
    LookTonemap.CustomCurve to listOf("curvePreserve" to "PRESERVE"),
    LookTonemap.ProfileCurve to listOf("profileExposure" to "EXP", "profileShadows" to "SHD"),
    LookTonemap.TechnicalLut to listOf("technicalLut" to "LUT")
)
/** COLOUR: the colour balance's colour and brilliance. */
private val QuickColour = listOf("saturation" to "SAT", "vibrance" to "VIB", "brilliance" to "BRIL", "chroma" to "CHROMA")

/**
 * X14U (Dec 22, user): the capture screen's TONE ([colour] false) or COLOUR row of a tone look under Rextone, at most
 * six cells with LOCAL TONE / DEHAZE (the rest stay in the editor). A cell edits the look.
 */
internal fun toneQuickCells(
    look: LookSettings, luts: List<ToneLut>, colour: Boolean, saved: LookSettings? = null
): List<ToneQuickCell> {
    val balance = toneRows(look, ToneSection.Colour, "Balance", luts, 0, 0, 0)
    val mapper = toneRows(look, ToneSection.Tonemap, null, luts, 0, 0, 0)
    // X14U (Dec 23, user): a lit cell means an unsaved change: compared with the look as saved (the "•" after its
    // name), not with the tone mapper's defaults. No saved look: against the defaults as before.
    val savedRows = saved?.let {
        toneRows(it, ToneSection.Colour, "Balance", luts, 0, 0, 0) + toneRows(it, ToneSection.Tonemap, null, luts, 0, 0, 0)
    }
    fun ToneRow.unsaved(): Boolean = savedRows?.let { rows ->
        rows.firstOrNull { it.key == key && it::class == this::class }?.let { it.valueText() != valueText() } ?: true
    } ?: changed
    val picked: List<Pair<ToneRow, String>> = if (colour) QuickColour.mapNotNull { (k, short) -> balance.firstOrNull { it.key == k }?.let { it to short } }
        else listOfNotNull(balance.firstOrNull { it.key == LookControl.CbContrast.key }?.let { it to "CON" }) +
            QuickTone[look.tonemap].orEmpty().mapNotNull { (k, short) -> mapper.firstOrNull { it.key == k }?.let { it to short } }
    return picked.mapNotNull { (r, short) ->
        when (r) {
            is ToneRow.Slider -> ToneQuickCell(r.key, short, fmt(r.value * r.scale, r.decimals) + if (r.unit.trim() == "%") "%" else "",
                r.unsaved(), raw = r.value, default = r.default, min = r.min, max = r.max, step = r.step, decimals = r.decimals,
                unit = r.unit, scale = r.scale) { l, v -> r.set(l, v) }
            is ToneRow.Choice -> ToneQuickCell(r.key, short, r.options.getOrElse(r.selected) { "–" }.take(8), r.unsaved(),
                options = r.options, selected = r.selected) { l, i -> r.pick(l, i.toInt()) }
            is ToneRow.Switch -> ToneQuickCell(r.key, short, if (r.on) "On" else "Off", r.unsaved(),
                options = listOf("Off", "On"), selected = if (r.on) 1 else 0) { l, i -> if ((i >= .5f) != r.on) r.toggle(l) else l }
            else -> null
        }
    }
}

/** Material's rounded "undo" arrow (24-unit box); mirrored for redo. */
private const val UNDO_ARROW_PATH =
    "M12.5,8c-2.65,0 -5.05,0.99 -6.9,2.6L3.71,8.71C3.08,8.08 2,8.52 2,9.41V15c0,0.55 0.45,1 1,1h5.59c0.89,0 " +
        "1.34,-1.08 0.71,-1.71l-1.91,-1.91c1.39,-1.16 3.16,-1.88 5.12,-1.88c3.16,0 5.89,1.84 7.19,4.5c0.27,0.56 " +
        "0.91,0.84 1.5,0.64c0.71,-0.23 1.07,-1.04 0.75,-1.72C20.23,10.42 16.65,8 12.5,8z"

/** One step of the editor's history: the look after it, the setting changed and its new value. */
private data class ToneStep(val look: LookSettings, val name: String, val value: String)

private fun ToneRow.valueText(): String = when (this) {
    is ToneRow.Slider -> {
        val v = value * scale
        (if (min < 0f && v > 0f) "+" else "") + fmt(v, decimals).replace("-", "−") + unit
    }
    is ToneRow.Switch -> if (on) "On" else "Off"
    is ToneRow.Choice -> options.getOrNull(selected) ?: ""
    is ToneRow.Header -> ""
}

/** What an edit changed, for the History list: the first row whose value differs, else the drawn control. */
private fun stepLabel(
    before: LookSettings, after: LookSettings, section: ToneSection, part: String?, luts: List<ToneLut>,
    wheel: Int, eqMode: Int, eqColour: Int, curveChannel: Int
): Pair<String, String> {
    val rowsBefore = toneRows(before, section, part, luts, wheel, eqMode, eqColour)
    val rowsAfter = toneRows(after, section, part, luts, wheel, eqMode, eqColour)
    rowsAfter.zip(rowsBefore).firstOrNull { (a, b) -> a.key == b.key && a.valueText() != b.valueText() }
        ?.let { (a, _) -> return a.label to a.valueText() }
    return when {
        section == ToneSection.Curves -> "Curves · " + listOf("L", "R", "G", "B").getOrElse(curveChannel) { "L" } to "points"
        section == ToneSection.Tonemap && after.baseCurve != before.baseCurve -> "Custom curve" to "points"
        section == ToneSection.Colour && part == "Wheels" -> "Wheel · " + WheelNames.getOrElse(wheel) { "" } to ""
        section == ToneSection.Colour && part == "Equalizer" ->
            listOf("Hue", "Saturation", "Brightness").getOrElse(eqMode) { "" } + " · " + EqColours.getOrElse(eqColour) { "" } to ""
        else -> section.title.lowercase().replaceFirstChar { it.uppercase() } to ""
    }
}

/**
 * Undo in the editor's header (Lightroom's undo button): a tap takes one step back; a hold, or a tap on its small
 * triangle, opens the menu with undo, redo, Reset (back to the look as the editor opened, itself a step) and History.
 */
@Composable
private fun ToneUndoButton(
    canUndo: Boolean, canRedo: Boolean, canReset: Boolean, steps: Int,
    onUndo: () -> Unit, onRedo: () -> Unit, onReset: () -> Unit, onHistory: () -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    val density = androidx.compose.ui.platform.LocalDensity.current
    var menu by remember { mutableStateOf(false) }
    val ink = if (classic) ClassicColors.KnobText.copy(alpha = .9f) else Color.White.copy(alpha = .85f)
    val size = if (classic) 44.dp else 36.dp
    Box(
        Modifier
            .size(size)
            .then(
                if (classic) Modifier.drawBehind { drawMetalKnob(center, this.size.minDimension / 2f) }
                else Modifier.background(Color.White.copy(alpha = if (menu) .22f else .12f), CircleShape)
            )
            .clip(CircleShape)
            .pointerInput(canUndo) {
                detectTapGestures(
                    onTap = { p ->
                        // The triangle's corner (bottom right quarter) opens the menu; the rest undoes.
                        if (p.x > this.size.width * .62f && p.y > this.size.height * .62f || !canUndo) {
                            haptics.selection(); menu = true
                        } else { haptics.selection(); onUndo() }
                    },
                    onLongPress = { haptics.longPress(); menu = true }
                )
            }
            .semantics { contentDescription = "Undo" }
            .drawWithContent {
                drawContent()
                drawUndoArrow(17.dp.toPx(), redo = false, if (canUndo) ink else ink.copy(alpha = ink.alpha * .35f))
                // The menu triangle, bottom right.
                val t = 4.5.dp.toPx()
                val c = Offset(this.size.width * .78f, this.size.height * .78f)
                drawPath(Path().apply {
                    moveTo(c.x + t / 2f, c.y - t / 2f); lineTo(c.x + t / 2f, c.y + t / 2f); lineTo(c.x - t / 2f, c.y + t / 2f); close()
                }, ink)
            }
    ) {
        if (menu) {
            androidx.compose.ui.window.Popup(
                alignment = Alignment.TopEnd,
                offset = with(density) { androidx.compose.ui.unit.IntOffset(0, (size + 6.dp).roundToPx()) },
                onDismissRequest = { menu = false },
                properties = androidx.compose.ui.window.PopupProperties(focusable = true)
            ) {
                ToneUndoMenu(canUndo, canRedo, canReset, steps, classic,
                    onUndo = onUndo, onRedo = onRedo,
                    onReset = { menu = false; onReset() },
                    onHistory = { menu = false; onHistory() })
            }
        }
    }
}

@Composable
private fun ToneUndoMenu(
    canUndo: Boolean, canRedo: Boolean, canReset: Boolean, steps: Int, classic: Boolean,
    onUndo: () -> Unit, onRedo: () -> Unit, onReset: () -> Unit, onHistory: () -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val ink = if (classic) ClassicColors.Engraved else Color.White
    val dim = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .3f)
    val line = Color.White.copy(alpha = .1f)
    Column(
        Modifier
            .width(176.dp)
            .then(if (classic) Modifier.classicPanel(corner = 10.dp, opaque = true)
                else Modifier.background(Color(0xFF1C1A19), RoundedCornerShape(10.dp)).border(1.dp, line, RoundedCornerShape(10.dp)))
            .padding(vertical = 6.dp)
    ) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(false to canUndo, true to canRedo).forEach { (redo, can) ->
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .then(if (can) Modifier.clickable { haptics.selection(); if (redo) onRedo() else onUndo() } else Modifier)
                        .semantics { contentDescription = if (redo) "Redo" else "Undo" }
                        .drawBehind { drawUndoArrow(20.dp.toPx(), redo, if (can) ink else dim) }
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(line))
        @Composable
        fun item(label: String, enabled: Boolean, trailing: String, onClick: () -> Unit) {
            Row(
                Modifier.fillMaxWidth().height(44.dp)
                    .then(if (enabled) Modifier.clickable { haptics.selection(); onClick() } else Modifier)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(label, fontFamily = X14uFont, fontSize = dpText(14f), color = if (enabled) ink else dim, modifier = Modifier.weight(1f))
                if (trailing.isNotEmpty()) Text(trailing, fontFamily = CaptureMono, fontSize = dpText(11f), color = dim)
            }
        }
        item("Reset", canReset, "", onReset)
        item("History", steps > 0, if (steps > 0) "$steps" else "", onHistory)
    }
}

/** The session's steps, newest first; the current one marked, the undone ones dim. Tap one to go back (or on) to it. */
@Composable
private fun ToneHistoryList(
    steps: List<ToneStep>, at: Int, ink: Color, dim: Color, modifier: Modifier, onClose: () -> Unit, onPick: (Int) -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    Column(modifier.padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("History", fontFamily = X14uFont, fontSize = dpText(14f), color = ink, modifier = Modifier.weight(1f))
            Text("Done", fontFamily = X14uFont, fontSize = dpText(13f), color = accent,
                modifier = Modifier.clickable { haptics.selection(); onClose() }.padding(horizontal = 8.dp, vertical = 8.dp))
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            for (i in steps.indices.reversed()) {
                val step = steps[i]
                val current = i == at
                val ahead = i > at
                Row(
                    Modifier.fillMaxWidth().height(40.dp)
                        .background(if (current) accent.copy(alpha = .16f) else Color.Transparent, RoundedCornerShape(6.dp))
                        .clickable { haptics.selection(); onPick(i) }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("$i", fontFamily = CaptureMono, fontSize = dpText(11f), color = if (current) accent else dim,
                        modifier = Modifier.width(28.dp))
                    Text(step.name, fontFamily = X14uFont, fontSize = dpText(13f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (ahead) dim else ink, modifier = Modifier.weight(1f))
                    if (step.value.isNotEmpty())
                        Text(step.value, fontFamily = CaptureMono, fontSize = dpText(12f), maxLines = 1,
                            color = if (current) accent else if (ahead) dim else ink)
                }
            }
        }
    }
}

/** Material's rounded undo arrow in a [box]-wide square at the centre; mirrored for redo. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawUndoArrow(box: Float, redo: Boolean, color: Color) {
    val arrow = UndoArrow
    translate(center.x - box / 2f, center.y - box / 2f) {
        scale(if (redo) -1f else 1f, 1f, Offset(box / 2f, box / 2f)) {
            scale(box / 24f, box / 24f, Offset.Zero) { drawPath(arrow, color) }
        }
    }
}

private val UndoArrow: Path by lazy { androidx.compose.ui.graphics.vector.PathParser().parsePathString(UNDO_ARROW_PATH).toPath() }
