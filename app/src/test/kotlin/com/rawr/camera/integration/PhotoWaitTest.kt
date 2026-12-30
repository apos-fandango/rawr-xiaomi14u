package com.rawr.camera.integration

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class PhotoWaitTest {
    @Test fun overOnceNothingIsLeft() {
        val wait = PhotoWait(5_000L)
        assertFalse(wait.over(working = true, holding = true, nowMs = 0L))
        assertFalse(wait.over(working = true, holding = false, nowMs = 60_000L), "a long merge has no limit")
        assertTrue(wait.over(working = false, holding = false, nowMs = 60_050L))
    }

    @Test fun aHoldThatNeverEndsCountsForItsLimitOnly() {
        val wait = PhotoWait(5_000L)
        assertFalse(wait.over(working = false, holding = true, nowMs = 1_000L))
        assertFalse(wait.over(working = false, holding = true, nowMs = 5_900L))
        // An exposure in between: the limit starts anew.
        assertFalse(wait.over(working = true, holding = true, nowMs = 5_950L))
        assertFalse(wait.over(working = false, holding = true, nowMs = 6_100L))
        assertTrue(wait.over(working = false, holding = true, nowMs = 11_100L))
    }
}
