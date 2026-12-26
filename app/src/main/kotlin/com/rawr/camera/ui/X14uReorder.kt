package com.rawr.camera.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Long-press-and-drag reordering for a row of equal slots (the preset cards, the mode names; Nov 19).
 *
 * The finger is followed in screen coordinates. A card's own coordinates move under the finger when it is
 * translated and again when it changes place in the row, and drag amounts measured in them made the card jump
 * back and forth (the preset strip "glitched" when a card was moved). The card's place is worked out from where
 * the finger has taken it, so it never moves twice for one step. The cards it passes slide to their new places
 * (they jumped there in one frame; screen recording Nov 19).
 *
 * With [scroll] (Dec 26, user): a card taken to an end of the row scrolls it, faster the further it is taken, so it
 * goes from one end to the other in one go. Places are kept in the row's own coordinates, which scrolling leaves alone.
 */
internal class RowReorder<K : Any>(
    private val stepPx: Float,
    private val scope: CoroutineScope,
    private val minIndex: Int = 0,
    private val scroll: ScrollState? = null,
    /** The row's own margin before its first card, scrolled with the cards. */
    private val marginPx: Float = 0f
) {
    var dragging by mutableStateOf<K?>(null)
        private set
    private var finger by mutableFloatStateOf(0f)
    private var startFinger = 0f
    private var startSlot = 0f
    private var firstSlot = 0f
    private var startScroll = 0
    // The row's visible part, on the screen.
    private var viewLeft = 0f
    private var edgeScroll: Job? = null
    private val slots = HashMap<K, LayoutCoordinates>()
    // The cards that make room: where each was last laid out, and how far it is still drawn from its new place.
    private val lastX = HashMap<K, Float>()
    private val settle = mutableStateMapOf<K, Float>()
    private val settleJobs = HashMap<K, Job>()

    /** A card other than the dragged one moved to another slot: draw it from where it was and slide it home. */
    private fun placed(key: K, coordinates: LayoutCoordinates) {
        slots[key] = coordinates
        val x = coordinates.positionInParent().x
        val old = lastX.put(key, x)
        val moving = dragging
        // Only while a card is dragged; the row scrolling under it leaves x alone.
        if (old == null || moving == null || moving == key || abs(x - old) < 1f) return
        val start = (settle[key] ?: 0f) + old - x
        settle[key] = start
        settleJobs.remove(key)?.cancel()
        settleJobs[key] = scope.launch {
            Animatable(start).animateTo(0f, tween(170, easing = FastOutSlowInEasing)) { settle[key] = value }
            settle.remove(key)
        }
    }

    /** The dropped card glides from under the finger into its slot (it jumped there). */
    private fun glideHome(key: K) {
        val from = translation(key)
        dragging = null
        edgeScroll?.cancel()
        if (abs(from) < 1f) return
        settle[key] = from
        settleJobs.remove(key)?.cancel()
        settleJobs[key] = scope.launch {
            Animatable(from).animateTo(0f, tween(170, easing = FastOutSlowInEasing)) { settle[key] = value }
            settle.remove(key)
        }
    }

    /** The slot's place in the row (not on the screen). */
    private fun slotX(key: K): Float? = slots[key]?.takeIf { it.isAttached }?.positionInParent()?.x

    /** Where the finger, and the row scrolling under it, have taken the dragged card, in the row. */
    private fun draggedX(): Float = startSlot + (finger - startFinger) + ((scroll?.value ?: 0) - startScroll)

    /** Gives the dragged card the place it is over now. */
    private fun place(key: K, order: SnapshotStateList<K>, onMove: (from: Int, to: Int) -> Unit) {
        val to = ((draggedX() - firstSlot) / stepPx).roundToInt().coerceIn(minIndex, order.lastIndex)
        val from = order.indexOf(key)
        if (from >= minIndex && to != from) onMove(from, to)
    }

    /** While the card is held at an end of the row, the row scrolls that way, frame by frame. */
    private fun followEdges(key: K, order: SnapshotStateList<K>, onMove: (from: Int, to: Int) -> Unit) {
        val row = scroll ?: return
        edgeScroll?.cancel()
        edgeScroll = scope.launch {
            // Not before the card is really moved: one picked up at the end would run off at once.
            var moved = false
            var last = withFrameNanos { it }
            while (dragging == key) {
                val now = withFrameNanos { it }
                val seconds = ((now - last) / 1e9f).coerceAtMost(.05f)
                last = now
                moved = moved || abs(finger - startFinger) > stepPx * .08f
                if (!moved) continue
                val left = startSlot - startScroll + viewLeft + (finger - startFinger)
                val pull = rowEdgePull(left, left + stepPx, finger, viewLeft, viewLeft + row.viewportSize, stepPx)
                if (pull != 0f && row.dispatchRawDelta(pull * EDGE_CARDS_PER_SECOND * stepPx * seconds) != 0f) place(key, order, onMove)
            }
        }
    }

    /** How far [key]'s card is drawn from its slot: where the finger has taken it (0 unless it is dragged). */
    fun translation(key: K): Float {
        if (dragging != key) return settle[key] ?: 0f
        val now = slotX(key) ?: return 0f
        return draggedX() - now
    }

    /**
     * The slot's layout and its long-press drag. Put it before the card's graphicsLayer (so the translation doesn't
     * move the coordinates the finger is read in). [onMove] gets the place the card should take now.
     */
    fun Modifier.reorderSlot(
        key: K,
        enabled: Boolean,
        order: SnapshotStateList<K>,
        onStart: () -> Unit,
        onMove: (from: Int, to: Int) -> Unit,
        onEnd: () -> Unit,
        onCancel: () -> Unit
    ): Modifier = onGloballyPositioned { placed(key, it) }.then(
        if (!enabled) Modifier else Modifier.pointerInput(key) {
            detectDragGesturesAfterLongPress(
                onDragStart = { at ->
                    val c = slots[key]
                    if (c != null && c.isAttached) {
                        startSlot = c.positionInParent().x
                        startScroll = scroll?.value ?: 0
                        viewLeft = c.positionInRoot().x - startSlot + startScroll - marginPx
                        startFinger = c.localToRoot(Offset(at.x, 0f)).x
                        finger = startFinger
                        firstSlot = startSlot - order.indexOf(key) * stepPx
                        dragging = key
                        onStart()
                        followEdges(key, order, onMove)
                    }
                },
                onDrag = { change, _ ->
                    change.consume()
                    val c = slots[key]
                    if (dragging == key && c != null && c.isAttached) {
                        finger = c.localToRoot(Offset(change.position.x, 0f)).x
                        place(key, order, onMove)
                    }
                },
                onDragEnd = {
                    if (dragging == key) {
                        glideHome(key)
                        onEnd()
                    }
                },
                onDragCancel = {
                    if (dragging == key) {
                        glideHome(key)
                        onCancel()
                    }
                }
            )
        }
    )
}

/** The row's fastest scroll under a card held at its end. */
private const val EDGE_CARDS_PER_SECOND = 5f

/**
 * How hard a dragged card pulls at the ends of its row, -1 (towards the start) to 1: by how far the card hangs over the
 * end (half a card = all), or how close the finger is to it (a card held near its own edge hardly hangs over).
 */
internal fun rowEdgePull(cardLeft: Float, cardRight: Float, finger: Float, viewLeft: Float, viewRight: Float, step: Float): Float {
    if (step <= 0f || viewRight - viewLeft < step) return 0f
    val near = step * .3f
    val forward = maxOf((cardRight - viewRight) / (step * .5f), (finger - (viewRight - near)) / near).coerceIn(0f, 1f)
    val back = maxOf((viewLeft - cardLeft) / (step * .5f), (viewLeft + near - finger) / near).coerceIn(0f, 1f)
    return forward - back
}
