package com.rawr.camera.ui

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.rawr.camera.model.FilmSimQuickSection
import com.rawr.camera.model.FilmSimQuickState
import com.rawr.camera.model.FilmStripItem
import com.rawr.camera.model.Orientation

/**
 * X14U (Dec 13): the film recipe editor as its own screen part, under a full-width live picture (status bar, top bar
 * and shutter row hidden). Dec 21 (user's mockup, Rawr-style rows): the sections as a row under the header (Basics
 * first, then the catalog's nine), the open section's parts (subsections) as a second row, then one row per setting
 * with its own slider (relative drag, fine-drag away from the row, double tap resets). R / G / B triplets show as one
 * linked row (⛓ unlinks). Lists (stock, paper…) open as tiles in place of the rows. Drawn from the app's own parts: the
 * panel kit (Minimal) or the smoked-glass panel, engraving and knobs (Classic / Bronze), the film-card ribbon for stocks.
 */
internal const val FILM_BASICS = "basics"
/** X14U Rextone (Dec 22): a film look's SPATIAL section (Local tone, Dehaze). */
internal const val FILM_SPATIAL = "spatial"

/** Basics: the settings most recipes change, gathered from their sections. */
private val FilmBasicKeys = listOf(
    "Film", "FilmFormat", "FilmExposureEv", "FilmPushPullStops", "Paper", "PrintExposureEv",
    "FilterYShift", "FilterMShift", "GrainAmount", "HalationAmount", "CameraDiffusionStrength"
)

private val FilmEditorSectionNames = mapOf(
    "film" to "FILM", "dir" to "DIR", "print" to "PRINT", "filters" to "FILTERS", "diffusion" to "DIFFUS.",
    "grain" to "GRAIN", "halation" to "HALAT.", "scanner" to "SCAN", "output" to "OUTPUT"
)

/** One tile: a setting, or a linked R / G / B triplet ([keys] holds all three, R first). */
private data class FilmTile(
    val item: FilmStripItem,
    val keys: List<String>,
    val master: String?,
    val label: String,
    val value: String,
    val changed: Boolean,
    val triplet: Boolean
) {
    val key: String get() = keys.first()
}

private fun numericChanged(q: FilmSimQuickState, key: String) = q.params[key]?.isDefault == false

private fun itemChanged(q: FilmSimQuickState, item: FilmStripItem): Boolean = when (item) {
    is FilmStripItem.Numeric -> numericChanged(q, item.key)
    is FilmStripItem.Flag -> item.key in FilmMasterFlags && q.flags[item.key]?.enabled == true
    is FilmStripItem.Discrete -> false
}

/** Base key of an R / G / B triplet ("GrainParticleScaleR" → "GrainParticleScale"); printer lights have their own gang. */
private fun tripletBase(q: FilmSimQuickState, items: List<Pair<FilmStripItem, String?>>, i: Int): String? {
    val k = (items[i].first as? FilmStripItem.Numeric)?.key ?: return null
    if (!k.endsWith("R") || k.startsWith("PrinterLights")) return null
    val base = k.dropLast(1)
    val g = (items.getOrNull(i + 1)?.first as? FilmStripItem.Numeric)?.key
    val b = (items.getOrNull(i + 2)?.first as? FilmStripItem.Numeric)?.key
    return base.takeIf { g == base + "G" && b == base + "B" && q.params[base + "G"] != null && q.params[base + "B"] != null }
}

private fun tilesFor(
    q: FilmSimQuickState,
    items: List<Pair<FilmStripItem, String?>>,
    section: FilmSimQuickSection,
    linked: (String, Boolean) -> Boolean
): List<FilmTile> {
    val out = mutableListOf<FilmTile>()
    var i = 0
    while (i < items.size) {
        val (item, master) = items[i]
        val base = tripletBase(q, items, i)
        if (base != null) {
            val keys = listOf(base + "R", base + "G", base + "B")
            val values = keys.map { q.params[it]!!.value }
            val equal = values.all { kotlin.math.abs(it - values[0]) < 1e-4f }
            if (linked(base, equal)) {
                val label = filmItemLabel(q, item, section).trim().removeSuffix(" r").removeSuffix(" R").removeSuffix("r").trim()
                out += FilmTile(item, keys, master, "$label RGB",
                    (q.params[keys[0]]?.displayValue ?: "—") + if (equal) " ⛓" else " ≠",
                    keys.any { numericChanged(q, it) }, triplet = true)
                i += 3
                continue
            }
        }
        out += FilmTile(item, listOf(item.itemKey()), master, filmItemLabel(q, item, section),
            filmItemValue(q, item) ?: "—", itemChanged(q, item), triplet = false)
        i++
    }
    return out
}

