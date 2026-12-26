package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.rawr.camera.settings.model.FilmPreset
import com.rawr.camera.settings.model.FilmStocks

/**
 * X14U (Nov 26): film recipes as a strip of cards, like the presets: the FILM plate next to the preset plate opens it
 * (photo with film on). A card holds its number and name only; ··· opens what it holds (film, print, exposure, format)
 * and its actions. Factory and saved recipes share one order (long-press a card and drag). Picking or changing a
 * recipe doesn't mark the P preset changed (film is optional in a preset).
 */
data class FilmRecipeItem(
    val id: String,
    /** "F1", "F2"… by position. */
    val label: String,
    val name: String,
    /** Saved by the user (factory recipes can't be renamed, updated or deleted). */
    val user: Boolean,
    val film: String,
    val print: String,
    val exposure: String,
    val format: String,
    /** X14U (Dec 13): grain, halation and diffusion in short ("Grain 0.4 · Hal. off · Diff. off"). */
    val effects: String = "",
    /**
     * X14U Rextone (Dec 22): a tone look's card on the look strip: a neutral ribbon, [film] holds its tone mapper and
     * [format] "tone", and a small tone curve where film cards have sprockets.
     */
    val tone: Boolean = false
)

data class FilmRecipesUi(
    val items: List<FilmRecipeItem> = emptyList(),
    val activeId: String? = null,
    /** X14U (Dec 21): ids hidden from the strip (the show / hide mode lists them dimmed). */
    val hidden: Set<String> = emptySet(),
    /** The live film settings differ from the active recipe. */
    val modified: Boolean = false
) {
    val active: FilmRecipeItem? get() = items.firstOrNull { it.id == activeId }
    /** X14U (Dec 21): the recipes the strip, the grip and the FILM tab show (hidden ones left out; the active one stays). */
    val visible: List<FilmRecipeItem> get() = items.filter { it.id !in hidden || it.id == activeId }
}

interface FilmRecipeActions {
    fun apply(id: String) {}
    /** The live film settings as a new recipe (it becomes the active one). */
    fun save(name: String) {}
    /** A copy of recipe [id] (its own settings) as a new saved recipe. */
    fun duplicate(id: String) {}
    /** The live film settings into saved recipe [id]. */
    fun update(id: String) {}
    /** The active recipe's own settings back. */
    fun revert() {}
    fun rename(id: String, name: String) {}
    fun delete(id: String) {}
    fun move(from: Int, to: Int) {}
    /** X14U (Dec 21): recipe [id] hidden from the strip, the grip and the FILM tab, or shown again. */
    fun setHidden(id: String, hidden: Boolean) {}
    /** The recipe editor opens: remember the live film settings (Cancel puts them back); [id] = edit that recipe. */
    fun beginEdit(id: String?) {}
    /** Editor cancelled: the film settings from before it opened. */
    fun cancelEdit() {}
    /** Editor saved: forget what was remembered. */
    fun finishEdit() {}
    /** X14U (Dec 13): while held, the film settings from before the editor opened show (released: the edit again). */
    fun peekBefore(on: Boolean) {}

    companion object {
        val None = object : FilmRecipeActions {}
    }
}

