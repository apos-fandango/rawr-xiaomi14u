package com.rawr.camera.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.HoldExposure
import com.rawr.camera.architecture.LockFocusAt
import com.rawr.camera.architecture.Refocus
import com.rawr.camera.architecture.SetFocusMode
import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.FocusMode
import com.rawr.camera.model.NormalizedPoint

/** How long the hold outlasts the button after a shot taken from it: the last frames of the photo are still coming. */
internal const val HALF_HOLD_AFTER_SHOT_MS = 500L

/**
 * X14U (Dec 25, user: "behave and feel like a real camera"): the grip's half press. It focuses at the focus point and,
 * while held, keeps focus and exposure for recomposing; letting go gives both back. Focus uses AF-L's own path (scan,
 * then the lens held where it landed), so a focus that was AF returns to AF, and one that was AF-L or MF is left in
 * its mode. The EV dial still works while held.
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

    fun press(mode: FocusMode, target: NormalizedPoint, dispatch: CaptureDispatch) {
        // Pressed again right after a shot, before the last hold ended: focus again, still ours to give back.
        if (mode == FocusMode.Af || (on && lockedFocus)) {
            lockedFocus = true
            dispatch(LockFocusAt(target))
        } else {
            lockedFocus = false
            dispatch(Refocus)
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
