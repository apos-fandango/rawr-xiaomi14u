package com.rawr.camera.burst

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BracketSettingsTest {
    @Test fun framesAtTheStepCentredOnTheMeter() {
        val v = BracketSettings.Values(enabled = true, frames = 5, stepThirds = 3)
        assertEquals(listOf(-2.0, -1.0, 0.0, 1.0, 2.0), v.evs())
    }

    @Test fun thirdStepsAndAShiftedSet() {
        val v = BracketSettings.Values(enabled = true, frames = 3, stepThirds = 2, centerThirds = -3)
        val evs = v.evs()
        assertEquals(-5 / 3.0, evs[0], 1e-9)
        assertEquals(-1.0, evs[1], 1e-9)
        assertEquals(-1 / 3.0, evs[2], 1e-9)
    }

    @Test fun fitsOnTheRuler() {
        assertTrue(BracketSettings.fits(9, 3))   // ±4 EV
        assertFalse(BracketSettings.fits(9, 4))
        assertTrue(BracketSettings.fits(3, 9))   // ±3 EV
        assertFalse(BracketSettings.fits(5, 9))
    }

    @Test fun shutterFollowsTheMeter() {
        val meter = 2_000_000L  // 1/500 s
        assertEquals(500_000L, BracketSettings.shutterNs(meter, -2.0))
        assertEquals(8_000_000L, BracketSettings.shutterNs(meter, 2.0))
    }

    @Test fun labels() {
        assertEquals("−2", BracketSettings.evLabel(-6))
        assertEquals("+1⅓", BracketSettings.evLabel(4))
        assertEquals("−⅔", BracketSettings.evLabel(-2))
        assertEquals("0", BracketSettings.evLabel(0))
        assertEquals("⅓", BracketSettings.stepLabel(1))
        assertEquals("1⅓", BracketSettings.stepLabel(4))
        assertEquals("3", BracketSettings.stepLabel(9))
    }
}
