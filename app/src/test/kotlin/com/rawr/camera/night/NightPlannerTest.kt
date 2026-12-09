package com.rawr.camera.night

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NightPlannerTest {
    @Test fun npfForTheOneX() {
        assertEquals(17.6, NightPlanner.ASTRO_NPF_S, 0.1)
    }

    @Test fun darkSkyIsAstroWithFifteenSecondFrames() {
        // Viewfinder at its 1/5 s cap and ISO 6400: EV100 about -3.
        val shot = NightPlanner.plan(NightPlan.Auto, 0, 1.63, 0.2, 6400)
        assertEquals(NightPlan.Astro, shot.plan)
        assertEquals(8.0, shot.frameShutterS, 0.0)
        assertEquals(30, shot.frames)  // 4 min
        assertEquals(NightPlanner.ASTRO_ISO, shot.iso)
    }

    @Test fun astroIsoDoesNotFollowTheMeter() {
        val dim = NightPlanner.plan(NightPlan.Astro, 0, 1.63, 0.2, 1600)
        val dark = NightPlanner.plan(NightPlan.Astro, 0, 1.63, 0.2, 12800)
        assertEquals(NightPlanner.ASTRO_ISO, dim.iso)
        assertEquals(NightPlanner.ASTRO_ISO, dark.iso)
    }

    @Test fun cityNightIsLowLightAtLowIso() {
        // 1/10 s at ISO 800: EV100 about +2.
        val shot = NightPlanner.plan(NightPlan.Auto, 0, 1.63, 0.1, 800)
        assertEquals(NightPlan.LowLight, shot.plan)
        assertTrue(shot.iso <= 100)
        assertEquals(1.0, shot.frameShutterS, 0.0)  // 80 / 1 s → ISO 80
        assertEquals(NightPlanner.LOW_LIGHT_AUTO_FRAMES, shot.frames)
    }

    @Test fun timeChoiceSetsTheFrameCountWithinLimits() {
        // 6 min at 8 s frames would be 45: the burst limit (30) caps it (Dec 9: 8 s frames).
        val six = NightPlanner.plan(NightPlan.Astro, 360, 1.63, 0.2, 6400)
        assertEquals(NightPlanner.MAX_FRAMES, six.frames)
        val short = NightPlanner.plan(NightPlan.Astro, 30, 1.63, 0.2, 6400)
        assertEquals(NightPlanner.MIN_FRAMES, short.frames)
    }

    @Test fun labels() {
        assertEquals("15\"", NightPlanner.shutterLabel(15.0))
        assertEquals("1/4", NightPlanner.shutterLabel(0.25))
        assertEquals("4:00", NightPlanner.durationLabel(240.0))
    }

    @Test fun readoutLabelsParse() {
        assertEquals(1.0 / 30, NightPlanner.parseShutterLabel("1/30")!!, 1e-9)
        assertEquals(1.0 / 33000, NightPlanner.parseShutterLabel("1/33k")!!, 1e-12)
        assertEquals(0.8, NightPlanner.parseShutterLabel("0.8s")!!, 1e-9)
        assertEquals(15.0, NightPlanner.parseShutterLabel("15s")!!, 1e-9)
        assertEquals(null, NightPlanner.parseShutterLabel("180°"))
    }

    @Test fun shortTotalsReadInSeconds() {
        assertEquals("1.7 s", NightPlanner.durationLabel(1.7))
    }

    @Test
    fun astroProbeLeavesADarkSkyAlone() {
        val shot = NightPlanner.plan(NightPlan.Astro, 0, 1.63, 0.06, 3200)
        // A dark sky: 2.5% median at 8 s x 3200, seen in a 1/5 s x 12800 viewfinder frame (1/10 of the exposure).
        val key = kotlin.math.ln(0.0025) / kotlin.math.ln(2.0)
        val (out, predicted) = NightPlanner.astroForProbe(shot, 0, 0.2, 12800.0, key)
        assertEquals(shot, out)
        assertEquals(0.025, predicted, 0.001)
    }

    @Test
    fun astroProbeLowersIsoThenShutterForABrightSky() {
        val shot = NightPlanner.plan(NightPlan.Astro, 0, 1.63, 0.06, 3200)
        // Twilight: 6.4% at 8 s x 3200 -> ISO comes down, the shutter stays 8 s.
        val k1 = kotlin.math.ln(0.0064) / kotlin.math.ln(2.0)
        val (a, pa) = NightPlanner.astroForProbe(shot, 0, 0.2, 12800.0, k1)
        assertEquals(8.0, a.frameShutterS, 0.0)
        assertTrue(a.iso in 2000..2500)
        assertTrue(pa <= NightPlanner.ASTRO_SKY_TARGET + 1e-9)
        // Much brighter (moonlit / city): ISO down to 800, then shorter frames, more of them.
        val k2 = kotlin.math.ln(0.08) / kotlin.math.ln(2.0)
        val (b, pb) = NightPlanner.astroForProbe(shot, 120, 0.2, 12800.0, k2)
        assertEquals(800, b.iso)
        assertTrue(b.frameShutterS < 8.0)
        assertTrue(pb <= NightPlanner.ASTRO_SKY_TARGET + 1e-9)
        assertEquals((120 / b.frameShutterS).roundToInt().coerceIn(4, 30), b.frames)
    }
}