@Composable
internal fun X14uFilmEditorPanel(
    q: FilmSimQuickState,
    actions: ConfigActions,
    /** "F7" for a new recipe, the edited recipe's own number otherwise. */
    label: String,
    title: String,
    orientation: Orientation,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    /** Hold to compare: true while the before settings should show. */
    onCompare: (Boolean) -> Unit = {},
    /**
     * X14U Rextone (Dec 22): a film look's SPATIAL section (Local tone, Dehaze), drawn by the caller; null for a
     * recipe. [spatialChanged] puts its dot.
     */
    spatial: (@Composable () -> Unit)? = null,
    spatialChanged: Boolean = false,
    modifier: Modifier = Modifier
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val engraved = if (classic) ClassicColors.Engraved else Color.White
    val dimText = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f)
    var sectionKey by remember { mutableStateOf(FILM_BASICS) }
    // The open part of the section (its subsections), when it has more than one.
    var partIndex by remember { mutableStateOf(0) }
    // A list setting (stock, paper…) open as rows in place of the settings.
    var picking by remember { mutableStateOf<String?>(null) }
    // Triplets the user linked (true) or unlinked (false); otherwise linked while the three are equal.
    val linkOverride = remember { mutableStateMapOf<String, Boolean>() }
    val linked: (String, Boolean) -> Boolean = { base, equal -> linkOverride[base] ?: equal }

    val allItems = q.sections.flatMap { s -> filmSectionItems(s).map { Triple(it.first, it.second, s) } }
    val groups: List<Pair<String?, List<FilmTile>>> = if (sectionKey == FILM_BASICS) {
        val picked = FilmBasicKeys.mapNotNull { k -> allItems.firstOrNull { it.first.itemKey() == k } }
        listOf(null to picked.flatMap { (item, master, s) ->
            tilesFor(q, listOf(item to master), s, linked).map { t ->
                // Out of their section, "Amount" / "Strength" say whose: Grain amount, Halation amount, Diffusion strength.
                if (t.label.lowercase() in setOf("amount", "strength"))
                    t.copy(label = s.label.lowercase().replaceFirstChar { it.uppercase() } + " " + t.label.lowercase())
                else t
            }
        })
    } else {
        val section = q.sections.firstOrNull { it.key == sectionKey }
        if (section == null) emptyList() else {
            val withMasters = filmSectionItems(section)
            var at = 0
            section.subsections.map { sub ->
                val slice = withMasters.subList(at, at + sub.items.size)
                at += sub.items.size
                sub.label.lowercase().replaceFirstChar { it.uppercase() } to tilesFor(q, slice, section, linked)
            }
        }
    }
    val spatialOpen = spatial != null && sectionKey == FILM_SPATIAL
    val showParts = groups.size > 1 && !spatialOpen
    val part = partIndex.coerceIn(0, (groups.size - 1).coerceAtLeast(0))
    val rows = if (showParts) groups[part].second else groups.flatMap { it.second }
    val masterOff = { m: String? -> m != null && q.flags[m]?.enabled != true }
    // Touching a setting whose effect is off turns the effect on (as tapping its tile did).
    val wake: (FilmTile) -> Unit = { t -> if (t.item !is FilmStripItem.Flag || t.item.key !in FilmMasterFlags) {
        if (masterOff(t.master)) actions.flag(t.master!!, true)
    } }

    // Square, edge to edge under the picture (rounded corners showed the picture around them on a curved screen).
    // X14U (Dec 21, user's mockup): header, then the sections as a row, then the open section's parts, then one row
    // per setting with its own slider (the thumb works lowest; the old ruler and the left column are gone).
    Column(
        modifier
            .then(if (classic) Modifier.classicPanel(corner = 0.dp, opaque = true) else Modifier.background(X14uPanelStyle.Panel.copy(alpha = 1f)))
            // Taps on the panel's background stay here (the controls under it don't get them).
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("x14u_film_editor")
    ) {
        // Header: ✕, the recipe, before / after, ✓ (the save sheet names a new one).
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            X14uTextRoundButton("✕", false, orientation, onCancel)
            Row(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontFamily = CaptureMono, fontSize = dpText(14f), color = accent)
                Spacer(Modifier.width(8.dp))
                Text(title, fontFamily = X14uFont, fontSize = dpText(14f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (classic) ClassicColors.Copper else Color.White)
            }
            FilmCompareKnob(onCompare)
            Spacer(Modifier.width(8.dp))
            X14uTextRoundButton("✓", true, orientation, onSave)
        }
        // Sections: the open one underlined, a dot after those with changes.
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val entries = listOf(FILM_BASICS to "BASICS") + q.sections.map { it.key to (FilmEditorSectionNames[it.key] ?: it.label) } +
                (if (spatial != null) listOf(FILM_SPATIAL to "SPATIAL") else emptyList())
            entries.forEach { (key, name) ->
                val open = key == sectionKey
                val changed = if (key == FILM_SPATIAL) spatialChanged
                    else key != FILM_BASICS && q.sections.firstOrNull { it.key == key }?.items?.any { itemChanged(q, it) } == true
                Row(
                    Modifier
                        .clickable {
                            haptics.selection()
                            sectionKey = key
                            partIndex = 0
                            picking = null
                        }
                        .drawBehind {
                            if (open) drawRect(accent, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx()))
                        }
                        .padding(horizontal = 9.dp, vertical = 9.dp)
                        .testTag("x14u_film_editor_section_$key"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(name, fontFamily = CaptureMono, fontSize = dpText(11.5f), maxLines = 1,
                        color = if (open) engraved else dimText)
                    if (changed) {
                        Spacer(Modifier.width(4.dp))
                        Box(Modifier.size(5.dp).background(accent, CircleShape))
                    }
                }
            }
        }
        // The open section's parts (its subsections), when there is more than one.
        if (showParts && picking == null) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                groups.forEachIndexed { i, (name, _) ->
                    Text(name ?: "", fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1,
                        color = if (i == part) accent else dimText,
                        modifier = Modifier
                            .clickable { haptics.selection(); partIndex = i }
                            .padding(horizontal = 9.dp, vertical = 7.dp)
                            .testTag("x14u_film_editor_part_$i"))
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 2.dp).height(1.dp).background(Color.White.copy(alpha = .1f)))
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
            val pickKey = picking
            val discrete = pickKey?.let { q.discretes[it] }
            if (spatialOpen) {
                spatial?.invoke()
            } else if (discrete != null) {
                FilmEditorOptions(discrete.shortLabel, discrete.options, discrete.selectedIndex, ribbons = pickKey == "Film",
                    onBack = { picking = null }) { actions.discrete(pickKey, it) }
            } else rows.forEach { t ->
                val linkBase = if (t.triplet) t.key.dropLast(1) else tripletOf(q, t.key)?.takeIf { t.key.endsWith("R") }
                FilmEditorRow(
                    t = t,
                    q = q,
                    dim = masterOff(t.master),
                    linkBase = linkBase,
                    onTouch = { wake(t) },
                    onSet = { v ->
                        val p = q.params[t.keys[0]] ?: return@FilmEditorRow
                        val delta = v - p.value
                        actions.set(t.keys[0], v)
                        // A linked triplet moves its three together.
                        if (t.triplet) t.keys.drop(1).forEach { k ->
                            q.params[k]?.let { o -> actions.set(k, (o.value + delta).coerceIn(o.minimum, o.maximum)) }
                        }
                    },
                    onReset = { t.keys.forEach { actions.reset(it) } },
                    onToggle = {
                        val item = t.item as FilmStripItem.Flag
                        if (item.key !in FilmMasterFlags && masterOff(t.master)) actions.flag(t.master!!, true)
                        actions.flag(item.key, q.flags[item.key]?.enabled != true)
                    },
                    onOpenList = {
                        wake(t)
                        picking = t.key
                    },
                    onLink = { base -> linkOverride[base] = !t.triplet }
                )
            }
        }
    }
}

