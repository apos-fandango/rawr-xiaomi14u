package com.rawr.camera.integration

import com.rawr.camera.architecture.CaptureAction
import com.rawr.camera.architecture.ClearAutofocus
import com.rawr.camera.architecture.FocusAt
import com.rawr.camera.architecture.SelectLens
import com.rawr.camera.architecture.SetFocusMode
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.FocusMode
import com.rawr.camera.model.NormalizedPoint
import com.rawr.camera.model.TargetStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * X14U Focus check (Dec 29, user's infinity test; Settings > Debug): with the phone still on a far subject, moves each
 * lens through known positions from near and from far, also past the end of its scale, and logs the sharpness of the
 * RAW middle at each (FOCUS_CHECK), with autofocus before and after. Takes no photos.
 */
class FocusCheck(
    private val state: () -> CaptureUiState,
    private val dispatch: (CaptureAction) -> Unit,
    /** 0 off, 1 the focus mode has the lens, 2 the lens goes to the distance (dioptres). */
    private val sweep: (Int, Float) -> Unit,
    private val restart: () -> Unit,
    /** The reading so far (JSON); a label writes it to the log. */
    private val reading: (String) -> String,
    private val status: (String?) -> Unit
) {
    suspend fun run(lenses: List<String>) {
        val lensBefore = state().selectedLensId
        val focusBefore = state().focus.mode
        try {
            status("Focus check…")
            var measured = 0
            for (lens in lenses) if (checkLens(lens)) measured++
            status(if (measured == lenses.size) "Focus check done · export the log" else "Focus check: $measured of ${lenses.size} lenses")
            restore(lensBefore, focusBefore)
            delay(5_000L)
        } finally {
            withContext(NonCancellable) {
                restore(lensBefore, focusBefore)
                status(null)
            }
        }
    }

    private suspend fun restore(lens: String, focus: FocusMode) {
        sweep(0, 0f)
        if (state().selectedLensId != lens) act(SelectLens(lens))
        if (state().focus.mode != focus) act(SetFocusMode(focus))
        if (focus == FocusMode.Af && state().focus.status != TargetStatus.Hidden) act(ClearAutofocus)
    }

    private suspend fun act(action: CaptureAction) = withContext(Dispatchers.Main) { dispatch(action) }

    private suspend fun waitFor(timeoutMs: Long, ready: () -> Boolean): Boolean = withTimeoutOrNull(timeoutMs) {
        while (!ready()) delay(30L)
        true
    } == true

    private fun frames() = JSONObject(reading("")).optInt("frames")

    /** A new reading of [FRAMES] frames, logged; null = the camera gave none. */
    private suspend fun measure(label: String): JSONObject? {
        restart()
        val got = waitFor(2_500L) { frames() >= FRAMES }
        val result = JSONObject(reading(label))
        return result.takeIf { got || it.optInt("frames") > 0 }
    }

    private suspend fun autofocus(label: String): JSONObject? {
        sweep(1, 0f)
        act(FocusAt(NormalizedPoint.Center))
        delay(200L)
        waitFor(5_000L) { state().focus.status.let { it == TargetStatus.Settled || it == TargetStatus.Failed } }
        delay(500L)
        return measure(label)
    }

    private suspend fun moveTo(diopters: Float, settleMs: Long) {
        sweep(2, diopters)
        delay(settleMs)
    }

    private suspend fun checkLens(lens: String): Boolean {
        status("Focus check · $lens")
        if (state().selectedLensId != lens) act(SelectLens(lens))
        if (state().focus.mode != FocusMode.Af) act(SetFocusMode(FocusMode.Af))
        sweep(1, 0f)
        // The lens's own camera may still be opening.
        delay(2_500L)
        restart()
        if (!waitFor(8_000L) { frames() >= 5 }) return false
        val af = autofocus("lens=$lens step=af_before") ?: return false
        val steps = focusCheckSteps(af.optString("camera"), af.optDouble("reported", -1.0).toFloat())
        act(ClearAutofocus)
        val total = steps.size * 2
        var done = 0
        for (fromNear in listOf(true, false)) {
            // Start well past the first position, so every one is reached moving the same way.
            val order = if (fromNear) steps.reversed() else steps
            moveTo(if (fromNear) order.first() + 1f else order.first() - .3f, 900L)
            for (d in order) {
                status("Focus check · $lens · ${++done} of $total")
                moveTo(d, SETTLE_MS)
                measure("lens=$lens step=${if (fromNear) "from_near" else "from_far"}")
            }
        }
        status("Focus check · $lens")
        autofocus("lens=$lens step=af_after")
        act(ClearAutofocus)
        return true
    }

    companion object {
        private const val FRAMES = 8
        private const val SETTLE_MS = 450L
    }
}

/** Settings asked for a Focus check; the capture screen takes it when it is back. */
object FocusCheckRequest {
    @Volatile private var pending = false

    fun ask() { pending = true }
    fun take(): Boolean = pending.also { pending = false }
}

/**
 * The positions of a check, dioptres, far to near: around infinity, with the distance autofocus reported among them.
 * The 3.2x and 5x (cameras 4, 5) lose focus over a few hundredths; the 1x reads far subjects at 0.4 to 0.7.
 */
internal fun focusCheckSteps(camera: String, autofocusDiopters: Float): List<Float> {
    val base = if (camera == "4" || camera == "5") {
        listOf(-.4f, -.3f, -.2f, -.15f, -.1f, -.05f, -.02f, 0f, .02f, .05f, .1f, .2f)
    } else {
        listOf(-.2f, 0f, .1f, .2f, .3f, .4f, .5f, .6f, .7f, .8f, 1f, 1.3f)
    }
    if (!autofocusDiopters.isFinite() || autofocusDiopters < 0f || autofocusDiopters > 2f) return base
    return if (base.any { kotlin.math.abs(it - autofocusDiopters) < .004f }) base else (base + autofocusDiopters).sorted()
}
