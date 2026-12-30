package com.rawr.camera.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.SetExposureMode
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.Orientation
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.rounded.Close
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A mark of the mode dial: a mode by its name, or one of Photo's exposure modes by its letter. */
internal data class X14uDialItem(val mode: X14uMode, val exposure: ExposureMode? = null) {
    val letter: Boolean get() = exposure != null
    val label: String
        get() = when (exposure) {
            null -> mode.label
            ExposureMode.Manual -> "M"
            ExposureMode.ShutterPriority -> "S"
            ExposureMode.Auto -> "A"
            ExposureMode.IsoPriority -> "I"
        }
    /** Read out. */
    val spoken: String
        get() = when (exposure) {
            null -> mode.label
            ExposureMode.Manual -> "Photo, manual"
            ExposureMode.ShutterPriority -> "Photo, shutter priority"
            ExposureMode.Auto -> "Photo, auto"
            ExposureMode.IsoPriority -> "Photo, ISO priority"
        }
}

private val DIAL_EXPOSURES = listOf(ExposureMode.Manual, ExposureMode.ShutterPriority, ExposureMode.Auto, ExposureMode.IsoPriority)

/** The marks for [modes] in their order: Photo is M S A I, side by side. */
internal fun dialItems(modes: List<X14uMode>): List<X14uDialItem> = modes.flatMap { mode ->
    if (mode == X14uMode.Photo) DIAL_EXPOSURES.map { X14uDialItem(mode, it) } else listOf(X14uDialItem(mode))
}

/** The middle of each mark along the dial, from the [widths] they take. */
internal fun dialCentres(widths: List<Float>): List<Float> {
    var end = 0f
    return widths.map { w ->
        end += w
        end - w / 2f
    }
}

/** The mark nearest to [at] among those [usable]; -1 when there is none. */
internal fun dialNearest(centres: List<Float>, at: Float, usable: (Int) -> Boolean): Int =
    centres.indices.filter(usable).minByOrNull { abs(centres[it] - at) } ?: -1

/**
 * [modes] while [held] is carried along the dial with its middle at [at]: it changes places with a neighbour once it is
 * past that one's middle. [width]: what a mode takes on the dial (Photo: its four letters).
 */
internal fun <M> dialOrder(modes: List<M>, held: M, at: Float, width: (M) -> Float): List<M> {
    val order = modes.toMutableList()
    while (true) {
        val i = order.indexOf(held)
        if (i < 0) return order
        val centres = dialCentres(order.map(width))
        when {
            i < order.lastIndex && at > centres[i + 1] -> { order[i] = order[i + 1]; order[i + 1] = held }
            i > 0 && at < centres[i - 1] -> { order[i] = order[i - 1]; order[i - 1] = held }
            else -> return order
        }
    }
}

/** What the dial leaves for the capture screen: the exposure mode to enter Photo with, and the way back. */
internal object X14uDialState {
    private var wanted: ExposureMode? = null

    /** The mode chosen last and when, for the card over the picture. */
    var card by mutableStateOf<Pair<X14uDialItem, Long>?>(null)
        private set

    fun announce(item: X14uDialItem) {
        card = item to android.os.SystemClock.uptimeMillis()
    }

    /** The mode on the dial used last: where the ✕ of a mode that isn't on it goes back to. */
    var lastOnDial by mutableStateOf(X14uMode.Photo)

    /** The letter chosen while in another mode; asked once, as Photo comes on. */
    fun take(): ExposureMode? = wanted.also { wanted = null }

    fun choose(item: X14uDialItem, current: X14uMode, state: CaptureUiState, dispatch: CaptureDispatch, extras: CaptureExtras) {
        val exposure = item.exposure
        wanted = null
        announce(item)
        if (exposure == null || current == X14uMode.Photo || current == X14uMode.Burst || current == X14uMode.Pano) {
            // Video waiting for a photo: any photo mode, the one still on too, ends the wait.
            if (item.mode != current || state.videoPending) selectX14uMode(item.mode, state, dispatch, extras)
            // Burst and Pano share Photo's exposure, so the letter applies at once.
            if (exposure != null && exposure != state.exposureControl.mode &&
                exposure in state.capabilities.supportedExposureModes) dispatch(SetExposureMode(exposure))
        } else {
            wanted = exposure
            selectX14uMode(item.mode, state, dispatch, extras)
        }
    }
}