/**
 * One setting as a row (Dec 21): its name, its own slider and value. Drag the slider (it moves from where it is, so a
 * stray touch doesn't jump it); move the finger away from the row while dragging for 1/4, further for 1/16 of the speed.
 * Double tap the row resets. Switches toggle on their row; lists open with ›.
 */
@Composable
private fun FilmEditorRow(
    t: FilmTile,
    q: FilmSimQuickState,
    dim: Boolean,
    linkBase: String?,
    onTouch: () -> Unit,
    onSet: (Float) -> Unit,
    onReset: () -> Unit,
    onToggle: () -> Unit,
    onOpenList: () -> Unit,
    onLink: (String) -> Unit
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val labelColor = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .7f)
    val valueColor = when {
        t.changed -> accent
        classic -> ClassicColors.Engraved
        else -> Color.White
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .alpha(if (dim) .45f else 1f)
            .pointerInput(t.key) {
                detectTapGestures(
                    onDoubleTap = { if (t.item is FilmStripItem.Numeric) { haptics.selection(); onReset() } },
                    onTap = {
                        when (t.item) {
                            is FilmStripItem.Flag -> { haptics.selection(); onToggle() }
                            is FilmStripItem.Discrete -> { haptics.selection(); onOpenList() }
                            is FilmStripItem.Numeric -> Unit
                        }
                    }
                )
            }
            .padding(horizontal = 2.dp)
            .testTag("x14u_film_row_${t.key}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(t.label, fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = labelColor, modifier = Modifier.width(96.dp))
        when (t.item) {
            is FilmStripItem.Numeric -> {
                val p = q.params[t.keys[0]]
                if (p != null) FilmRowSlider(p, onTouch, onSet, Modifier.weight(1f).fillMaxHeight())
                else Spacer(Modifier.weight(1f))
                Text(t.value, fontFamily = CaptureMono, fontSize = dpText(12f), maxLines = 1, textAlign = TextAlign.End,
                    color = valueColor, modifier = Modifier.width(60.dp))
                if (linkBase != null) {
                    // ⛓: linked R / G / B move together; tap to set each on its own (or link them again).
                    Text("⛓", fontSize = dpText(13f), color = if (t.triplet) accent else labelColor,
                        modifier = Modifier.clickable { haptics.selection(); onLink(linkBase) }
                            .padding(start = 6.dp, end = 2.dp, top = 8.dp, bottom = 8.dp))
                }
            }
            is FilmStripItem.Flag -> {
                Spacer(Modifier.weight(1f))
                val on = q.flags[t.key]?.enabled == true
                Text(if (on) "On" else "Off", fontFamily = X14uFont, fontSize = dpText(12f),
                    color = if (on) accent else labelColor,
                    modifier = Modifier
                        .background(if (on) accent.copy(alpha = .18f) else Color.White.copy(alpha = .08f), RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 4.dp))
            }
            is FilmStripItem.Discrete -> {
                Text(t.value, fontFamily = X14uFont, fontSize = dpText(12.5f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = valueColor, modifier = Modifier.weight(1f))
                Text("›", fontSize = dpText(16f), color = labelColor, modifier = Modifier.padding(horizontal = 6.dp))
            }
        }
    }
}

/**
 * The row's slider: a thin track, the default as a tick, a round thumb; relative drag with fine-drag. While dragging,
 * a teardrop above the thumb shows the value (the finger hides the one on the right; user, Dec 22).
 */
@Composable
internal fun FilmRowSlider(
    p: com.rawr.camera.model.FilmSimQuickParam,
    onTouch: () -> Unit,
    onSet: (Float) -> Unit,
    modifier: Modifier
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val latest by androidx.compose.runtime.rememberUpdatedState(p)
    val set by androidx.compose.runtime.rememberUpdatedState(onSet)
    val touch by androidx.compose.runtime.rememberUpdatedState(onTouch)
    val range = (p.maximum - p.minimum).coerceAtLeast(1e-6f)
    val step = if (p.step > 0f) p.step else range / 200f
    val track = if (classic) ClassicColors.EngravedDim.copy(alpha = .5f) else Color.White.copy(alpha = .18f)
    val thumb = if (p.isDefault) (if (classic) ClassicColors.Engraved else Color.White) else accent
    var dragging by remember { mutableStateOf(false) }
    val bubble by androidx.compose.animation.core.animateFloatAsState(
        if (dragging) 1f else 0f,
        androidx.compose.animation.core.tween(if (dragging) 90 else 220, delayMillis = if (dragging) 0 else 500),
        label = "slider_bubble"
    )
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val bubbleStyle = androidx.compose.ui.text.TextStyle(fontFamily = CaptureMono, fontSize = dpText(15f), color = Color.White)
    androidx.compose.foundation.Canvas(
        modifier
            .pointerInput(p.key) {
                var value = 0f
                var lastStep = 0
                detectHorizontalDragGestures(
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onDragStart = {
                        dragging = true
                        touch()
                        value = latest.value
                        lastStep = ((value - latest.minimum) / step).roundToInt()
                    }
                ) { change, dx ->
                    change.consume()
                    val inset = 7.dp.toPx()
                    val width = (size.width - inset * 2).coerceAtLeast(1f)
                    // Fine-drag: the further the finger is from the row, the slower the value moves.
                    val away = kotlin.math.abs(change.position.y - size.height / 2f)
                    val speed = when {
                        away < 48.dp.toPx() -> 1f
                        away < 120.dp.toPx() -> .25f
                        else -> 1f / 16f
                    }
                    value = (value + dx / width * range * speed).coerceIn(latest.minimum, latest.maximum)
                    val idx = ((value - latest.minimum) / step).roundToInt()
                    if (idx != lastStep) {
                        lastStep = idx
                        haptics.sliderTick()
                        set((latest.minimum + idx * step).coerceIn(latest.minimum, latest.maximum))
                    }
                }
            }
            .semantics { contentDescription = "${p.shortLabel} ${p.displayValue}" }
    ) {
        val inset = 7.dp.toPx()
        val y = size.height / 2f
        val width = size.width - inset * 2
        val fraction = ((p.value - p.minimum) / range).coerceIn(0f, 1f)
        val x = inset + fraction * width
        drawLine(track, Offset(inset, y), Offset(size.width - inset, y), 3.dp.toPx(),
            androidx.compose.ui.graphics.StrokeCap.Round)
        val dx = inset + ((p.defaultValue - p.minimum) / range).coerceIn(0f, 1f) * width
        drawLine(track, Offset(dx, y - 6.dp.toPx()), Offset(dx, y + 6.dp.toPx()), 1.5.dp.toPx())
        if (!p.isDefault) drawLine(accent.copy(alpha = .6f), Offset(dx, y), Offset(x, y), 3.dp.toPx(),
            androidx.compose.ui.graphics.StrokeCap.Round)
        drawCircle(thumb, 7.dp.toPx(), Offset(x, y))
        if (bubble > 0f) {
            // A teardrop (circle with its point down at the thumb), drawn over the row above.
            val r = 23.dp.toPx()
            val tipY = y - 10.dp.toPx()
            val cy = tipY - r * 1.41421356f
            val c45 = r * .70710678f
            val drop = androidx.compose.ui.graphics.Path().apply {
                moveTo(x, tipY)
                lineTo(x - c45, cy + c45)
                arcTo(androidx.compose.ui.geometry.Rect(Offset(x, cy), r), 135f, 270f, false)
                close()
            }
            drawPath(drop, accent, alpha = bubble)
            val label = measurer.measure(p.displayValue, bubbleStyle, maxLines = 1)
            // Long values ("−0.25 EV") shrink to fit the drop.
            val shrink = ((r * 1.7f) / label.size.width.coerceAtLeast(1).toFloat()).coerceAtMost(1f)
            scale(shrink, Offset(x, cy)) {
                drawText(label, topLeft = Offset(x - label.size.width / 2f, cy - label.size.height / 2f), alpha = bubble)
            }
        }
    }
}

/** For a single R / G / B key of a triplet: its base (the ⛓ knob links it again); printer lights have their own gang. */
private fun tripletOf(q: FilmSimQuickState, key: String): String? {
    if (key.length < 2 || key.last() !in "RGB" || key.startsWith("PrinterLights")) return null
    val base = key.dropLast(1)
    return base.takeIf { listOf("R", "G", "B").all { q.params[base + it] != null } }
}

/**
 * Hold to compare (the picture itself can't: a long press there is the AE / AF point): the settings from before the
 * editor opened show while held.
 */
@Composable
internal fun FilmCompareKnob(onCompare: (Boolean) -> Unit) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    var held by remember { mutableStateOf(false) }
    Box(
        Modifier
            .size(if (classic) 44.dp else 36.dp)
            .then(
                if (classic) Modifier.drawBehind { drawMetalKnob(center, size.minDimension / 2f, pressed = held) }
                else Modifier.background(if (held) CaptureColors.Accent.copy(alpha = .22f) else Color.White.copy(alpha = .12f), CircleShape)
            )
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    haptics.selection()
                    held = true
                    onCompare(true)
                    try { tryAwaitRelease() } finally {
                        held = false
                        onCompare(false)
                    }
                })
            }
            .semantics { contentDescription = "Hold to see the recipe before your changes" }
            .testTag("x14u_film_compare"),
        contentAlignment = Alignment.Center
    ) {
        // Before / after (Dec 21, user): a square, one half filled.
        val ink = when {
            held -> CaptureColors.Accent
            classic -> ClassicColors.KnobText.copy(alpha = .9f)
            else -> Color.White.copy(alpha = .85f)
        }
        androidx.compose.foundation.Canvas(Modifier.size(16.dp)) {
            val stroke = 1.5.dp.toPx()
            val r = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
            drawRoundRect(ink, topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(size.width - stroke, size.height - stroke), cornerRadius = r,
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
            drawRect(ink, topLeft = Offset(stroke, stroke), size = Size(size.width / 2 - stroke, size.height - stroke * 2))
        }
    }
}

