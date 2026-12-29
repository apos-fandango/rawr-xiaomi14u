package com.rawr.camera.ui

import com.rawr.camera.model.FocusMode
import com.rawr.camera.model.FocusUiState
import com.rawr.camera.model.TargetStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TapHoldTest {
    @Test
    fun countsWholeSecondsDownToOne() {
        assertEquals("10s", tapHoldText(20_000L, 10_000L))
        assertEquals("10s", tapHoldText(20_000L, 10_999L))
        assertEquals("9s", tapHoldText(20_000L, 11_000L))
        assertEquals("1s", tapHoldText(20_000L, 19_999L))
        assertEquals("1s", tapHoldText(20_000L, 20_300L))
    }

    @Test
    fun untilNextTapReadsTapAndNoHoldReadsNothing() {
        assertEquals("TAP", tapHoldText(-1L, 5L))
        assertNull(tapHoldText(0L, 5L))
    }

    @Test
    fun onlyAnAfTapInPlayIsHeld() {
        val held = FocusUiState(mode = FocusMode.Af, status = TargetStatus.Settled, holdEndMs = -1L)
        assertEquals(-1L, heldUntil(held))
        assertEquals(0L, heldUntil(held.copy(status = TargetStatus.Hidden)))
        assertEquals(0L, heldUntil(held.copy(mode = FocusMode.AfLock)))
        assertEquals(0L, heldUntil(held.copy(mode = FocusMode.Mf)))
    }
}
