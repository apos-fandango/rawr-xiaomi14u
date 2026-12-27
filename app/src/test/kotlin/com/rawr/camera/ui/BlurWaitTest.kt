package com.rawr.camera.ui

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The blur over a camera start stays until Rawr's own exposure runs. Frames every 32 ms, looked at every 16 ms. */
class BlurWaitTest {
    /** When it lets go. The old session runs until [oldUntil], the new one from [newFrom], settled from [settledFrom]. */
    private fun letsGo(wait: BlurWait, oldUntil: Long, newFrom: Long, settledFrom: Long, frameMs: Long = 32L): Long {
        var frames = 100L
        var settled = 50L
        for (t in 16L..10_000L step 16L) {
            if (t % frameMs == 0L) {
                if (t <= oldUntil) { frames++; settled++ }
                if (t >= newFrom) { frames++; if (t >= settledFrom) settled++ }
            }
            if (wait.over(t, frames, settled)) return t
        }
        return -1L
    }

    @Test
    fun waitsForRawrsExposureAfterAStart() {
        // Back in the app: first frame at 0.7 s on the camera's exposure, Rawr's in the picture from 0.9 s.
        val t = letsGo(BlurWait(0L, 100L, false), oldUntil = 0L, newFrom = 704L, settledFrom = 896L)
        assertTrue(t in 896L + 7 * 32L..896L + 9 * 32L, "$t")
    }

    @Test
    fun aLensChangeOnACarriedExposureTakesFourFrames() {
        val t = letsGo(BlurWait(0L, 100L, true, need = 4L), oldUntil = 96L, newFrom = 800L, settledFrom = 800L)
        assertTrue(t in 800L + 3 * 32L..800L + 5 * 32L, "$t")
    }

    @Test
    fun letsGoWhenItNeverSettles() {
        val t = letsGo(BlurWait(0L, 100L, false), oldUntil = 0L, newFrom = 704L, settledFrom = Long.MAX_VALUE)
        assertTrue(t in 704L + BlurWait.AFTER_FRAMES_MS..704L + BlurWait.AFTER_FRAMES_MS + 16L, "$t")
        assertTrue(letsGo(BlurWait(0L, 100L, false), 0L, Long.MAX_VALUE, Long.MAX_VALUE) in BlurWait.LIMIT_MS..BlurWait.LIMIT_MS + 16L)
    }

    @Test
    fun letsGoWhenPhotoToVideoDoesNotRestart() {
        assertEquals(400L, letsGo(BlurWait(0L, 100L, true, 400L), Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE))
    }

    /** Another frame rate: what [StopWatch] says, and when, with frames every 42 ms (24 fps) up to [until]. */
    private fun rateChange(until: Long): Pair<Boolean, Long> {
        val watch = StopWatch(0L, 0L)
        for (t in 16L..5_000L step 16L) watch.stopped(t, minOf(t, until) / 42L)?.let { return it to t }
        error("never")
    }

    @Test
    fun aRateChangeIsCoveredOnlyWhenTheCameraRestarts() {
        val (stopped, at) = rateChange(until = 210L)
        assertTrue(stopped && at in 210L + StopWatch.STOP_MS..210L + StopWatch.STOP_MS + 32L, "$at")
        assertEquals(false, rateChange(until = Long.MAX_VALUE).first)
    }
}
