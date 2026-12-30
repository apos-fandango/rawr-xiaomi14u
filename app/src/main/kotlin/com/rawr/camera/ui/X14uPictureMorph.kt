package com.rawr.camera.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
    private var progress by mutableFloatStateOf(1f)
    private var from by mutableStateOf(Rect.Zero)
    private var toVideo by mutableStateOf(false)

    private val target get() = if (toVideo) video else photo
    private val surface get() = if (surfaceVideo) video else photo

    /** Where the blurred picture is now. */
    val rect: Rect get() = if (running) lerp(from, target, progress) else surface

    suspend fun run(video: Boolean) {
        val start = rect
        progress = 0f
        from = start
        toVideo = video
        running = true
        covering = true
        if (start != target) steadily(MORPH_MS) {
            progress = FastOutSlowInEasing.transform(it)
            true
        }
        progress = 1f
    }

    /** The blurred picture stays where it is while the surface takes its new frame. */
    fun hold() {
        val now = rect
        progress = 0f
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
 * How far an animation of [ms] is, by the frames that were drawn: a frame that comes late counts as one step. Changing the
 * mode keeps the screen busy for 50 to 70 ms at a time; by the clock the growth jumped most of its way in such a gap
 * (user's recording, Dec 28).
 */
internal class SteadyClock(private val ms: Int) {
    private var last = 0L
    private var done = 0f

    fun at(frameNanos: Long): Float {
        if (last != 0L) done += ((frameNanos - last) / 1e6f).coerceIn(0f, STEP_MS)
        last = frameNanos
        return (done / ms).coerceAtMost(1f)
    }

    companion object {
        const val STEP_MS = 20f
    }
}

/** Runs [step] with 0..1 over [ms] ([SteadyClock]) until it returns false; true when it went all the way. */
internal suspend fun steadily(ms: Int, step: (Float) -> Boolean): Boolean {
    val clock = SteadyClock(ms)
    while (true) {
        val f = withFrameNanos { clock.at(it) }
        if (!step(f)) return false
        if (f >= 1f) return true
    }
}

/**
 * Photo <-> Video is about to be chosen (Dec 28, user: "The blur should be applied on btn press and then transition while
 * switching"). The blur used to wait for the mode, and the mode for the dial to come to rest: 0.22 s after the tap, the
 * last of it with the video's crop already in the photo's frame. Now the tap says where it goes, the blurred picture
 * comes on, and the mode changes under it.
 */
internal object PictureAim {
    /** The viewfinder answers (it can copy its picture and the blur isn't switched off). */
    var listening = false

    /** The mode the screen is in. */
    var isVideo = false

    /** A photo is still being made: Video doesn't come at once, so neither does the blur (Dec 30). */
    var waits = false

    /** Where it is about to go; null: nowhere, or it has got there. */
    var video by mutableStateOf<Boolean?>(null)
        private set

    /** The blurred picture is on the screen for it. */
    var shown = false

    /** A finger is down on something that would change it: the copy of the picture can be made already. */
    var touches by mutableIntStateOf(0)
        private set

    fun touch(toVideo: Boolean) {
        if (listening && toVideo != isVideo && !(toVideo && waits)) touches++
    }

    fun to(toVideo: Boolean?) {
        val next = toVideo?.takeIf { listening && it != isVideo && !(it && waits) }
        if (next == video) return
        shown = false
        video = next
    }

    /** Changes the mode with [change] once the blurred picture is on the screen, or at once where none comes. */
    fun before(scope: CoroutineScope, toVideo: Boolean, change: () -> Unit) {
        to(toVideo)
        if (video == null || shown) return change()
        scope.launch {
            covered()
            change()
        }
    }

    /** Waits until the blurred picture is on the screen, where one comes: the mode's own changes must not show through. */
    suspend fun covered() {
        if (video == null || shown) return
        withTimeoutOrNull(WAIT_MS) { while (video != null && !shown) withFrameNanos { } }
    }

    private const val WAIT_MS = 200L

    /** Not taken by the camera after this: the blurred picture goes again. */
    const val GIVE_UP_MS = 1_000L
}

/**
 * Video's room above the controls, in pixels: what the camera cut-out takes beyond the status bar's height, which the
 * padding round the layout keeps free also while the bar is hidden. (Until Dec 28 the padding followed the bar as it slid
 * away: the screen moved by up to 20 dp and back, and the camera's surface was resized twice more.)
 */
internal fun videoTopRoom(cutout: Int, statusBar: Int): Int = (cutout - statusBar).coerceAtLeast(0)