/** How Burst shoots now: held, or with one tap (a timed run, a bracketed set). */
internal enum class X14uBurstPress { Hold, Timed, Bracket }

/** The card's name for a mode and the line under it; [aperture]: the lens has one to set (the 1x). */
internal fun modeCardText(item: X14uDialItem, aperture: Boolean, burst: X14uBurstPress): Pair<String, String?> = when (item.mode) {
    X14uMode.Night -> "Astro" to "Night sky, on a tripod"
    X14uMode.Motion -> "Long exposure" to "Water, clouds, light trails"
    X14uMode.Video -> "Video" to "Developed live from RAW"
    X14uMode.Burst -> "Burst" to when (burst) {
        X14uBurstPress.Hold -> "Hold to keep shooting"
        X14uBurstPress.Timed -> "Tap to start the run"
        X14uBurstPress.Bracket -> "Tap to take the set"
    }
    X14uMode.Pano -> "Pano" to "Tap, then turn the phone"
    X14uMode.Photo -> when (item.exposure) {
        ExposureMode.Manual -> "Manual" to "You set shutter and ISO"
        ExposureMode.ShutterPriority -> "Shutter priority" to "You set the shutter"
        ExposureMode.IsoPriority -> "ISO priority" to "You set the ISO"
        ExposureMode.Auto, null -> "Auto" to if (aperture) "You set the aperture" else null
    }
}

private const val MODE_CARD_MS = 1_600L

/**
 * Dec 26 (user, as on his Olympus): the mode just chosen, its letter (or its icon from the Modes panel) large in a light
 * tile, with its name and what is left to set or what it is for. Not when a ruler moves the dial (it would cover the
 * picture being exposed). It fades by itself and takes no touches.
 */
@Composable
internal fun X14uModeCard(
    aperture: Boolean,
    /** Photo's exposure mode, for a return to Photo that didn't ask for a letter. */
    exposure: ExposureMode,
    burst: X14uBurstPress,
    orientation: Orientation,
    modifier: Modifier = Modifier
) {
    val card = X14uDialState.card
    var shown by remember { mutableStateOf<X14uDialItem?>(null) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(card) {
        // Turned a while ago (the screen came back): nothing to say.
        val left = if (card == null) 0L else card.second + MODE_CARD_MS - android.os.SystemClock.uptimeMillis()
        if (card == null || left <= 0L) {
            visible = false
            return@LaunchedEffect
        }
        // Back to Photo: its own exposure mode comes back a moment after the mode.
        if (card.first.mode == X14uMode.Photo && card.first.exposure == null) delay(250)
        shown = card.first
        visible = true
        delay(left)
        visible = false
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(80)), exit = fadeOut(tween(300))) {
        val item = shown?.let { if (it.mode == X14uMode.Photo && it.exposure == null) it.copy(exposure = exposure) else it }
            ?: return@AnimatedVisibility
        val (name, line) = modeCardText(item, aperture, burst)
        Column(
            Modifier.uprightLayoutInLandscape(orientation).width(210.dp)
                .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(18.dp))
                .padding(top = 18.dp, bottom = 16.dp).testTag("x14u_mode_card"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.size(60.dp).background(if (isClassicStyle()) ClassicColors.KnobText else Color.White, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                val ink = Color(0xFF141210)
                if (!item.letter) X14uModeIcon(item.mode, ink, Modifier.size(44.dp))
                else Text(item.label, fontFamily = X14uFont, fontWeight = FontWeight.Bold,
                    fontSize = dpText(42f), lineHeight = dpText(46f), maxLines = 1, color = ink)
            }
            Text(name, fontFamily = X14uFont, fontWeight = FontWeight.Medium, fontSize = dpText(19f), lineHeight = dpText(24f),
                maxLines = 1, softWrap = false, color = Color.White, modifier = Modifier.padding(top = 11.dp))
            if (line != null) Text(line, fontFamily = X14uFont, fontSize = dpText(14f), lineHeight = dpText(19f),
                maxLines = 1, softWrap = false, color = Color.White.copy(alpha = .8f), modifier = Modifier.padding(top = 1.dp))
        }
    }
}

