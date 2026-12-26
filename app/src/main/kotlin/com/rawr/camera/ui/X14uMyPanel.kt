package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.Orientation
import com.rawr.camera.settings.model.MyPanelItem
import com.rawr.camera.settings.model.MyPanelSettings

/** A setting as My panel shows it: its value now and the choices its usual place offers. */
internal class X14uPanelEntry(
    val value: String,
    val changed: Boolean,
    val enabled: Boolean,
    val labels: List<String>,
    val selected: Int,
    val pick: (Int) -> Unit
) {
    /** [steps] choices on, stopping at the ends (the grip's dial). */
    fun step(steps: Int) {
        if (!enabled || labels.isEmpty()) return
        val next = (selected.coerceAtLeast(0) + steps).coerceIn(0, labels.lastIndex)
        if (next != selected) pick(next)
    }
}

/** One of My panel's twelve places: the value over its name, as on the AE rows; empty: a plus. */
@Composable
internal fun X14uMyPanelTile(
    item: MyPanelItem?,
    entry: X14uPanelEntry?,
    orientation: Orientation,
    focused: Boolean,
    onTap: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalCaptureHaptics.current
    val ink = if (isClassicStyle()) ClassicColors.KnobText else Color.White
    val landscape = orientation == Orientation.Landscape
    val live = entry != null && entry.enabled
    val changed = entry != null && entry.changed
    Box(
        modifier
            .fillMaxSize()
            .then(if (focused) Modifier.padding(3.dp).border(1.5.dp, CaptureColors.Accent, RoundedCornerShape(10.dp)) else Modifier)
            .captureCombinedClickable(
                shape = RoundedCornerShape(0.dp),
                role = Role.Button,
                onLongClick = { haptics.longPress(); onHold() },
                onClick = {
                    if (item == null) { haptics.selection(); onHold() } else if (live) { haptics.selection(); onTap() }
                }
            )
            .semantics {
                contentDescription = if (item == null) "Empty place. Tap to choose a setting."
                    else "${item.title} ${entry?.value ?: "not available here"}. Hold to change what is here."
            }
            .testTag("x14u_my_panel_${item?.name ?: "empty"}"),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.uprightLayoutInLandscape(orientation).padding(horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (item == null) "+" else entry?.value ?: "–",
                fontFamily = X14uReadoutFont,
                fontSize = dpText(if (landscape) 14f else 16f),
                lineHeight = dpText(19f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = when {
                    item == null -> ink.copy(alpha = .45f)
                    !live -> ink.copy(alpha = .35f)
                    changed -> CaptureColors.AccentSoft
                    else -> ink
                }
            )
            if (item != null) Text(
                item.label,
                fontFamily = X14uFont,
                fontSize = dpText(if (landscape) 9.5f else 10.5f),
                lineHeight = dpText(13f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = ink.copy(alpha = if (live) .6f else .3f)
            )
        }
    }
}

/** What goes in a place of My panel: every setting it can hold, in groups; those already on it in the soft accent. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun X14uMyPanelPicker(
    slot: Int,
    orientation: Orientation,
    scale: Float,
    onDone: () -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val ink = if (isClassicStyle()) ClassicColors.KnobText else Color.White
    val slots = MyPanelSettings.slots
    val current = slots.getOrNull(slot)
    var confirmReset by remember(slot) { mutableStateOf(false) }
    // Landscape: the list turns as a whole, in a box about as tall as the panel is wide.
    Box(if (orientation == Orientation.Landscape) Modifier.fillMaxWidth().height(380.dp * scale) else Modifier.fillMaxWidth()) {
        Column(
            Modifier.uprightLayoutInLandscape(orientation).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp).testTag("x14u_my_panel_picker"),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (current == null) "ADD A SETTING" else "CHANGE ${current.label}",
                    fontFamily = X14uFont, fontSize = dpText(14f), maxLines = 1, color = ink, modifier = Modifier.weight(1f)
                )
                Text(
                    "✕", fontFamily = X14uFont, fontSize = dpText(17f), color = ink,
                    modifier = Modifier.captureClickable(shape = RoundedCornerShape(16.dp), role = Role.Button) { onDone() }
                        .semantics { contentDescription = "Close" }.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
            MyPanelItem.entries.groupBy { it.group }.forEach { (group, items) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        group, fontFamily = X14uFont, fontSize = dpText(10.5f), maxLines = 1, color = ink.copy(alpha = .55f),
                        modifier = Modifier.width(66.dp).padding(top = 9.dp)
                    )
                    FlowRow(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items.forEach { item ->
                            val here = item == current
                            val shape = RoundedCornerShape(15.dp)
                            Text(
                                item.title,
                                fontFamily = X14uFont,
                                fontSize = dpText(13f),
                                lineHeight = dpText(16f),
                                maxLines = 1,
                                color = when {
                                    here -> CaptureColors.Accent
                                    item in slots -> CaptureColors.AccentSoft
                                    else -> ink
                                },
                                modifier = Modifier
                                    .background(X14uPanelStyle.Track, shape)
                                    .border(1.2.dp, if (here) CaptureColors.Accent else Color.Transparent, shape)
                                    .captureClickable(shape = shape, role = Role.RadioButton) {
                                        haptics.selection()
                                        if (!here) MyPanelSettings.place(slot, item)
                                        onDone()
                                    }
                                    .semantics { selected = here }
                                    .padding(horizontal = 11.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }
            X14uSegments(
                if (confirmReset) listOf("Cancel", "Reset all ${MyPanelSettings.SLOTS}") else listOf("Leave empty", "Reset panel"),
                selected = null, large = true,
                onSelect = {
                    when {
                        confirmReset && it == 1 -> { MyPanelSettings.reset(); onDone() }
                        confirmReset -> confirmReset = false
                        it == 1 -> confirmReset = true
                        else -> { MyPanelSettings.place(slot, null); onDone() }
                    }
                }
            )
        }
    }
}

/** The foot of the Tools panel: TOOLS | MY PANEL. It stays put while the pages differ in height. */
@Composable
internal fun X14uToolsPages(page: MyPanelSettings.Page, onPage: (MyPanelSettings.Page) -> Unit, height: Dp) {
    val haptics = LocalCaptureHaptics.current
    val ink = if (isClassicStyle()) ClassicColors.KnobText else Color.White
    // Within the panel's round corners, and its metal rim in Classic and Bronze.
    val rim = if (isClassicStyle()) 3.dp else 0.dp
    val shape = RoundedCornerShape(bottomStart = 14.dp - rim, bottomEnd = 14.dp - rim)
    Row(Modifier.fillMaxWidth().padding(start = rim, end = rim, bottom = rim).height(height).clip(shape).background(Color.Black.copy(alpha = .22f))) {
        MyPanelSettings.Page.entries.forEach { p ->
            val on = p == page
            Box(
                Modifier.weight(1f).fillMaxSize()
                    .captureClickable(shape = RoundedCornerShape(0.dp), role = Role.Tab) {
                        if (!on) {
                            haptics.selection()
                            onPage(p)
                        }
                    }
                    .semantics { selected = on }
                    .testTag("x14u_tools_page_${p.name.lowercase()}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (p == MyPanelSettings.Page.Tools) "TOOLS" else "MY PANEL",
                    fontFamily = X14uFont, fontSize = dpText(13f), maxLines = 1, textAlign = TextAlign.Center,
                    color = if (on) CaptureColors.Accent else ink.copy(alpha = .6f)
                )
            }
        }
    }
}
