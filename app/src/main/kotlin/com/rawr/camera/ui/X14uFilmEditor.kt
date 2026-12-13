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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.FilmSimQuickSection
import com.rawr.camera.model.FilmSimQuickState
import com.rawr.camera.model.FilmStripItem
import com.rawr.camera.model.Orientation

/**
 * X14U (Dec 13): the film recipe editor as its own screen part, under a full-width live picture (status bar, top bar
 * and shutter row hidden). Sections down the left (Basics first, then the catalog's nine), the open section's settings
 * as tiles in their groups on the right, the chosen setting's ruler (or choices) along the foot with a reset knob.
 * R / G / B triplets show as one linked tile (⛓ knob unlinks). Lists (stock, paper…) open as tiles in the right column.
 * Drawn from the app's own parts: the panel kit (Minimal) or the smoked-glass panel, engraving and knobs (Classic /
 * Bronze), the ruler (with its window in Classic / Bronze) and the film-card ribbon for stocks.
 */
internal const val FILM_BASICS = "basics"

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
    modifier: Modifier = Modifier
) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val engraved = if (classic) ClassicColors.Engraved else Color.White
    val dimText = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f)
    var sectionKey by remember { mutableStateOf(FILM_BASICS) }
    var chosen by remember { mutableStateOf<String?>(null) }
    // A list setting (stock, paper…) open as tiles in the right column.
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
    val tiles = groups.flatMap { it.second }
    val current = tiles.firstOrNull { it.key == chosen && it.item !is FilmStripItem.Flag }
        ?: tiles.firstOrNull { it.item is FilmStripItem.Numeric }
    val masterOff = { m: String? -> m != null && q.flags[m]?.enabled != true }

    fun pick(t: FilmTile) {
        val item = t.item
        // Every switch (an effect's, UV / IR cut, sublayers, animate…) toggles on its tile; no Off / On choice below.
        if (item is FilmStripItem.Flag) {
            if (item.key !in FilmMasterFlags && masterOff(t.master)) actions.flag(t.master!!, true)
            actions.flag(item.key, q.flags[item.key]?.enabled != true)
            return
        }
        if (masterOff(t.master)) actions.flag(t.master!!, true)
        chosen = t.key
        picking = if (item is FilmStripItem.Discrete) item.key else null
    }

    // Square, edge to edge under the picture (rounded corners showed the picture around them on a curved screen).
    Column(
        modifier
            .then(if (classic) Modifier.classicPanel(corner = 0.dp, opaque = true) else Modifier.background(X14uPanelStyle.Panel.copy(alpha = 1f)))
            // Taps on the panel's background stay here (the controls under it don't get them).
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("x14u_film_editor")
    ) {
        // Header: ✕, the recipe, ✓ (the save sheet names a new one).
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
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().weight(1f)) {
            // Sections: the open one marked by a bar, changed ones in the accent.
            Column(Modifier.width(74.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                val entries = listOf(FILM_BASICS to "BASICS") + q.sections.map { it.key to (FilmEditorSectionNames[it.key] ?: it.label) }
                entries.forEach { (key, name) ->
                    val open = key == sectionKey
                    val changed = if (key == FILM_BASICS) false
                    else q.sections.firstOrNull { it.key == key }?.items?.any { itemChanged(q, it) } == true
                    Text(
                        name, fontFamily = CaptureMono, fontSize = dpText(11.5f), maxLines = 1,
                        color = when {
                            open -> engraved
                            changed -> accent
                            else -> dimText
                        },
                        modifier = Modifier.fillMaxWidth()
                            .drawBehind {
                                if (open) drawRect(accent, Offset.Zero, Size(2.dp.toPx(), size.height))
                            }
                            .clickable {
                                haptics.selection()
                                sectionKey = key
                                chosen = null
                                picking = null
                            }
                            .padding(start = 9.dp, top = 7.dp, bottom = 7.dp)
                            .testTag("x14u_film_editor_section_$key")
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                val pickKey = picking
                val discrete = pickKey?.let { q.discretes[it] }
                if (discrete != null) {
                    FilmEditorOptions(discrete.shortLabel, discrete.options, discrete.selectedIndex, ribbons = pickKey == "Film",
                        onBack = { picking = null }) { actions.discrete(pickKey, it) }
                } else groups.forEach { (name, list) ->
                    if (name != null) Text(name, fontFamily = X14uFont, fontSize = dpText(11f), color = dimText,
                        modifier = Modifier.padding(start = 2.dp, top = 4.dp, bottom = 3.dp))
                    list.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            pair.forEach { t ->
                                FilmEditorTile(t, selected = t.key == current?.key && picking == null,
                                    dim = masterOff(t.master), modifier = Modifier.weight(1f)) { pick(t) }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        // The chosen setting's ruler (or Off / On), with reset and, for a triplet, the link knob.
        Row(Modifier.fillMaxWidth().height(58.dp).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val t = current
            val editor: X14uEditor = when {
                t == null || picking != null -> X14uEditor.Message("")
                t.triplet -> {
                    val base = configEditor(t.keys[0], q, actions)
                    if (base is X14uEditor.Ruler) {
                        val p = q.params.getValue(t.keys[0])
                        val step = if (p.step > 0f) p.step else .01f
                        base.copy(onIndex = { new, _ ->
                            val v = (p.minimum + new * step).coerceIn(p.minimum, p.maximum)
                            val delta = v - p.value
                            actions.set(t.keys[0], v)
                            t.keys.drop(1).forEach { k ->
                                q.params[k]?.let { o -> actions.set(k, (o.value + delta).coerceIn(o.minimum, o.maximum)) }
                            }
                        })
                    } else base
                }
                t.item is FilmStripItem.Discrete -> X14uEditor.Message(t.value)
                else -> configEditor(t.key, q, actions)
            }
            Box(Modifier.weight(1f).fillMaxHeight()) { X14uEditorView(editor, orientation) }
            if (t != null && picking == null && t.item is FilmStripItem.Numeric) {
                Spacer(Modifier.width(6.dp))
                val linkBase = if (t.triplet) t.key.dropLast(1) else tripletOf(q, t.key)
                if (linkBase != null) {
                    val base = linkBase
                    val on = t.triplet
                    X14uTextRoundButton("⛓", on, orientation) {
                        linkOverride[base] = !on
                        chosen = base + "R"
                    }
                    Spacer(Modifier.width(6.dp))
                }
                X14uTextRoundButton("↺", false, orientation) { t.keys.forEach { actions.reset(it) } }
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
private fun FilmCompareKnob(onCompare: (Boolean) -> Unit) {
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
        Text(if (held) "A" else "A|B", fontFamily = X14uFont, fontSize = dpText(if (held) 12f else 9.5f), maxLines = 1,
            color = when {
                held -> CaptureColors.Accent
                classic -> ClassicColors.KnobText.copy(alpha = .9f)
                else -> Color.White.copy(alpha = .85f)
            })
    }
}

@Composable
private fun FilmEditorTile(t: FilmTile, selected: Boolean, dim: Boolean, modifier: Modifier, onTap: () -> Unit) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .alpha(if (dim) .45f else 1f)
            .clip(shape)
            .background(if (classic) ClassicColors.Glass else X14uPanelStyle.Track)
            .border(1.dp, if (selected) accent else Color.White.copy(alpha = .12f), shape)
            .clickable { haptics.selection(); onTap() }
            .padding(horizontal = 6.dp, vertical = 5.dp)
            .testTag("x14u_film_tile_${t.key}"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(t.label, fontFamily = X14uFont, fontSize = dpText(11f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .6f))
        Text(t.value, fontFamily = CaptureMono, fontSize = dpText(12.5f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when {
                t.changed -> accent
                classic -> ClassicColors.Engraved
                else -> Color.White
            })
    }
}

/** A list setting's choices as tiles (stocks with their family's ribbon, as on the recipe cards). */
@Composable
private fun FilmEditorOptions(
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