/** How wide the dial is, at most. */
private val DIAL_WIDTH = 379.dp
private val DIAL_HEIGHT = 40.dp
private val DIAL_KNURL = 14.dp
/** The marks turn away up to this angle at the ends (as the rulers' drum). */
private const val DIAL_TURN = 1.25f
private const val DIAL_LIT = 1.12f
/** To the mark tapped (170 until Dec 28; the camera waits for it). */
private const val TURN_MS = 130

/**
 * The mode dial (Dec 26, user: "a drum with photo modes like a real camera"): the modes and Photo's M S A I on one drum,
 * the one in use at the index. Classic / Bronze: behind a window with knurled ends, as the rulers; Minimal: the same
 * drum, flat. Turn it (the camera changes when it comes to rest, not at every mark it passes) or tap a mark. Hold a mark
 * and drag it to move it along the dial (the four letters as one).
 */
@Composable
internal fun X14uModeDial(
    modes: List<X14uMode>,
    /** The mode on; not one of [modes]: no mark is lit. */
    current: X14uMode,
    exposure: ExposureMode,
    /** The exposure modes the camera has now (the others are dim and skipped). */
    supported: Set<ExposureMode>,
    enabled: Boolean,
    orientation: Orientation,
    onSelect: (X14uDialItem) -> Unit,
    modifier: Modifier = Modifier,
    /** The small bar over it (swipe up for every mode). */
    handle: Boolean = false
) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // The order while a mark is carried; the stored one follows when it is let go.
    var order by remember { mutableStateOf(modes) }
    LaunchedEffect(modes) { order = modes }
    val items = remember(order) { dialItems(order) }
    val nameSize = dpText(14f)
    val letterSize = dpText(18f)
    val texts = remember(items, density, measurer, nameSize, letterSize) {
        items.map {
            measurer.measure(it.label, TextStyle(fontFamily = X14uFont, fontSize = if (it.letter) letterSize else nameSize,
                fontWeight = if (it.letter) FontWeight.Medium else FontWeight.Normal))
        }
    }
    val slots = remember(texts, density) {
        with(density) { items.mapIndexed { i, item -> if (item.letter) 38.dp.toPx() else texts[i].size.width + 22.dp.toPx() } }
    }
    val centres = remember(slots) { dialCentres(slots) }
    val selected = items.indexOf(X14uDialItem(current, if (current == X14uMode.Photo) exposure else null))
    val usable: (Int) -> Boolean = { i ->
        val e = items[i].exposure
        e == null || current != X14uMode.Photo || e in supported
    }

    // What stands at the index, along the dial.
    var view by remember { mutableFloatStateOf(Float.NaN) }
    var turning by remember { mutableStateOf(false) }
    var settle by remember { mutableStateOf<Job?>(null) }
    var held by remember { mutableStateOf<X14uMode?>(null) }
    var heldAt by remember { mutableFloatStateOf(0f) }
    // Those that make room for a carried mark slide to their new places.
    val shifts = remember { mutableStateMapOf<X14uMode, Float>() }

    val itemsNow by rememberUpdatedState(items)
    val centresNow by rememberUpdatedState(centres)
    val slotsNow by rememberUpdatedState(slots)
    val selectedNow by rememberUpdatedState(selected)
    val usableNow by rememberUpdatedState(usable)
    val selectNow by rememberUpdatedState(onSelect)
    val modesNow by rememberUpdatedState(modes)

    fun home(): Float = centresNow.getOrNull(selectedNow) ?: ((centresNow.firstOrNull() ?: 0f) + (centresNow.lastOrNull() ?: 0f)) / 2f
    fun turnHome() {
        settle?.cancel()
        turning = false
        settle = scope.launch { animate(view, home(), animationSpec = tween(200, easing = FastOutSlowInEasing)) { v, _ -> view = v } }
    }
    LaunchedEffect(selected, centres, held) {
        if (view.isNaN()) view = home() else if (!turning && held == null) turnHome()
    }
    // Turns to a mark and, at rest there, chooses it.
    fun turnTo(target: Int) {
        val to = centresNow.getOrNull(target) ?: return
        val item = itemsNow[target]
        settle?.cancel()
        turning = true
        // Dec 28 (user): the blur over Photo <-> Video comes with the tap; the mode follows when the dial rests, under it.
        PictureAim.to(if (target == selectedNow) null else item.mode == X14uMode.Video)
        settle = scope.launch {
            animate(view, to, animationSpec = tween(TURN_MS, easing = FastOutSlowInEasing)) { v, _ -> view = v }
            if (target != selectedNow) {
                haptics.selection()
                PictureAim.covered()
                selectNow(item)
                // The camera didn't take it: back to the mode it is in.
                delay(2_500)
                if (itemsNow.getOrNull(selectedNow) != item)
                    animate(view, home(), animationSpec = tween(200)) { v, _ -> view = v }
            }
            turning = false
        }
    }

    val halfDp = { width: Float -> with(density) { width / 2f - if (classic) (3.dp + DIAL_KNURL + 4.dp).toPx() else 4.dp.toPx() } }
    // The place along the dial under x (from the dial's middle).
    fun along(dx: Float, width: Float): Float {
        val half = halfDp(minOf(width, with(density) { DIAL_WIDTH.toPx() }))
        val radius = half / sin(DIAL_TURN)
        return view + radius * asin((dx / radius).coerceIn(-1f, 1f))
    }
    fun itemAt(at: Float): Int = centresNow.indices.firstOrNull { abs(centresNow[it] - at) <= slotsNow[it] / 2f } ?: -1
    fun widthOf(mode: X14uMode): Float = itemsNow.indices.filter { itemsNow[it].mode == mode }.sumOf { slotsNow[it].toDouble() }.toFloat()
    fun centreOf(mode: X14uMode): Float {
        val own = itemsNow.indices.filter { itemsNow[it].mode == mode }
        return if (own.isEmpty()) 0f else (centresNow[own.first()] - slotsNow[own.first()] / 2f + centresNow[own.last()] + slotsNow[own.last()] / 2f) / 2f
    }

    Box(
        modifier
            .fillMaxWidth()
            .testTag("x14u_mode_dial")
            .semantics {
                contentDescription = "Mode dial at ${items.getOrNull(selected)?.spoken ?: current.label}. Turn it, or tap a mode. Hold a mode and drag to move it."
                customActions = if (!enabled) emptyList() else items.indices.filter { it != selected && usable(it) }.map { i ->
                    CustomAccessibilityAction(items[i].spoken) { onSelect(items[i]); true }
                }
            }
            .pointerInput(enabled, classic) {
                if (!enabled) return@pointerInput
                val velocity = VelocityTracker()
                var mark = -1
                detectHorizontalDragGestures(
                    onDragStart = {
                        settle?.cancel()
                        turning = true
                        PictureAim.to(null)
                        velocity.resetTracking()
                        mark = dialNearest(centresNow, view, usableNow)
                    },
                    onDragEnd = {
                        // A quick turn runs on a little.
                        val at = view - velocity.calculateVelocity().x * .08f
                        val target = dialNearest(centresNow, at, usableNow)
                        if (target >= 0) turnTo(target) else turnHome()
                    },
                    onDragCancel = { turnHome() }
                ) { change, delta ->
                    change.consume()
                    velocity.addPosition(change.uptimeMillis, change.position)
                    view = (view - delta).coerceIn(centresNow.firstOrNull() ?: 0f, centresNow.lastOrNull() ?: 0f)
                    val now = dialNearest(centresNow, view, usableNow)
                    if (now != mark) {
                        mark = now
                        haptics.detent()
                    }
                }
            }
            .pointerInput(enabled, classic) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = { at ->
                    itemsNow.getOrNull(itemAt(along(at.x - size.width / 2f, size.width.toFloat())))
                        ?.let { PictureAim.touch(it.mode == X14uMode.Video) }
                }) { tap ->
                    val i = itemAt(along(tap.x - size.width / 2f, size.width.toFloat()))
                    if (i >= 0 && i != selectedNow && usableNow(i)) turnTo(i)
                }
            }
            .pointerInput(enabled, classic) {
                if (!enabled) return@pointerInput
                var x = 0f
                var grip = 0f
                detectDragGesturesAfterLongPress(
                    onDragStart = { start ->
                        val at = along(start.x - size.width / 2f, size.width.toFloat())
                        val mode = itemsNow.getOrNull(itemAt(at))?.mode
                        if (mode != null && modesNow.size > 1) {
                            settle?.cancel()
                            turning = false
                            x = start.x
                            grip = centreOf(mode) - at
                            heldAt = centreOf(mode)
                            held = mode
                            haptics.longPress()
                        }
                    },
                    onDragEnd = {
                        if (held != null && order != modesNow) X14uModeOrder.set(order)
                        held = null
                    },
                    onDragCancel = {
                        order = modesNow
                        held = null
                    }
                ) { change, amount ->
                    val mode = held
                    if (mode != null) {
                        change.consume()
                        x += amount.x
                        heldAt = along(x - size.width / 2f, size.width.toFloat()) + grip
                        val widths = order.associateWith { widthOf(it) }
                        val next = dialOrder(order, mode, heldAt) { widths.getValue(it) }
                        if (next != order) {
                            haptics.selection()
                            val before = order.zip(dialCentres(order.map { widths.getValue(it) })).toMap()
                            val after = next.zip(dialCentres(next.map { widths.getValue(it) })).toMap()
                            next.filter { it != mode && before[it] != after[it] }.forEach { m ->
                                val from = before.getValue(m) - after.getValue(m) + (shifts[m] ?: 0f)
                                shifts[m] = from
                                scope.launch { animate(from, 0f, animationSpec = tween(150)) { v, _ -> shifts[m] = v } }
                            }
                            order = next
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (handle) X14uModeHandle()
            Canvas(
                Modifier.widthIn(max = DIAL_WIDTH).fillMaxWidth().height(DIAL_HEIGHT)
                    .then(if (classic) Modifier.classicWindow(knurlWidth = DIAL_KNURL) else Modifier)
            ) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val half = halfDp(size.width)
                val radius = half / sin(DIAL_TURN)
                val ink = if (classic) ClassicColors.Engraved else Color.White
                val turn = if (orientation == Orientation.Landscape) DeviceLandscapeSide.turnDegrees else 0f
                val fade = 10.dp.toPx()
                val at = if (view.isNaN()) home() else view
                val heldShift = held?.let { heldAt - centreOf(it) } ?: 0f
                items.forEachIndexed { i, item ->
                    val mine = item.mode == held
                    val from = centres[i] - at + (if (mine) heldShift else shifts[item.mode] ?: 0f)
                    val angle = from / radius
                    if (abs(angle) >= PI / 2) return@forEachIndexed
                    val x = cx + radius * sin(angle)
                    val depth = cos(angle)
                    // At the index: lit and a little larger, coming on over half a mark.
                    val near = (1f - abs(from) / (slots[i] / 2f)).coerceIn(0f, 1f)
                    val lit = if (selected >= 0 || turning) (near * 2f).coerceAtMost(1f) else 0f
                    val k = (1f + (DIAL_LIT - 1f) * lit) * if (mine) 1.1f else 1f
                    val text = texts[i]
                    val reach = abs(x - cx) + text.size.width * depth * k / 2f - half
                    // Only what fits is printed; a mark turning past the end fades out.
                    val shown = (1f - reach / fade).coerceIn(0f, 1f)
                    if (shown <= 0f) return@forEachIndexed
                    val base = if (usable(i)) .9f * (.3f + .7f * depth) else .28f
                    val color = lerp(ink.copy(alpha = base), CaptureColors.Accent, lit)
                    withTransform({
                        scale(depth.coerceAtLeast(.3f) * k, k, Offset(x, cy))
                        if (item.letter && turn != 0f) rotate(turn, Offset(x, cy))
                    }) {
                        drawText(text, color = color.copy(alpha = color.alpha * shown * if (enabled) 1f else .3f),
                            topLeft = Offset(x - text.size.width / 2f, cy - text.size.height / 2f))
                    }
                }
                // The index: marks at the window's top and bottom, a dot in Minimal.
                val index = CaptureColors.Accent.copy(alpha = if (enabled) 1f else .3f)
                if (classic) {
                    val inset = 4.dp.toPx()
                    val mark = 4.dp.toPx()
                    drawLine(index, Offset(cx, inset), Offset(cx, inset + mark), 1.5.dp.toPx())
                    drawLine(index, Offset(cx, size.height - inset - mark), Offset(cx, size.height - inset), 1.5.dp.toPx())
                } else drawCircle(index, 2.dp.toPx(), Offset(cx, size.height - 3.dp.toPx()))
            }
        }
    }
}

