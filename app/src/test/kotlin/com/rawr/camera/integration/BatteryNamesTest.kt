package com.rawr.camera.integration

import org.junit.Assert.assertEquals
import org.junit.Test

class BatteryNamesTest {
    @Test fun theLongestComesFirst() {
        val names = listOf(BatteryNames.Timed("short", 1_500L, 1), BatteryNames.Timed("never", 0L, 0), BatteryNames.Timed("night", 10_458_900L, 3))
        assertEquals("wake locks:\n  10458.9 s  x3  night\n  1.5 s  x1  short\n", BatteryNames.section("wake locks", names))
    }

    @Test fun nothingUsedSaysNothing() {
        assertEquals("", BatteryNames.section("jobs", listOf(BatteryNames.Timed("never", 0L, 0))))
    }
}
