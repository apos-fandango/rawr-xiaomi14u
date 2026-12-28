package com.rawr.camera.ui

import com.rawr.camera.architecture.CaptureAction
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.HoldExposure
import com.rawr.camera.architecture.LockFocusAt
import com.rawr.camera.architecture.LockFocusInPlace
import com.rawr.camera.architecture.SetFocusMode
import com.rawr.camera.model.FocusMode
import com.rawr.camera.model.NormalizedPoint
import com.rawr.camera.model.TargetStatus
import org.junit.Test
import kotlin.test.assertEquals

/** The grip's half press (Dec 28, user: the 3.2x at dusk): what focuses again and what stays. */
class HalfHoldTest {
    private val sent = mutableListOf<CaptureAction>()
    private val dispatch: CaptureDispatch = { sent += it }
    private val point = NormalizedPoint(.3f, .6f)
    private fun press(hold: X14uHalfHold, mode: FocusMode, status: TargetStatus): List<CaptureAction> {
        sent.clear()
        hold.press(mode, point, status, dispatch)
        return sent.toList()
    }

    @Test fun afFocusesAtThePoint() {
        for (status in listOf(TargetStatus.Hidden, TargetStatus.Settling, TargetStatus.Failed))
            assertEquals(listOf(LockFocusAt(point), HoldExposure(true)), press(X14uHalfHold(), FocusMode.Af, status))
    }

    @Test fun aFocusedTapIsKept() {
        val hold = X14uHalfHold()
        assertEquals(listOf(LockFocusInPlace, HoldExposure(true)), press(hold, FocusMode.Af, TargetStatus.Settled))
        // Pressed again before the hold ended: focus again.
        assertEquals(listOf(LockFocusAt(point), HoldExposure(true)), press(hold, FocusMode.AfLock, TargetStatus.Settled))
        sent.clear()
        hold.end(FocusMode.AfLock, dispatch)
        assertEquals(listOf(HoldExposure(false), SetFocusMode(FocusMode.Af)), sent.toList())
    }

    @Test fun manualFocusAndTheLockStay() {
        for (mode in listOf(FocusMode.Mf, FocusMode.AfLock)) {
            val hold = X14uHalfHold()
            assertEquals(listOf<CaptureAction>(HoldExposure(true)), press(hold, mode, TargetStatus.Settled))
            sent.clear()
            hold.end(mode, dispatch)
            assertEquals(listOf<CaptureAction>(HoldExposure(false)), sent.toList())
        }
    }
}
