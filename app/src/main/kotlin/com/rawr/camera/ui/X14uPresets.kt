package com.rawr.camera.ui

import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import com.rawr.camera.ui.icons.outlined.Settings
import com.rawr.camera.ui.icons.Icons
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rawr.camera.ui.icons.outlined.Thermostat
import com.rawr.camera.ui.icons.outlined.Exposure
import com.rawr.camera.ui.icons.outlined.Layers
import com.rawr.camera.ui.icons.outlined.MovieFilter
import com.rawr.camera.ui.icons.outlined.Palette
import androidx.compose.ui.zIndex
import com.rawr.camera.model.Orientation
import com.rawr.camera.settings.model.CapturePreset
import com.rawr.camera.settings.model.PresetCamera
import com.rawr.camera.settings.model.PresetGroup

private val PresetMono = FontFamily.Monospace

/**
 * The preset badge above the Look button: just its text ("P0", "P1", "P1*"), light grey for P0, accent for any
 * other preset. A tap opens the preset strip.
 */
@Composable
internal fun X14uPresetBadge(
    label: String,
    accent: Boolean,
    enabled: Boolean,
    orientation: Orientation,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier
            .size(36.dp, 24.dp)
            .clickable(enabled = enabled, onClick = onTap)
            .testTag("x14u_preset_badge"),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontFamily = PresetMono,
            fontSize = dpText(12.5f),
            fontWeight = if (accent) FontWeight.Medium else FontWeight.Normal,
            color = if (accent) CaptureColors.Accent else Color.White.copy(alpha = .55f),
            maxLines = 1,
            modifier = Modifier.uprightLayoutInLandscape(orientation)
        )
    }
}

/**
 * The active preset (or film recipe) under the shutter row. Dec 4 (user): one pill: the label (P1, F3) bold and a
 * little larger, a thin vertical line, then the name centred in the rest; "*" (changed since applied) at the end of the
 * name. Accent outline and label when a preset other than P0 / a recipe is in use. In landscape the pill shrinks to
 * the label alone (with its "*"), upright: a turned name would run into the other controls. Dec 26 (user): the caller
 * gives both plates the same width; a long name gets a little smaller before it is cut. Classic / Bronze: brushed
 * metal. Tap = the strip; [onDoubleTap] / [onLongPress] where given. [mirrored] is kept for callers (same look).
 */
