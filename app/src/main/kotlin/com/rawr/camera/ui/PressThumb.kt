package com.rawr.camera.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.Orientation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * X14U (Dec 25, user: merges feel slow to save): the viewfinder's picture on the thumbnail from the press until the photo
 * is saved (2.4 to 4 s for a merge), as phone cameras do. With several photos on the way it is the newest press's, until
 * the last of them is in.
 */
internal class PressThumb {
    var picture by mutableStateOf<Bitmap?>(null)
        private set
    /** Photos pressed and not shown yet. */
    var waiting by mutableIntStateOf(0)
        private set
    private var openAskedAt = 0L

    fun pressed() {
        waiting += 1
        openAskedAt = 0L
    }

    fun show(bitmap: Bitmap) {
        if (waiting > 0) picture = bitmap
    }

    /** A new photo is on the thumbnail. True when a tap asked to open it (within the last [OPEN_WAIT_MS]). */
    fun photoShown(): Boolean {
        if (waiting == 0) return false
        waiting -= 1
        if (waiting > 0) return false
        picture = null
        val open = openAskedAt != 0L && android.os.SystemClock.uptimeMillis() - openAskedAt < OPEN_WAIT_MS
        openAskedAt = 0L
        return open
    }

    fun openWhenReady() {
        openAskedAt = android.os.SystemClock.uptimeMillis()
    }

    fun clear() {
        waiting = 0
        picture = null
        openAskedAt = 0L
    }

    private companion object {
        const val OPEN_WAIT_MS = 8_000L
    }
}

@Composable
internal fun rememberPressThumb(state: CaptureUiState, snapshot: (((Bitmap?) -> Unit) -> Unit)?): PressThumb {
    val thumb = remember { PressThumb() }
    val seen = remember { intArrayOf(state.capturePresses) }
    LaunchedEffect(state.capturePresses, snapshot == null) {
        if (snapshot == null) {
            seen[0] = state.capturePresses
            thumb.clear()
            return@LaunchedEffect
        }
        if (state.capturePresses == seen[0]) return@LaunchedEffect
        seen[0] = state.capturePresses
        thumb.pressed()
        // The thumbnail turns with the phone in landscape; its picture is turned back by the same angle.
        val turn = if (state.orientation == Orientation.Landscape) -DeviceLandscapeSide.turnDegrees else 0f
        val copied = CompletableDeferred<Bitmap?>()
        snapshot { copied.complete(it) }
        val full = withTimeoutOrNull(500L) { copied.await() } ?: return@LaunchedEffect
        withContext(Dispatchers.Default) { runCatching { thumbOf(full, turn) }.getOrNull() }?.let(thumb::show)
    }
    return thumb
}

/** The middle square at the thumbnail's size, turned by [degrees]. */
private fun thumbOf(full: Bitmap, degrees: Float): Bitmap {
    val side = minOf(full.width, full.height)
    val scale = 256f / side
    val matrix = Matrix().apply {
        postScale(scale, scale)
        if (degrees != 0f) postRotate(degrees)
    }
    return Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side, matrix, true)
}