@Composable
private fun X14uModeHandle() {
    Box(Modifier.size(20.dp, 3.dp).background(Color.White.copy(alpha = .3f), RoundedCornerShape(2.dp)))
    Spacer(Modifier.height(10.dp))
}

/**
 * A mode that isn't on the dial, opened from the Modes panel (Dec 26, user, as stock): its name in the dial's place and
 * a ✕ back to the mode used before. Landscape: the name upright in Minimal; in Classic and Bronze it stays along the
 * window, as the names on the dial.
 */
@Composable
internal fun X14uModeAway(mode: X14uMode, enabled: Boolean, orientation: Orientation, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    val upright = !classic && orientation == Orientation.Landscape
    Column(
        modifier.fillMaxSize().testTag("x14u_mode_away"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // The upright name needs the slot's height.
        if (!upright) X14uModeHandle()
        Box(
            Modifier.widthIn(max = DIAL_WIDTH).fillMaxWidth().height(if (upright) 72.dp else DIAL_HEIGHT)
                .then(if (classic) Modifier.classicWindow(knurlWidth = DIAL_KNURL) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // As wide as the ✕, so the name is in the middle.
                Spacer(Modifier.size(40.dp))
                Text(
                    mode.label, fontFamily = X14uFont, fontWeight = FontWeight.Medium, fontSize = dpText(if (upright) 15.5f else 17f),
                    maxLines = 1, softWrap = false, color = CaptureColors.Accent.copy(alpha = if (enabled) 1f else .4f),
                    modifier = if (upright) Modifier.uprightLayoutInLandscape(orientation) else Modifier
                )
                Box(
                    Modifier.size(40.dp)
                        .captureClickable(shape = CircleShape, enabled = enabled, role = Role.Button) {
                            haptics.selection()
                            onBack()
                        }
                        .semantics { contentDescription = "Leave ${mode.label}" }
                        .testTag("x14u_mode_away_close"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.size(24.dp).alpha(if (enabled) 1f else .4f).clip(CircleShape)
                            .then(
                                if (classic) Modifier.drawBehind { drawMetalPlate(Offset.Zero, size, ClassicColors.metal(0x2A)) }
                                else Modifier.background(Color(0xFF2A2622))
                            )
                            .border(1.dp, Color.White.copy(alpha = .22f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null,
                            tint = (if (classic) ClassicColors.Engraved else Color.White).copy(alpha = .92f), modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}
