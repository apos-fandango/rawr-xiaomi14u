package com.rawr.camera.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiddenUseTest {
    private val left = HiddenUse(wallMs = 1_000_000L, batteryPct = 62, onBatteryMs = 3_600_000L, awakeMs = 1_800_000L,
        cpuMs = 90_000L, wakeLockMs = 5_000L, sensorMs = 40_000L, serviceMs = 6_000L, pid = 100)

    @Test fun marksSurviveTheFile() {
        assertEquals(left, HiddenUse.decode(left.encode() + "\n"))
        assertNull(HiddenUse.decode(""))
        assertNull(HiddenUse.decode("1 2 3"))
        assertNull(HiddenUse.decode(left.encode().replace("62", "x")))
    }

    @Test fun aNightIsTheDifference() {
        val back = left.copy(wallMs = left.wallMs + 36_000_000L, batteryPct = 41, onBatteryMs = left.onBatteryMs + 36_000_000L,
            awakeMs = left.awakeMs + 3_000_000L, cpuMs = left.cpuMs + 12_300L, wakeLockMs = left.wakeLockMs + 500L, pid = 200)
        assertEquals("HIDDEN_USE hiddenMin=600.0 battery=62->41% onBatteryMin=600.0 phoneAwakeMin=50.0 rawrCpuS=12.3 " +
            "wakeLockS=0.5 sensorS=0.0 serviceS=0.0 closedMeanwhile=1 reset=0", HiddenUse.line(left, back))
    }

    @Test fun aFullChargeStartsTheCountersAgain() {
        val back = left.copy(wallMs = left.wallMs + 7_200_000L, batteryPct = 98, onBatteryMs = 600_000L, awakeMs = 60_000L,
            cpuMs = 2_000L, wakeLockMs = 0L, sensorMs = 0L, serviceMs = 0L)
        assertEquals("HIDDEN_USE hiddenMin=120.0 battery=62->98% onBatteryMin=10.0 phoneAwakeMin=1.0 rawrCpuS=2.0 " +
            "wakeLockS=0.0 sensorS=0.0 serviceS=0.0 closedMeanwhile=0 reset=1", HiddenUse.line(left, back))
    }

    @Test fun aGlanceElsewhereSaysNothing() {
        assertNull(HiddenUse.line(left, left.copy(wallMs = left.wallMs + 59_000L)))
    }
}