/** A list setting's choices as tiles (stocks with their family's ribbon, as on the recipe cards). */
@Composable
internal fun FilmEditorOptions(
    title: String,
    options: List<String>,
    selected: Int,
    ribbons: Boolean,
    onBack: () -> Unit,
    onPick: (Int) -> Unit
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val dimText = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f)
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("‹ ${title.lowercase().replaceFirstChar { it.uppercase() }}", fontFamily = X14uFont, fontSize = dpText(12.5f),
            color = if (classic) ClassicColors.Engraved else Color.White,
            modifier = Modifier.clickable { haptics.selection(); onBack() }.padding(vertical = 6.dp, horizontal = 2.dp))
    }
    options.indices.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            pair.forEach { i ->
                val on = i == selected
                val shape = RoundedCornerShape(10.dp)
                Box(
                    Modifier.weight(1f).height(40.dp).clip(shape)
                        .background(if (classic) ClassicColors.Glass else X14uPanelStyle.Track)
                        .then(if (ribbons) Modifier.cardRibbon(filmRibbonColor(options[i]).copy(alpha = if (classic) .75f else 1f)) else Modifier)
                        .border(1.dp, if (on) accent else Color.White.copy(alpha = .12f), shape)
                        .clickable { haptics.selection(); onPick(i) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(options[i], fontFamily = X14uFont, fontSize = dpText(12f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        color = if (on) accent else if (classic) ClassicColors.Engraved else Color.White,
                        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = if (ribbons) CARD_RIBBON else 0.dp))
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    if (options.isEmpty()) Text("—", color = dimText)
}
