package com.rawr.camera.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.HoldExposure
import com.rawr.camera.architecture.LockFocusAt
import com.rawr.camera.architecture.LockFocusInPlace
import com.rawr.camera.architecture.SetFocusMode
import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.FocusMode
import com.rawr.camera.model.NormalizedPoint
import com.rawr.camera.model.TargetStatus

/** How long the hold outlasts the button after a shot taken from it: the last frames of the photo are still coming. */
internal const val HALF_HOLD_AFTER_SHOT_MS = 500L

/**
 * X14U (Dec 25, user: "behave and feel like a real camera"): the grip's half press. It focuses at the focus point and,
 * while held, keeps focus and exposure for recomposing; letting go gives both back. Focus uses AF-L's own path (scan,
 * then the lens held where it landed), so a focus that was AF returns to AF, and one that was AF-L or MF is left in
 * its mode, untouched. Dec 28 (user, 3.2x at dusk): a tap that has just focused is kept too, not scanned again (the
 * second scan could land elsewhere), and MF and AF-L really stay (a half press refocused them; MF went back to AF).
 * The EV dial still works while held.
 */
internal class X14uHalfHold {
    var on by mutableStateOf(false)
        private set
    /** Counts up at each letting go; 0 while the button is down. */
    var releasedAt by mutableLongStateOf(0L)
        private set
    /** A photo was taken from this hold. */
    var shot = false
    private var lockedFocus by mutableStateOf(false)

    fun press(mode: FocusMode, target: NormalizedPoint, status: TargetStatus, dispatch: CaptureDispatch) {
        // Pressed again right after a shot, before the last hold ended: focus again, still ours to give back.
        when {
            on && lockedFocus -> dispatch(LockFocusAt(target))
            mode == FocusMode.Af -> {
                lockedFocus = true
                // In AF the box is settled only while a tap's focus is held.
                dispatch(if (status == TargetStatus.Settled) LockFocusInPlace else LockFocusAt(target))
            }
            else -> lockedFocus = false
        }
        shot = false
        releasedAt = 0L
        on = true
        dispatch(HoldExposure(true))
    }

    fun release() {
        if (on) releasedAt = System.nanoTime()
    }

    fun end(mode: FocusMode, dispatch: CaptureDispatch) {
        if (!on) return
        on = false
        releasedAt = 0L
        shot = false
        dispatch(HoldExposure(false))
        if (lockedFocus && mode == FocusMode.AfLock) dispatch(SetFocusMode(FocusMode.Af))
        lockedFocus = false
    }

    fun badges(mode: ExposureMode): List<String> = buildList {
        if (mode != ExposureMode.Manual) add("AE")
        if (lockedFocus) add("AF")
    }
}
