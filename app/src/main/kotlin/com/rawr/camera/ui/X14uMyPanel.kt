package com.rawr.camera.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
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
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.rounded.Edit
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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

/**
 * X14U (Dec 26, user): moving My panel's settings. A hold lifts one: it jiggles, with a pencil on its corner that opens
 * the list. It can be dragged in the same press or grabbed again; dropped on another place, the two change places.
 */
internal class X14uPanelMove(private val scope: CoroutineScope) {
    /** The place whose setting is lifted. */
    var lifted by mutableStateOf<Int?>(null)
        private set
    var dragging by mutableStateOf(false)
        private set
    /** How far it is drawn from its place. */
    var offset by mutableStateOf(Offset.Zero)
        private set
    /** From one place to the next, across and down. */
    private var step = Size.Zero
    private var settle: Job? = null

    /** The place it would go to now; null at its own. */
    val target: Int?
        get() {
            val from = lifted
            if (from == null || !dragging) return null
            return panelTarget(from, offset.x, offset.y, step.width, step.height).takeIf { it != from }
        }

    fun lift(slot: Int) {
        settle?.cancel()
        offset = Offset.Zero
        dragging = false
        lifted = slot
    }

    /** The lifted one settles where it is. */
    fun stop() {
        settle?.cancel()
        offset = Offset.Zero
        dragging = false
        lifted = null
    }

    fun grab(step: Size) {
        settle?.cancel()
        this.step = step
        dragging = true
    }

    /** True when it came over another place. */
    fun drag(by: Offset): Boolean {
        val before = target
        offset += by
        return target != before
    }

    /** Let go: to the place under it ([swap] false: back to its own), where it goes on jiggling. */
    fun drop(swap: Boolean) {
        val from = lifted
        val to = target
        dragging = false
        if (swap && from != null && to != null) {
            MyPanelSettings.place(to, MyPanelSettings.slots[from])
            lifted = to
            offset -= Offset((to % PANEL_COLUMNS - from % PANEL_COLUMNS) * step.width, (to / PANEL_COLUMNS - from / PANEL_COLUMNS) * step.height)
        }
        val start = offset
        settle = scope.launch {
            animate(Offset.VectorConverter, start, Offset.Zero, animationSpec = tween(160)) { value, _ -> offset = value }
        }
    }
}

internal const val PANEL_COLUMNS = 4

/** The place [dx], [dy] from place [from], the nearest one on the panel. */
internal fun panelTarget(from: Int, dx: Float, dy: Float, stepX: Float, stepY: Float): Int {
    if (stepX <= 0f || stepY <= 0f) return from
    val column = (from % PANEL_COLUMNS + (dx / stepX).roundToInt()).coerceIn(0, PANEL_COLUMNS - 1)
    val row = (from / PANEL_COLUMNS + (dy / stepY).roundToInt()).coerceIn(0, MyPanelSettings.SLOTS / PANEL_COLUMNS - 1)
    return row * PANEL_COLUMNS + column
}