/** Cards for [presets] (already in strip order). */
fun filmRecipeItems(presets: List<FilmPreset>, isUser: (String) -> Boolean): List<FilmRecipeItem> =
    presets.mapIndexed { i, p ->
        val look = p.look
        val reversal = look.film in FilmStocks.positiveFilmIndices
        val ev = listOf(look.filmExposureEv, look.printExposureEv).let { (f, pr) ->
            listOfNotNull(
                f.takeIf { kotlin.math.abs(it) >= 0.005f }?.let { "film ${signedEv(it)}" },
                pr.takeIf { kotlin.math.abs(it) >= 0.005f }?.let { "print ${signedEv(it)}" }
            ).joinToString(" · ").ifEmpty { "0 EV" }
        }
        FilmRecipeItem(
            id = p.id,
            label = "F${i + 1}",
            name = p.name,
            user = isUser(p.id),
            film = FilmStocks.films.getOrElse(look.film) { "?" },
            print = when {
                reversal -> "Slide (no print)"
                look.process != 0 -> FilmStocks.processes.getOrElse(look.process) { "?" }
                else -> FilmStocks.papers.getOrElse(look.paper) { "?" }
            },
            exposure = ev + look.filmPushPullStops.takeIf { kotlin.math.abs(it) >= 0.05f }
                ?.let { " · push ${if (it > 0) "+" else ""}${kotlin.math.round(it * 10) / 10f}" }.orEmpty(),
            format = FilmStocks.filmFormats.getOrElse(look.filmFormat) { "?" },
            effects = listOf(
                if (look.grainEnabled) "Grain ${kotlin.math.round(look.grainAmount * 100) / 100f}" else "Grain off",
                if (look.halationEnabled) "Hal. on" else "Hal. off",
                if (look.cameraDiffusionEnabled || look.printDiffusionEnabled) "Diff. on" else "Diff. off"
            ).joinToString(" · ")
        )
    }

private fun signedEv(v: Float): String {
    val r = kotlin.math.round(v * 10) / 10f
    return (if (r >= 0) "+" else "") + r + " EV"
}

private val FilmMono = FontFamily.Monospace

