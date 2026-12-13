package com.rawr.camera.burst

import org.junit.Assert.assertEquals
import org.junit.Test

class BracketSettingsTest {
    @Test fun framesSpreadEvenlyDarkestFirst() {
        val v = BracketSettings.Values(enabled = true, frames = 5, lowThirds = -6, highThirds = 6)
        assertEquals(listOf(-2.0, -1.0, 0.0, 1.0, 2.0), v.evs())
        assertEquals(1.0, v.stepEv, 1e-9)
    }

    @Test fun asymmetricRangeInThirds() {
        val v = BracketSettings.Values(enabled = true, frames = 3, lowThirds = -4, highThirds = 2)
        val evs = v.evs()
        assertEquals(-4 / 3.0, evs[0], 1e-9)
        assertEquals(-1 / 3.0, evs[1], 1e-9)
        assertEquals(2 / 3.0, evs[2], 1e-9)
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
        assertEquals("1.0", BracketSettings.stepLabel(1.0))
    }
}