@Composable
internal fun X14uPresetPlate(
    label: String,
    name: String,
    accent: Boolean,
    enabled: Boolean,
    orientation: Orientation,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    tag: String = "x14u_preset_badge",
    description: String = "Preset",
    /** X14U (Nov 29, FILM plate): double tap and long press (film on / off, film settings). */
    onDoubleTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    /** Dim (film off) yet still tappable. */
    dim: Boolean = false,
    @Suppress("UNUSED_PARAMETER") mirrored: Boolean = false,
    /** Changed since applied: "*" after the name (after the label in landscape). */
    changed: Boolean = false
) {
    val classic = isClassicStyle()
    val engraved = if (classic) ClassicColors.Engraved else Color.White
    val landscape = orientation == Orientation.Landscape
    val fill = Color(0xFF2A2622)
    val tapNow by androidx.compose.runtime.rememberUpdatedState(onTap)
    val doubleTapNow by androidx.compose.runtime.rememberUpdatedState(onDoubleTap)
    val longPressNow by androidx.compose.runtime.rememberUpdatedState(onLongPress)
    val hasDoubleTap = onDoubleTap != null
    val hasLongPress = onLongPress != null
    val shape = RoundedCornerShape(13.dp)
    val showName = !landscape && name.isNotBlank()
    val star = if (changed) "*" else ""
    val trimmed = androidx.compose.ui.text.TextStyle(
        platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
            androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
            androidx.compose.ui.text.style.LineHeightStyle.Trim.Both
        )
    )
    Row(
        modifier
            .height(26.dp)
            .widthIn(min = 26.dp, max = 190.dp)
            .clip(shape)
            .then(
                if (classic) Modifier.drawBehind { drawMetalPlate(Offset.Zero, size, ClassicColors.metal(0x2A)) }
                else Modifier.background(fill)
            )
            // Dec 27 (user: tone it down): a thin, half-strength accent line; the label alone carries the full colour.
            .border(1.dp, if (accent) CaptureColors.Accent.copy(alpha = .5f) else Color.White.copy(alpha = .2f), shape)
            .then(
                if (onDoubleTap == null && onLongPress == null) Modifier.clickable(enabled = enabled, onClick = onTap)
                // X14U (Dec 21, user: taps registered at random): keyed on what can change the gestures, not on the
                // callbacks. Callers pass new lambdas on every recomposition and the capture screen recomposes many
                // times a second, so keying on them restarted the detector mid-tap; the latest ones are read instead.
                else Modifier.pointerInput(enabled, hasDoubleTap, hasLongPress) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(
                        onTap = { tapNow() },
                        onDoubleTap = if (hasDoubleTap) ({ _: Offset -> doubleTapNow?.invoke() }) else null,
                        onLongPress = if (hasLongPress) ({ _: Offset -> longPressNow?.invoke() }) else null
                    )
                }
            )
            .alpha(if (dim) .5f else 1f)
            .testTag(tag)
            .semantics { contentDescription = "$description $label $name$star. Tap for the strip." }
            .padding(horizontal = if (landscape) 4.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (showName) Arrangement.Start else Arrangement.Center
    ) {
        Text(
            if (showName) label else label + star,
            fontFamily = PresetMono,
            style = trimmed,
            // Landscape: turned upright in the 26 dp pill, so a little smaller.
            fontSize = dpText(if (landscape) 11.5f else 14f),
            fontWeight = FontWeight.Bold,
            color = if (accent) CaptureColors.Accent else engraved.copy(alpha = .92f),
            maxLines = 1,
            modifier = Modifier.uprightLayoutInLandscape(orientation)
        )
        if (showName) {
            Box(Modifier.padding(horizontal = 9.dp).size(1.dp, 15.dp).background(engraved.copy(alpha = .35f)))
            BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val shown = name + star
                val room = constraints.maxWidth
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val style = trimmed.copy(fontFamily = X14uFont, lineHeight = dpText(14f))
                val size = remember(shown, room, density, measurer) {
                    val sizes = PLATE_NAME_SIZES.map { with(density) { it.dp.toSp() } }
                    sizes.firstOrNull {
                        measurer.measure(shown, style.copy(fontSize = it), softWrap = false, maxLines = 1).size.width <= room
                    } ?: sizes.last()
                }
                Text(
                    shown,
                    style = style,
                    fontSize = size,
                    color = engraved.copy(alpha = .92f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

/** A plate's name: the usual size, then smaller ones for a long name; past the last it ends in "…". */
private val PLATE_NAME_SIZES = listOf(12.5f, 12f, 11.5f, 11f, 10.5f)

/** The gear answers this far around its middle: larger than it looks, still clear of the plates and the shutter. */
internal val X14uGearTouch = 40.dp

/** The app's Settings, between the preset and look plates: as high as they are, in their finish. */
@Composable
internal fun X14uSettingsGear(enabled: Boolean, orientation: Orientation, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val classic = isClassicStyle()
    Box(
        modifier
            .size(X14uGearTouch)
            .captureClickable(shape = CircleShape, enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onTap)
            .testTag("x14u_settings_gear")
            .semantics { contentDescription = "Settings" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(26.dp)
                .clip(CircleShape)
                .then(
                    if (classic) Modifier.drawBehind { drawMetalPlate(Offset.Zero, size, ClassicColors.metal(0x2A)) }
                    else Modifier.background(Color(0xFF2A2622))
                )
                .border(1.dp, Color.White.copy(alpha = .2f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Outlined.Settings, contentDescription = null,
                tint = (if (classic) ClassicColors.Engraved else Color.White).copy(alpha = .92f),
                modifier = Modifier.size(16.dp).uprightInLandscape(orientation)
            )
        }
    }
}

/**
 * The preset strip, where the mode names are: a card per preset (P0 first), then "+ Save". Tap a card to apply it,
 * tap the active one for its details; long-press and drag a card to move it (P0 stays first, numbers follow the
 * order). When the active preset was changed after applying, a line above offers Update and Revert.
 */
@Composable
internal fun X14uPresetStrip(
    presets: PresetsUi,
    /** The active preset differs from what is set now (settings or camera). */
    changed: Boolean,
    enabled: Boolean,
    onApply: (PresetItem) -> Unit,
    onDetails: (PresetItem) -> Unit,
    onSaveNew: () -> Unit,
    onUpdate: () -> Unit,
    onRevert: () -> Unit,
    onMove: (from: Int, to: Int) -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val cardWidth = 104.dp
    val cardFill = if (isClassicStyle()) Color(0xEB0A0A0A) else X14uPanelStyle.Track
    val gap = 7.dp
    val stepPx = with(LocalDensity.current) { (cardWidth + gap).toPx() }
    val marginPx = with(LocalDensity.current) { 10.dp.toPx() }
    // Local order while a card is dragged; the stored order follows on release.
    val order = remember(presets.items.map { it.id }) { presets.items.map { it.id }.toMutableStateList() }
    // Long-press a card and drag it (P0 stays first); followed in screen coordinates (RowReorder).
    val reorderScope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val reorder = remember(stepPx, scroll) { RowReorder<String>(stepPx, reorderScope, minIndex = 1, scroll = scroll, marginPx = marginPx) }
    val dragId = reorder.dragging
    val items by rememberUpdatedState(presets.items)
    // Gesture handlers outlive a recomposition: they read these.
    val activeNow by rememberUpdatedState(presets.activeId)
    val applyNow by rememberUpdatedState(onApply)
    val detailsNow by rememberUpdatedState(onDetails)
    val moveNow by rememberUpdatedState(onMove)
    // Nov 18 (as stock): the strip takes the readout row and the slot, a header on top (title, or "P1 changed ·
    // Update · Revert"; + saves a new one) and taller cards with what each holds. ··· on every card opens its details
    // without applying it.
    val engraved = if (isClassicStyle()) ClassicColors.Engraved else Color.White
    Column(Modifier.fillMaxSize().testTag("x14u_preset_strip")) {
        val active = presets.active
        Box(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp)) {
            if (changed && active != null) {
                Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                    Text("${active.label} changed", fontFamily = X14uFont, fontSize = dpText(13f), color = engraved.copy(alpha = .75f))
                    Spacer(Modifier.width(14.dp))
                    Text("Update", fontFamily = X14uFont, fontSize = dpText(13.5f), color = accent,
                        modifier = Modifier.clickable(enabled = enabled) { haptics.selection(); onUpdate() }.padding(horizontal = 4.dp, vertical = 6.dp))
                    Text(" · ", fontFamily = X14uFont, fontSize = dpText(13f), color = Color.White.copy(alpha = .4f))
                    Text("Revert", fontFamily = X14uFont, fontSize = dpText(13.5f), color = engraved.copy(alpha = .9f),
                        modifier = Modifier.clickable(enabled = enabled) { haptics.selection(); onRevert() }.padding(horizontal = 4.dp, vertical = 6.dp))
                }
            } else {
                Text("Presets", fontFamily = X14uFont, fontSize = dpText(15f), color = engraved,
                    modifier = Modifier.align(Alignment.Center))
            }
            if (!presets.full) Box(
                Modifier.align(Alignment.CenterEnd).size(40.dp, 36.dp)
                    .clickable(enabled = enabled) { haptics.selection(); onSaveNew() }
                    .testTag("x14u_preset_save")
                    .semantics { contentDescription = "Save the current settings as a new preset" },
                contentAlignment = Alignment.Center
            ) {
                Text("+", fontFamily = X14uFont, fontSize = dpText(24f), color = engraved)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .horizontalScroll(scroll, enabled = dragId == null)
                // Room for the selected card's outline (it was clipped at the strip's edges in the mockup).
                .padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            // key() straight in the loop (no `if` around it): an `if` gives each place in the row its own group, so a
            // keyed card couldn't move between places; the dragged card was rebuilt on the first swap and its drag
            // ended (the strip "glitched" while the mode row, keyed directly, worked). Nor an early return inside
            // key {}: D8 can't take the class the compiler makes for it.
            order.mapNotNull { id -> presets.items.firstOrNull { it.id == id } }.forEach { item ->
                val id = item.id
                key(id) {
                    val selected = id == presets.activeId
                    val dragging = id == dragId
                    Box(
                        Modifier
                            .zIndex(if (dragging) 1f else 0f)
                            .pointerInput(id, enabled) {
                                if (!enabled) return@pointerInput
                                detectTapGestures {
                                    haptics.selection()
                                    val now = items.firstOrNull { it.id == id } ?: return@detectTapGestures
                                    if (now.id == activeNow) detailsNow(now) else applyNow(now)
                                }
                            }
                            .then(with(reorder) {
                                Modifier.reorderSlot(
                                    key = id,
                                    enabled = enabled && !item.isBaseline,
                                    order = order,
                                    onStart = { haptics.selection() },
                                    onMove = { from, to ->
                                        order.add(to, order.removeAt(from))
                                        haptics.selection()
                                    },
                                    onEnd = {
                                        val from = items.indexOfFirst { it.id == id }
                                        val to = order.indexOf(id)
                                        if (from >= 1 && to >= 1 && from != to) moveNow(from, to)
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
                            }
                            .width(cardWidth)
                            .heightIn(max = 92.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp))
                            .background(cardFill)
                            .cardRibbon(engraved.copy(alpha = .12f))
                            .then(
                                if (selected) Modifier.border(1.2.dp, accent, RoundedCornerShape(12.dp))
                                else Modifier.border(1.dp, Color.White.copy(alpha = .13f), RoundedCornerShape(12.dp))
                            )
                    ) {
                        // X14U (Dec 2, tile design): a neutral ribbon; the title row (P number large, ···) under it; the
                        // name; icons for what the preset holds pinned to the foot (explained in its details).
                        Column(Modifier.fillMaxSize().padding(top = CARD_RIBBON)) {
                            Row(Modifier.fillMaxWidth().padding(start = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                // The card's number goes by where it is now (also while it is dragged).
                                Text("P${order.indexOf(id)}", fontFamily = PresetMono, fontSize = dpText(17f),
                                    color = if (selected) accent else engraved, modifier = Modifier.weight(1f))
                                // ···: this card's details without applying it (as stock).
                                Box(
                                    Modifier.size(30.dp, 28.dp)
                                        .clickable(enabled = enabled) { haptics.selection(); detailsNow(item) }
                                        .semantics { contentDescription = "${item.label} ${item.name} details" },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("···", fontSize = dpText(13f), color = engraved.copy(alpha = .7f))
                                }
                            }
                            Text(item.name, fontFamily = X14uFont, fontSize = dpText(12.5f), color = engraved.copy(alpha = .85f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 9.dp, end = 6.dp))
                            Spacer(Modifier.weight(1f))
                            Row(Modifier.padding(start = 9.dp, bottom = 7.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PRESET_GROUP_ORDER.filter { it in item.groups }.forEach { g ->
                                    androidx.compose.material3.Icon(presetGroupIcon(g), contentDescription = null,
                                        tint = if (selected) accent else engraved.copy(alpha = .55f), modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** X14U (Dec 2, tile design): the order of a preset card's icons, and each group's icon. */
internal val PRESET_GROUP_ORDER = listOf(PresetGroup.Look, PresetGroup.Film, PresetGroup.Processing, PresetGroup.Exposure,
    PresetGroup.WhiteBalance, PresetGroup.Lens)

internal fun presetGroupIcon(group: PresetGroup): androidx.compose.ui.graphics.vector.ImageVector = when (group) {
    PresetGroup.Look -> com.rawr.camera.ui.icons.Icons.Outlined.Palette
    PresetGroup.Film -> com.rawr.camera.ui.icons.Icons.Outlined.MovieFilter
    PresetGroup.Processing -> com.rawr.camera.ui.icons.Icons.Outlined.Layers
    PresetGroup.Exposure -> com.rawr.camera.ui.icons.Icons.Outlined.Exposure
    PresetGroup.WhiteBalance -> com.rawr.camera.ui.icons.Icons.Outlined.Thermostat
    PresetGroup.Lens -> X14uIcons.CameraSwitch
}

/** Two short lines for a card: the first two groups it holds, look and film first. */
private fun presetCardLines(item: PresetItem): List<String> =
    listOf(PresetGroup.Look, PresetGroup.Film, PresetGroup.Exposure, PresetGroup.Processing, PresetGroup.WhiteBalance, PresetGroup.Lens)
        .filter { it in item.groups }
        .map { presetGroupText(it, item.camera, item.summary) }
        .filter { it != "—" }
        .take(2)

@Composable
internal fun NameField(value: String, onValue: (String) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    BasicTextField(
        value = value,
        onValueChange = { onValue(it.take(CapturePreset.MAX_NAME)) },
        singleLine = true,
        textStyle = TextStyle(color = Color.White, fontFamily = X14uFont, fontSize = dpText(14f)),
        cursorBrush = SolidColor(CaptureColors.Accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier
            .background(X14uPanelStyle.Track, RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 9.dp)
            .testTag("x14u_preset_name")
    )
}

/** What a group holds now (save sheet) or in a preset (details). */
internal fun presetGroupText(group: PresetGroup, camera: PresetCamera, summary: Map<PresetGroup, String>): String =
    when (group) {
        PresetGroup.Exposure -> listOfNotNull(camera.exposure?.let { presetExposureText(it) }, summary[group])
            .joinToString(" · ")
        PresetGroup.WhiteBalance -> camera.whiteBalance?.let { wb ->
            if (wb.mode == com.rawr.camera.model.WhiteBalanceMode.ManualTempTint.name)
                "${wb.kelvin} K" + if (wb.tint != 0) " · tint ${wb.tint}" else ""
            else (com.rawr.camera.model.WhiteBalanceMode.entries.firstOrNull { it.name == wb.mode }?.label ?: wb.mode) +
                wbShiftText(wb.shiftMg, wb.shiftAb)?.let { " · shift $it" }.orEmpty()
        }.orEmpty()
        PresetGroup.Lens -> camera.lens?.let { lens ->
            val factor = com.rawr.camera.settings.model.ZoomChain.factorOf(lens.lensId)
            val mm = factor?.let {
                val z = if (lens.zoom > 0f) lens.zoom else it
                com.rawr.camera.settings.model.LensButtons.mmOf(z * lens.videoCrop.coerceAtLeast(1f))
            }
            listOfNotNull(lens.lensId, mm?.let { "$it mm" }, lens.aperture?.removePrefix("f/")?.let { "F$it" })
                .joinToString(" · ")
        }.orEmpty()
        else -> summary[group].orEmpty()
    }.ifEmpty { "—" }

private fun presetExposureText(e: com.rawr.camera.settings.model.PresetExposure): String =
    e.label.ifEmpty { com.rawr.camera.model.ExposureMode.entries.firstOrNull { it.name == e.mode }?.shortLabel ?: e.mode }

/**
 * Save the current settings as a new preset: its name and the groups it holds (exposure, white balance, lens and
 * zoom, look, film recipe, merge and processing) as tiles. Groups left out stay as they are when it is applied.
 */
@Composable
internal fun X14uPresetSaveSheet(
    label: String,
    current: PresetCamera,
    summary: Map<PresetGroup, String>,
    onSave: (name: String, groups: Set<PresetGroup>) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var name by remember { mutableStateOf("") }
    var groups by remember {
        // Lens is left out by default: a preset with a lens switches to it (Nov 27: P presets saved on 1x pulled the 3x
    // back to 1x). Tick it for a preset that should pick a lens.
    mutableStateOf(setOf(PresetGroup.Exposure, PresetGroup.Look, PresetGroup.Film))
    }
    val all = PresetGroup.entries
    val save = { if (groups.isNotEmpty()) onSave(name, groups) }
    X14uSheet("SAVE PRESET", onClose, modifier.testTag("x14u_preset_save_sheet")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontFamily = PresetMono, fontSize = dpText(14f), color = CaptureColors.Accent)
            Spacer(Modifier.width(10.dp))
            NameField(name, { name = it }, onDone = save, modifier = Modifier.weight(1f))
        }
        X14uSheetLabel("Includes")
        X14uTiles(
            count = all.size, columns = 2,
            isOn = { all[it] in groups },
            title = { all[it].label },
            subtitle = { presetGroupText(all[it], current, summary) },
            onTap = { i -> groups = if (all[i] in groups) groups - all[i] else groups + all[i] }
        )
        X14uSheetDivider()
        X14uSegments(
            labels = listOf("Cancel", "Save"), selected = null, emphasis = 1,
            enabled = { it == 0 || groups.isNotEmpty() },
            onSelect = { if (it == 0) onClose() else save() }
        )
    }
}

/**
 * A preset's details (tap the active card): what it holds as tiles (left-out groups dim), then Update (the current
 * settings into it), Rename, Duplicate and Delete; P0 offers "App defaults" instead of Delete. Delete and App
 * defaults ask once more.
 */
@Composable
internal fun X14uPresetDetailsSheet(
    item: PresetItem,
    /** The preset in use: "Update" saves the live settings into it; any other offers "Replace" (asked first). */
    active: Boolean,
    full: Boolean,
    onUpdate: () -> Unit,
    onRename: (String) -> Unit,
    /** Tap an included tile: leave that group out (asked first); not P0, never the last group. */
    onRemoveGroup: (PresetGroup) -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onRestoreDefaults: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var renaming by remember(item.id) { mutableStateOf(false) }
    var name by remember(item.id) { mutableStateOf(item.name) }
    var confirm by remember(item.id) { mutableStateOf(false) }
    var confirmReplace by remember(item.id) { mutableStateOf(false) }
    var dropGroup by remember(item.id) { mutableStateOf<PresetGroup?>(null) }
    val all = PresetGroup.entries
    X14uSheet(item.name, onClose, modifier.testTag("x14u_preset_details"), lead = item.label) {
        if (renaming) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NameField(name, { name = it }, onDone = { onRename(name); renaming = false }, modifier = Modifier.weight(1f))
            }
        }
        X14uTiles(
            count = all.size, columns = 2,
            isOn = { false },
            title = { all[it].label },
            subtitle = { if (all[it] in item.groups) presetGroupText(all[it], item.camera, item.summary) else "not included" },
            onTap = if (item.isBaseline || item.groups.size < 2) null else { i ->
                if (all[i] in item.groups) dropGroup = all[i]
            },
            dim = { all[it] !in item.groups },
            icon = { presetGroupIcon(all[it]) }
        )
        X14uSheetDivider()
        when {
            renaming -> X14uSegments(listOf("Cancel", "Done"), selected = null, emphasis = 1, large = true, onSelect = {
                if (it == 1) onRename(name) else name = item.name
                renaming = false
            })
            dropGroup != null -> {
                val group = dropGroup!!
                X14uSheetLabel("Leave ${group.label} out of ${item.label} ${item.name}?")
                X14uSegments(listOf("Cancel", "Leave out"), selected = null, emphasis = 1, large = true, onSelect = {
                    if (it == 1) onRemoveGroup(group)
                    dropGroup = null
                })
            }
            confirmReplace -> {
                X14uSheetLabel("Replace ${item.label} ${item.name} with the current settings?")
                X14uSegments(listOf("Cancel", "Replace"), selected = null, emphasis = 1, large = true, onSelect = {
                    if (it == 1) onUpdate()
                    confirmReplace = false
                })
            }
            confirm -> {
                X14uSheetLabel(if (item.isBaseline) "Put P0 back to the app's defaults?" else "Delete ${item.label} ${item.name}?")
                X14uSegments(listOf("Cancel", if (item.isBaseline) "App defaults" else "Delete"), selected = null,
                    emphasis = 1, large = true, onSelect = {
                        if (it == 1) { if (item.isBaseline) onRestoreDefaults() else onDelete() }
                        confirm = false
                    })
            }
            else -> X14uSegments(
                labels = listOf(if (active) "Update" else "Replace", "Rename", "Duplicate", if (item.isBaseline) "Defaults" else "Delete"),
                selected = null, emphasis = 0, large = true,
                enabled = { it != 2 || !full },
                onSelect = { i ->
                    when (i) {
                        0 -> if (active) onUpdate() else confirmReplace = true
                        1 -> renaming = true
                        2 -> onDuplicate()
                        else -> confirm = true
                    }
                }
            )
        }
    }
}