/** The strip: header ("Film recipes", or "F2 changed · Update · Revert" and "+") over the cards. */
@Composable
internal fun X14uFilmRecipeStrip(
    recipes: FilmRecipesUi,
    enabled: Boolean,
    onApply: (FilmRecipeItem) -> Unit,
    onDetails: (FilmRecipeItem) -> Unit,
    onSaveNew: () -> Unit,
    onUpdate: () -> Unit,
    onRevert: () -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    /** X14U (Nov 29): film on or off; with [onOff], an OFF card leads the strip (the FILM plate is the only film control). */
    filmOn: Boolean = true,
    onOff: (() -> Unit)? = null,
    /** X14U Rextone (Dec 22): the header's name ("Looks" on the look strip). */
    title: String = "Film recipes",
    /** X14U (Dec 13): the recipe whose details show (its card widens; the title row holds its actions). */
    details: String? = null,
    onCloseDetails: () -> Unit = {},
    onEdit: (FilmRecipeItem) -> Unit = {},
    onRename: (FilmRecipeItem, String) -> Unit = { _, _ -> },
    onDuplicate: (FilmRecipeItem) -> Unit = {},
    onDelete: (FilmRecipeItem) -> Unit = {},
    /**
     * X14U (Dec 21, user): show / hide. [hiddenCount] shows in the header ("19 hidden"); tapping the header turns on
     * the show / hide mode, where [recipes] holds every recipe, the hidden ones dimmed, and a tap shows or hides one.
     */
    hiddenCount: Int = 0,
    hideMode: Boolean = false,
    onHideMode: (Boolean) -> Unit = {},
    onToggleHidden: (FilmRecipeItem) -> Unit = {},
    onHide: (FilmRecipeItem) -> Unit = {}
) {
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val cardWidth = 104.dp
    val hideNow by rememberUpdatedState(hideMode)
    val toggleHiddenNow by rememberUpdatedState(onToggleHidden)
    val cardFill = if (isClassicStyle()) Color(0xEB0A0A0A) else X14uPanelStyle.Track
    val gap = 7.dp
    val stepPx = with(LocalDensity.current) { (cardWidth + gap).toPx() }
    val marginPx = with(LocalDensity.current) { 10.dp.toPx() }
    val order = remember(recipes.items.map { it.id }) { recipes.items.map { it.id }.toMutableStateList() }
    val reorderScope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val reorder = remember(stepPx, scroll) { RowReorder<String>(stepPx, reorderScope, minIndex = 0, scroll = scroll, marginPx = marginPx) }
    val dragId = reorder.dragging
    val items by rememberUpdatedState(recipes.items)
    val activeNow by rememberUpdatedState(recipes.activeId)
    val applyNow by rememberUpdatedState(onApply)
    val detailsNow by rememberUpdatedState(onDetails)
    val openNow by rememberUpdatedState(details)
    val closeDetailsNow by rememberUpdatedState(onCloseDetails)
    val moveNow by rememberUpdatedState(onMove)
    val engraved = if (isClassicStyle()) ClassicColors.Engraved else Color.White
    Column(Modifier.fillMaxSize().testTag("x14u_film_strip")) {
        val active = recipes.active
        val filmOnNow by rememberUpdatedState(filmOn)
        val shown = recipes.items.firstOrNull { it.id == details }
        if (shown != null && !hideMode) FilmDetailsBar(shown, enabled, engraved, onCloseDetails, onEdit, onRename, onDuplicate, onDelete, onHide)
        else if (hideMode) Box(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp).testTag("x14u_film_hide_mode")) {
            Text("Show / hide", fontFamily = X14uFont, fontSize = dpText(15f), color = engraved,
                modifier = Modifier.align(Alignment.Center))
            Text("Done", fontFamily = X14uFont, fontSize = dpText(13.5f), color = accent,
                modifier = Modifier.align(Alignment.CenterEnd)
                    .clickable { haptics.selection(); onHideMode(false) }
                    .padding(horizontal = 6.dp, vertical = 8.dp)
                    .testTag("x14u_film_hide_done"))
        }
        else Box(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp)) {
            if (filmOn && recipes.modified && active != null) {
                Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                    Text("${active.label} changed", fontFamily = X14uFont, fontSize = dpText(13f), color = engraved.copy(alpha = .75f))
                    Spacer(Modifier.width(14.dp))
                    // A factory recipe can't be updated: its changes go to a new one (+).
                    if (active.user) {
                        Text("Update", fontFamily = X14uFont, fontSize = dpText(13.5f), color = accent,
                            modifier = Modifier.clickable(enabled = enabled) { haptics.selection(); onUpdate() }.padding(horizontal = 4.dp, vertical = 6.dp))
                        Text(" · ", fontFamily = X14uFont, fontSize = dpText(13f), color = Color.White.copy(alpha = .4f))
                    }
                    Text("Revert", fontFamily = X14uFont, fontSize = dpText(13.5f), color = engraved.copy(alpha = .9f),
                        modifier = Modifier.clickable(enabled = enabled) { haptics.selection(); onRevert() }.padding(horizontal = 4.dp, vertical = 6.dp))
                }
            } else {
                // Tap the title for the show / hide mode; the count of hidden recipes follows it.
                Row(
                    Modifier.align(Alignment.Center)
                        .clickable(enabled = enabled) { haptics.selection(); onCloseDetails(); onHideMode(true) }
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                        .testTag("x14u_film_hidden_count"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, fontFamily = X14uFont, fontSize = dpText(15f), color = engraved)
                    if (hiddenCount > 0) Text("  $hiddenCount hidden", fontFamily = X14uFont, fontSize = dpText(12.5f), color = accent)
                }
            }
            Box(
                Modifier.align(Alignment.CenterEnd).size(40.dp, 36.dp)
                    .clickable(enabled = enabled) { haptics.selection(); onSaveNew() }
                    .testTag("x14u_film_save")
                    .semantics { contentDescription = "Save the current film settings as a new recipe" },
                contentAlignment = Alignment.Center
            ) {
                Text("+", fontFamily = X14uFont, fontSize = dpText(24f), color = engraved)
            }
        }
        // The widened card comes into view.
        androidx.compose.runtime.LaunchedEffect(details) {
            val at = order.indexOf(details ?: return@LaunchedEffect)
            if (at >= 0) scroll.animateScrollTo(((at + if (onOff != null) 1 else 0) * stepPx - stepPx * .5f).toInt().coerceAtLeast(0))
        }
        Row(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .horizontalScroll(scroll, enabled = dragId == null)
                .padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            // OFF first: film off (the recipe stays chosen; tapping a recipe turns film back on with it).
            if (onOff != null && !hideMode) {
                val off = !filmOn
                Box(
                    Modifier
                        .width(cardWidth)
                        .heightIn(max = 92.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(12.dp))
                        .background(cardFill)
                        // On: the active recipe's ribbon (Dec 13, user).
                        .cardRibbon(recipes.active?.takeIf { !off }?.let { filmRibbonColor(it.film).copy(alpha = if (isClassicStyle()) .75f else 1f) }
                            ?: engraved.copy(alpha = .12f))
                        // X14U (Dec 13, user): the card shows film's state; outlined while film is on.
                        .then(
                            if (!off) Modifier.border(1.2.dp, accent, RoundedCornerShape(12.dp))
                            else Modifier.border(1.dp, Color.White.copy(alpha = .13f), RoundedCornerShape(12.dp))
                        )
                        .clickable(enabled = enabled) { haptics.selection(); onCloseDetails(); onOff() }
                        .testTag("x14u_film_off")
                        .semantics { contentDescription = if (off) "Film off. Tap to turn film on with the last recipe" else "Turn film off" }
                ) {
                    // X14U (Dec 2, tile design): the same shape as the recipe cards (ribbon, title row, foot).
                    Column(Modifier.fillMaxSize().padding(top = CARD_RIBBON)) {
                        Text(if (off) "OFF" else "ON", fontFamily = FilmMono, fontSize = dpText(13f),
                            color = if (off) engraved else accent, modifier = Modifier.padding(start = 9.dp, top = 6.dp))
                        // On: the active recipe's number and name, then "Film on" (or "changed" while it differs).
                        val now = recipes.active?.takeIf { !off }
                        if (now != null) Text("${now.label} ${now.name}", fontFamily = X14uFont, fontSize = dpText(12f),
                            color = engraved, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 9.dp, end = 6.dp, top = 3.dp))
                        Text(if (off) "No film" else if (recipes.modified) "changed" else "Film on", fontFamily = X14uFont, fontSize = dpText(11f),
                            color = if (!off && recipes.modified) accent else engraved.copy(alpha = .55f),
                            modifier = Modifier.padding(start = 9.dp, top = 2.dp))
                    }
                }
            }
            // key() straight in the loop (see X14uPresetStrip): a keyed card must be able to move between places.
            order.mapNotNull { id -> recipes.items.firstOrNull { it.id == id } }.forEach { item ->
                val id = item.id
                key(id) {
                    val selected = filmOn && id == recipes.activeId
                    val dragging = id == dragId
                    val open = id == details
                    Box(
                        Modifier
                            .zIndex(if (dragging) 1f else 0f)
                            .pointerInput(id, enabled) {
                                if (!enabled) return@pointerInput
                                detectTapGestures {
                                    haptics.selection()
                                    val now = items.firstOrNull { it.id == id } ?: return@detectTapGestures
                                    if (hideNow) toggleHiddenNow(now)
                                    else if (now.id == activeNow && filmOnNow) detailsNow(now) else {
                                        // Another recipe applied: a widened card closes (two outlined cards otherwise).
                                        if (openNow != null && openNow != now.id) closeDetailsNow()
                                        applyNow(now)
                                    }
                                }
                            }
                            .then(with(reorder) {
                                Modifier.reorderSlot(
                                    key = id,
                                    enabled = enabled && details == null && !hideMode,
                                    order = order,
                                    onStart = { haptics.selection() },
                                    onMove = { from, to ->
                                        order.add(to, order.removeAt(from))
                                        haptics.selection()
                                    },
                                    onEnd = {
                                        val from = items.indexOfFirst { it.id == id }
                                        val to = order.indexOf(id)
                                        if (from >= 0 && to >= 0 && from != to) moveNow(from, to)
                                    },
                                    onCancel = {
                                        order.clear()
                                        order.addAll(items.map { it.id })
                                    }
                                )
                            })
                            .graphicsLayer {
                                translationX = reorder.translation(id)
                                val k = if (dragging) 1.06f else 1f
                                scaleX = k
                                scaleY = k
                                // Show / hide mode: hidden cards dimmed.
                                alpha = if (hideMode && id in recipes.hidden) .35f else 1f
                            }
                            .width(if (open) cardWidth * 1.45f else cardWidth)
                            .heightIn(max = 92.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp))
                            .background(cardFill)
                            // X14U (Dec 2): the ribbon is part of the card (clipped to its corners, under its border), not a strip on top.
                            .cardRibbon((if (item.tone) ToneRibbon else filmRibbonColor(item.film)).copy(alpha = if (isClassicStyle()) .75f else 1f))
                            .then(
                                if (selected || open) Modifier.border(if (open) 2.dp else 1.2.dp, accent, RoundedCornerShape(12.dp))
                                else Modifier.border(1.dp, Color.White.copy(alpha = .13f), RoundedCornerShape(12.dp))
                            )
                    ) {
                        if (open) FilmCardDetails(item, item.label, selected, engraved) else {
                        // X14U (Dec 2, tile design): the stock family's ribbon; the title row (F number, name, ···)
                        // under it; ISO and format; the sprocket strip pinned to the foot (every card the same height).
                        Column(Modifier.fillMaxSize().padding(top = CARD_RIBBON)) {
                            // The title row: the F number and ··· (the name gets its own full-width line below).
                            Row(Modifier.fillMaxWidth().padding(start = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(item.label, fontFamily = FilmMono, fontSize = dpText(12f),
                                    color = if (selected) accent else engraved.copy(alpha = .7f), modifier = Modifier.weight(1f))
                                // Show / hide mode: the card's state in place of ··· (a tap anywhere on the card toggles it).
                                if (hideMode) Text(if (id in recipes.hidden) "Hidden" else "Shown", fontFamily = X14uFont,
                                    fontSize = dpText(10.5f), color = if (id in recipes.hidden) engraved.copy(alpha = .8f) else accent,
                                    modifier = Modifier.padding(end = 8.dp, top = 3.dp, bottom = 3.dp))
                                // ···: this card's details without applying it (as stock).
                                else Box(
                                    Modifier.size(30.dp, 22.dp)
                                        .clickable(enabled = enabled) { haptics.selection(); detailsNow(item) }
                                        .semantics { contentDescription = "${item.label} ${item.name} details" },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("···", fontSize = dpText(13f), color = engraved.copy(alpha = .7f))
                                }
                            }
                            // The name and the ISO / format line centred between the title row and the sprocket row
                            // (user, Dec 2: with no further line under the ISO one).
                            Spacer(Modifier.weight(1f))
                            Text(item.name, fontFamily = X14uFont, fontSize = dpText(12.5f), color = engraved,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 9.dp, end = 6.dp))
                            Row(Modifier.fillMaxWidth().padding(start = 9.dp, end = 8.dp, top = 1.dp)) {
                                Text(filmIsoLabel(item.film) ?: item.film, fontFamily = FilmMono, fontSize = dpText(10.5f),
                                    color = engraved.copy(alpha = .55f), maxLines = 1, modifier = Modifier.weight(1f))
                                Text(if (item.tone) item.format else filmFormatShort(item.format), fontFamily = FilmMono, fontSize = dpText(10.5f),
                                    color = engraved.copy(alpha = .55f), maxLines = 1)
                            }
                            Spacer(Modifier.weight(1f))
                            // The sprocket row's place (it is drawn pinned to the foot below).
                            Spacer(Modifier.height(14.dp))
                        }
                        // Pinned to the card's foot on its own (Dec 2: with the name on its own line the column ran
                        // past a short card and clipped them).
                        if (item.tone) ToneCurveGlyph(engraved.copy(alpha = .22f), Modifier.align(Alignment.BottomStart).padding(start = 9.dp, bottom = 5.dp))
                        else FilmSprockets(engraved.copy(alpha = .16f), Modifier.align(Alignment.BottomStart).padding(start = 9.dp, bottom = 6.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Save the live film settings as a new recipe, or (Rextone) the look in use as a new look: just its name. */
@Composable
internal fun X14uFilmRecipeSaveSheet(
    label: String,
    title: String = "SAVE FILM RECIPE",
    onSave: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var name by remember { mutableStateOf("") }
    val save = { if (name.isNotBlank()) onSave(name) }
    X14uSheet(title, onClose, modifier.testTag("x14u_film_save_sheet")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontFamily = FilmMono, fontSize = dpText(14f), color = CaptureColors.Accent)
            Spacer(Modifier.width(10.dp))
            NameField(name, { name = it }, onDone = save, modifier = Modifier.weight(1f))
        }
        X14uSheetDivider()
        X14uSegments(
            labels = listOf("Cancel", "Save"), selected = null, emphasis = 1,
            enabled = { it == 0 || name.isNotBlank() },
            onSelect = { if (it == 0) onClose() else save() }
        )
    }
}

/**
 * X14U (Dec 13): the strip's title row while a recipe's details show: its number, then Edit (Edit copy for a built-in
 * one: a new recipe from it), Rename, Duplicate and Delete (saved only; Delete asked once more), and ✕.
 */
@Composable
private fun FilmDetailsBar(
    item: FilmRecipeItem,
    enabled: Boolean,
    engraved: Color,
    onClose: () -> Unit,
    onEdit: (FilmRecipeItem) -> Unit,
    onRename: (FilmRecipeItem, String) -> Unit,
    onDuplicate: (FilmRecipeItem) -> Unit,
    onDelete: (FilmRecipeItem) -> Unit,
    /** X14U (Dec 21): hides the card (the active one stays until another recipe is chosen). */
    onHide: (FilmRecipeItem) -> Unit = {}
) {
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    var renaming by remember(item.id) { mutableStateOf(false) }
    var name by remember(item.id) { mutableStateOf(item.name) }
    var confirm by remember(item.id) { mutableStateOf(false) }
    Row(
        // The title row's own height (36 dp): a taller row made every card shorter.
        Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 10.dp).testTag("x14u_film_details"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(item.label, fontFamily = FilmMono, fontSize = dpText(13f), color = accent, modifier = Modifier.padding(end = 8.dp))
        Box(Modifier.weight(1f)) {
            when {
                renaming -> Row(verticalAlignment = Alignment.CenterVertically) {
                    NameField(name, { name = it }, onDone = { onRename(item, name); renaming = false }, modifier = Modifier.weight(1f))
                    Text("Done", fontFamily = X14uFont, fontSize = dpText(13.5f), color = accent,
                        modifier = Modifier.clickable { haptics.selection(); onRename(item, name); renaming = false }
                            .padding(horizontal = 8.dp, vertical = 8.dp))
                }
                // Text actions like the row's "Update · Revert" (a button track is taller than the row).
                confirm -> FilmTextActions(listOf("Keep" to true, "Delete ${item.label}" to true), accentAt = 1, engraved = engraved) {
                    if (it == 1) onDelete(item)
                    confirm = false
                }
                else -> FilmTextActions(
                    listOf(
                        (if (item.user) "Edit" else "Edit copy") to enabled,
                        "Rename" to (enabled && item.user),
                        "Duplicate" to enabled,
                        "Hide" to enabled,
                        "Delete" to (enabled && item.user)
                    ),
                    accentAt = 0, engraved = engraved
                ) { i ->
                    when (i) {
                        0 -> onEdit(item)
                        1 -> renaming = true
                        2 -> onDuplicate(item)
                        3 -> onHide(item)
                        else -> confirm = true
                    }
                }
            }
        }
        Box(
            Modifier.size(36.dp).clickable { haptics.selection(); onClose() }
                .semantics { contentDescription = "Close the details" },
            contentAlignment = Alignment.Center
        ) {
            Text("✕", fontSize = dpText(15f), color = engraved.copy(alpha = .85f))
        }
    }
}

/** Text actions spread over the row; disabled ones dim. */
@Composable
private fun FilmTextActions(actions: List<Pair<String, Boolean>>, accentAt: Int, engraved: Color, onTap: (Int) -> Unit) {
    val haptics = LocalCaptureHaptics.current
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        actions.forEachIndexed { i, (label, on) ->
            Text(label, fontFamily = X14uFont, fontSize = dpText(13.5f), maxLines = 1,
                color = when {
                    !on -> engraved.copy(alpha = .3f)
                    i == accentAt -> CaptureColors.Accent
                    else -> engraved.copy(alpha = .9f)
                },
                modifier = Modifier.clickable(enabled = on) { haptics.selection(); onTap(i) }.padding(horizontal = 4.dp, vertical = 6.dp))
        }
    }
}

/**
 * X14U (Dec 13): a widened card's details in the card's own four lines (no sprockets): number and name, film and
 * format, print, exposure and the effects that are on.
 */
@Composable
private fun FilmCardDetails(item: FilmRecipeItem, number: String, selected: Boolean, engraved: Color) {
    val accent = CaptureColors.Accent
    Column(Modifier.fillMaxSize().padding(top = CARD_RIBBON + 4.dp, start = 9.dp, end = 9.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(number, fontFamily = FilmMono, fontSize = dpText(12f), color = if (selected) accent else engraved.copy(alpha = .7f))
            Spacer(Modifier.width(6.dp))
            Text(item.name, fontFamily = X14uFont, fontSize = dpText(12.5f), color = engraved, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            // Built-in: a small padlock (it can't be renamed, updated or deleted).
            if (!item.user) {
                Spacer(Modifier.width(4.dp))
                FilmLockIcon(engraved.copy(alpha = .55f))
            }
        }
        DetailLine("${item.film} · ${filmFormatShort(item.format)}", engraved.copy(alpha = .9f))
        DetailLine(item.print, engraved.copy(alpha = .9f))
        val on = item.effects.split(" · ").filterNot { it.endsWith(" off") }
            .map { it.replace("Hal. on", "Halation").replace("Diff. on", "Diffusion") }
        DetailLine((listOf(item.exposure) + on).joinToString(" · "), if (on.isEmpty()) engraved.copy(alpha = .6f) else accent)
    }
}

/** A small padlock drawn in place (no icon set needed). */
@Composable
private fun FilmLockIcon(color: Color) {
    androidx.compose.foundation.Canvas(Modifier.size(9.dp, 11.dp).semantics { contentDescription = "Built-in recipe" }) {
        val w = size.width
        val h = size.height
        val stroke = 1.3.dp.toPx()
        drawArc(color, 180f, 180f, false, androidx.compose.ui.geometry.Offset(w * .18f, stroke / 2),
            androidx.compose.ui.geometry.Size(w * .64f, h * .62f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        drawRect(color, androidx.compose.ui.geometry.Offset(w * .18f, h * .3f), androidx.compose.ui.geometry.Size(stroke, h * .2f))
        drawRect(color, androidx.compose.ui.geometry.Offset(w * .82f - stroke, h * .3f), androidx.compose.ui.geometry.Size(stroke, h * .2f))
        drawRoundRect(color, androidx.compose.ui.geometry.Offset(0f, h * .45f), androidx.compose.ui.geometry.Size(w, h * .55f),
            androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx()))
    }
}

@Composable
private fun DetailLine(text: String, color: Color) {
    Text(text, fontFamily = X14uFont, fontSize = dpText(11f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = color)
}

/** X14U (Dec 2, tile design): the colour ribbon of a film card, by stock family. */
internal fun filmRibbonColor(film: String): Color {
    val f = film.lowercase()
    return when {
        f.startsWith("vision3") && f.trimEnd().endsWith("t") -> Color(0xFF378ADD)   // Kodak cinema, tungsten
        f.startsWith("vision3") || f.startsWith("verita") -> Color(0xFFD85A30)       // Kodak cinema, daylight
        listOf("pro 400h", "c200", "xtra", "velvia", "provia").any { f.startsWith(it) } -> Color(0xFF1D9E75)  // Fujifilm
        listOf("ektar", "portra", "gold", "ultramax", "ektachrome", "kodachrome").any { f.startsWith(it) } -> Color(0xFFEF9F27)  // Kodak
        else -> Color(0xFFB4B2A9)
    }
}

/** "ISO 400" from a stock name ("Portra 800 +1", "Vision3 250D", "C200"); null when it has none. */
internal fun filmIsoLabel(film: String): String? =
    Regex("(\\d{2,4})[DTF]?").findAll(film).lastOrNull()?.groupValues?.get(1)?.let { "ISO $it" }

/** A short film format ("35mm", "S16", "IMAX"). */
internal fun filmFormatShort(format: String): String = when {
    format.startsWith("IMAX") -> "IMAX"
    format.startsWith("Super ") -> "S" + format.removePrefix("Super ")
    format.startsWith("Standard ") -> format.removePrefix("Standard ") + "mm"
    else -> format
}

/** The sprocket-hole strip along a film card's foot. */
@Composable
internal fun FilmSprockets(color: Color, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(8) { Box(Modifier.size(6.dp, 4.dp).background(color, RoundedCornerShape(1.dp))) }
    }
}


/** X14U (Dec 2): the colour ribbon's height at the top of a film or preset card. */
internal val CARD_RIBBON = 5.dp

/** The card's ribbon, drawn in its background (clip the card first; its border, drawn after, sits on top). */
internal fun Modifier.cardRibbon(color: Color): Modifier =
    drawBehind { drawRect(color, size = androidx.compose.ui.geometry.Size(size.width, CARD_RIBBON.toPx())) }

/** X14U Rextone (Dec 22): a tone look card's ribbon (neutral; film looks keep their stock family's colour). */
internal val ToneRibbon = Color(0xFF6E6A64)

/** X14U Rextone (Dec 22): a tone look card's foot, a small S-shaped tone curve in place of the sprockets. */
@Composable
internal fun ToneCurveGlyph(color: Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier.size(44.dp, 11.dp)) {
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(0f, size.height)
            cubicTo(size.width * .35f, size.height, size.width * .45f, 0f, size.width, 0f)
        }
        drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(1.2.dp.toPx()))
    }
}

/**
 * X14U Rextone (Dec 22): a look as a card on the look strip. A film look reads like its recipe card (stock, print,
 * exposure, format, effects); a tone look shows its tone mapper and whether Local tone and Dehaze are on.
 */
fun lookCardItem(saved: com.rawr.camera.settings.model.SavedLook, number: String): FilmRecipeItem {
    val look = saved.look
    if (look.filmOn) {
        val card = filmRecipeItems(listOf(com.rawr.camera.settings.model.FilmPreset(saved.id, saved.name, look.film))) { true }.first()
        return card.copy(label = number, user = !saved.builtIn)
    }
    return FilmRecipeItem(
        id = saved.id,
        label = number,
        name = saved.name,
        user = !saved.builtIn,
        film = look.tonemap.label,
        print = "Local tone ${if (look.localToneOn) "on" else "off"} · Dehaze ${if (look.dehazeOn) "on" else "off"}",
        exposure = "",
        format = "tone",
        tone = true
    )
}