/** One of My panel's twelve places: the value over its name, as on the AE rows; empty: a plus. */
@Composable
internal fun X14uMyPanelTile(
    slot: Int,
    item: MyPanelItem?,
    entry: X14uPanelEntry?,
    orientation: Orientation,
    focused: Boolean,
    move: X14uPanelMove,
    /** The line between two places, part of the way from one to the next. */
    grooveWidth: Dp,
    onTap: () -> Unit,
    /** The list of what can go here. */
    onEdit: () -> Unit,
    onLift: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    val ink = if (classic) ClassicColors.KnobText else Color.White
    val landscape = orientation == Orientation.Landscape
    val live = entry != null && entry.enabled
    val changed = entry != null && entry.changed
    val lifted = move.lifted == slot
    val away = lifted && move.dragging
    // Derived: only the places it comes over or leaves are drawn again, not all twelve at every step of the finger.
    val under by remember(move, slot) { derivedStateOf { move.target == slot } }
    val itemNow by rememberUpdatedState(item)
    val liftNow by rememberUpdatedState(onLift)
    val accent = CaptureColors.Accent
    Box(
        modifier
            .fillMaxSize()
            // The finger is followed here, on the place itself, which stays put while its setting moves.
            .pointerInput(slot, move) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (itemNow == null) return@awaitEachGesture
                    var first = Offset.Zero
                    if (move.lifted == slot) {
                        awaitTouchSlopOrCancellation(down.id) { change, over ->
                            change.consume()
                            first = over
                        } ?: return@awaitEachGesture
                    } else {
                        awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                        haptics.longPress()
                        liftNow()
                    }
                    move.grab(Size(size.width + grooveWidth.toPx(), size.height + grooveWidth.toPx()))
                    move.drag(first)
                    var done = false
                    try {
                        done = drag(down.id) { change ->
                            if (move.drag(change.positionChange())) haptics.selection()
                            change.consume()
                        }
                        // Lifting the finger isn't a tap.
                        if (done) currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                    } finally {
                        move.drop(done)
                    }
                }
            }
            // Where it came from stays marked, and so does the place it would go to.
            .drawBehind {
                if (!away) return@drawBehind
                val inset = 6.dp.toPx()
                val dash = 3.dp.toPx()
                drawRoundRect(
                    ink.copy(alpha = .35f), Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset),
                    CornerRadius(9.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
                )
            },
        contentAlignment = Alignment.Center
    ) {
        val jiggle = if (lifted) rememberInfiniteTransition(label = "jiggle").animateFloat(
            -1.3f, 1.3f, infiniteRepeatable(tween(110, easing = LinearEasing), RepeatMode.Reverse), label = "jiggle"
        ) else null
        val cardShape = RoundedCornerShape(10.dp)
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (lifted) Modifier.graphicsLayer {
                        translationX = move.offset.x
                        translationY = move.offset.y
                        val held = move.dragging
                        rotationZ = if (held) 0f else jiggle?.value ?: 0f
                        scaleX = if (held) 1.05f else 1f
                        scaleY = scaleX
                    }
                    else Modifier
                        .then(if (focused || under) Modifier.padding(3.dp).border(1.5.dp, accent, cardShape) else Modifier)
                        .captureClickable(shape = RoundedCornerShape(0.dp), role = Role.Button) {
                            // With one lifted, a tap anywhere else only lets it settle.
                            if (move.lifted != null) move.stop()
                            else if (item == null) { haptics.selection(); onEdit() }
                            else if (live) { haptics.selection(); onTap() }
                        }
                )
                .semantics {
                    contentDescription = if (item == null) "Empty place. Tap to choose a setting."
                        else "${item.title} ${entry?.value ?: "not available here"}. Hold to move it or to change what is here."
                }
                .testTag("x14u_my_panel_${item?.name ?: "empty"}"),
            contentAlignment = Alignment.Center
        ) {
            if (lifted) Box(
                Modifier.fillMaxSize().padding(4.dp)
                    .background(if (classic) Color(0xFF1D1B19) else Color(0xFF3A342F), cardShape)
                    .border(1.5.dp, accent, cardShape)
            )
            Column(
                Modifier.alpha(if (under) .45f else 1f).uprightLayoutInLandscape(orientation).padding(horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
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
            if (lifted) {
                // The top right corner as the phone is held.
                val corner = when {
                    !landscape -> Alignment.TopEnd
                    DeviceLandscapeSide.turnDegrees > 0f -> Alignment.BottomEnd
                    else -> Alignment.TopStart
                }
                Box(
                    Modifier.align(corner).size(36.dp)
                        .captureClickable(shape = RoundedCornerShape(10.dp), role = Role.Button) {
                            haptics.selection()
                            onEdit()
                        }
                        .semantics { contentDescription = "Change what is here" }
                        .testTag("x14u_my_panel_pencil"),
                    contentAlignment = corner
                ) {
                    Box(Modifier.size(19.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Edit, contentDescription = null, tint = Color(0xFF1A1512),
                            modifier = Modifier.size(12.dp).uprightInLandscape(orientation)
                        )
                    }
                }
            }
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
    // Within the panel's round corners (smaller inside the metal rim of Classic and Bronze).
    val rim = if (isClassicStyle()) 3.dp else 0.dp
    val shape = RoundedCornerShape(bottomStart = 14.dp - rim, bottomEnd = 14.dp - rim)
    Row(Modifier.fillMaxWidth().height(height).clip(shape).background(Color.Black.copy(alpha = .22f))) {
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
