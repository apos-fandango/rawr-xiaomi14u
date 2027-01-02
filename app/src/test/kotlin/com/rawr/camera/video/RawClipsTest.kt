package com.rawr.camera.video

import org.junit.Assert.assertEquals
import org.junit.Test

class RawClipsTest {
    @Test
    fun picturesAreNeverSmallerThanAskedFor() {
        assertEquals(0, RrawReader.level(4096, 8192))
        assertEquals(0, RrawReader.level(4096, 4096))
        assertEquals(0, RrawReader.level(4096, 2049))
        assertEquals(1, RrawReader.level(4096, 1400))
        assertEquals(3, RrawReader.level(4096, 360))
        assertEquals(5, RrawReader.level(4096, 10))
    }

    @Test
    fun timesReadAsOnAPlayer() {
        assertEquals("0:31", RawClips.clock(31.4))
        assertEquals("1:12", RawClips.clock(72.0))
        assertEquals("0:14.7", RawClips.clock(14.7, tenths = true))
        assertEquals("1:02.0", RawClips.clock(62.04, tenths = true))
        assertEquals("1:00.0", RawClips.clock(59.96, tenths = true))
    }

    @Test
    fun theStripShowsAtMostSixtyPicturesFromTheWholeClip() {
        assertEquals(1, RawClips.stripStep(1))
        assertEquals(1, RawClips.stripStep(60))
        assertEquals(2, RawClips.stripStep(61))
        assertEquals(16, RawClips.stripStep(943))
    }

    @Test
    fun spaceForAConversion() {
        // 943 frames of 12 MP: the file's own size compressed, two bytes a pixel otherwise.
        assertEquals(8_000_000_000L, RawClips.needed(8_000_000_000L, 943, compressed = true))
        assertEquals(943L * 4096 * 3072 * 2, RawClips.needed(8_000_000_000L, 943, compressed = false))
    }
}
