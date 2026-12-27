package com.rawr.camera.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt

/**
 * Photo <-> Video (Dec 27, user, after the stock app): the blurred picture grows from the photo's frame to the video's, or
 * shrinks back, instead of jumping there. The camera's surface takes its new size only while the blurred picture covers
 * it: after the growth, before the shrinking (a surface resized on every frame would restart its buffers each time).
 */
internal class PictureMorph {
    /** The two frames in the layout's pixels; set by every composition of the layout. */
    var photo: Rect = Rect.Zero
    var video: Rect = Rect.Zero

    /** The surface's frame now is the video's. */
    var surfaceVideo = false

    /** The blurred picture has a frame of its own ([rect]); from the change until it has faded. */
    var running by mutableStateOf(false)
        private set

    /** The surface's frame is painted over under the blurred picture; not while that fades. */
    var covering by mutableStateOf(false)
        private set
    private val progress = Animatable(1f)
    private var from by mutableStateOf(Rect.Zero)
    private var toVideo by mutableStateOf(false)

    private val target get() = if (toVideo) video else photo
    private val surface get() = if (surfaceVideo) video else photo

    /** Where the blurred picture is now. */
    val rect: Rect get() = if (running) lerp(from, target, progress.value) else surface

    suspend fun run(video: Boolean) {
        val start = rect
        progress.snapTo(0f)
        from = start
        toVideo = video
        running = true
        covering = true
        progress.animateTo(1f, tween(if (start == target) 0 else MORPH_MS, easing = FastOutSlowInEasing))
    }

    /** The blurred picture stays where it is while the surface takes its new frame. */
    suspend fun hold() {
        val now = rect
        progress.snapTo(0f)
        from = now
        running = true
        covering = true
    }

    /** Puts the content at [rect]; the parent is the surface's frame. */
    val place: Modifier = Modifier.layout { measurable, constraints ->
        val r = rect
        val s = surface
        val content = measurable.measure(
            Constraints.fixed(r.width.roundToInt().coerceAtLeast(0), r.height.roundToInt().coerceAtLeast(0))
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            content.place((r.left - s.left).roundToInt(), (r.top - s.top).roundToInt())
        }
    }

    /** The same for a parent that is the whole layout. */
    val placeInLayout: Modifier = Modifier.layout { measurable, constraints ->
        val r = rect
        val content = measurable.measure(
            Constraints.fixed(r.width.roundToInt().coerceAtLeast(0), r.height.roundToInt().coerceAtLeast(0))
        )
        layout(constraints.maxWidth, constraints.maxHeight) { content.place(r.left.roundToInt(), r.top.roundToInt()) }
    }

    /** Only what lies over the picture shows (the plates' glass; the parent is the whole layout). */
    val clip: Modifier = Modifier.drawWithContent {
        val r = rect
        clipRect(r.left, r.top, r.right, r.bottom) { this@drawWithContent.drawContent() }
    }

    fun uncover() {
        covering = false
    }

    fun end() {
        running = false
        covering = false
    }

    companion object {
        const val MORPH_MS = 280
    }
}

/**
 * Video's room above the controls, in pixels: the camera cut-out or the status bar, less what the padding around the
 * layout still takes ([shown]: the status bar as it slides away). So the screen stays where it is from the first frame;
 * it dropped by the bar's height and slid back up (user's recording, Dec 27).
 */
internal fun videoTopRoom(cutout: Int, statusBar: Int, shown: Int): Int = (maxOf(cutout, statusBar) - shown).coerceAtLeast(0)
