package com.rawr.camera.burst

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LongBurstTest {
    @Test
    fun aPackedFrameStandsForItsDng() {
        val dir = File.createTempFile("burst", "").apply { delete(); mkdirs() }
        try {
            val rraw = LongBurst.file(dir).apply { writeBytes(ByteArray(3000)) }
            val frames = LongBurst.frames(rraw, 300)
            assertEquals(300, frames.size)
            val last = frames.last()
            assertEquals(300, last.number)
            assertEquals("${dir.name}_300.dng", last.dng?.name)
            assertEquals(10L, last.view?.length())
            assertTrue(last.dng?.exists() == true)
            assertEquals("dng", last.dng?.extension)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun timedRunsAndBracketsAreNeverLong() {
        assertEquals(BurstFormat.Raw, BurstSettings.formatFor(BurstFormat.Long, long = false))
        assertEquals(BurstFormat.Long, BurstSettings.formatFor(BurstFormat.Long, long = true))
        assertEquals(BurstFormat.Jpeg, BurstSettings.formatFor(BurstFormat.Jpeg, long = false))
    }

    @Test
    fun everyLongSpeedDividesTheCamerasThirty() {
        BurstSettings.LONG_SPEEDS.forEach { assertEquals(0, 30 % it) }
    }
}
