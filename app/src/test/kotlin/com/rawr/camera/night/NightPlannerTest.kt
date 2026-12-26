package com.rawr.camera.night

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NightPlannerTest {
    @Test fun npfForTheOneX() {
        assertEquals(17.6, NightPlanner.ASTRO_NPF_S, 0.1)
    }

    @Test fun astroTakesEightSecondFramesForFourMinutes() {
        // Viewfinder at its 1/5 s cap and ISO 6400: EV100 about -3.
        val shot = NightPlanner.plan(NightPlan.Astro, 0, 1.63, 0.2, 6400)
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

    @Test fun nightAndMotionHaveTheirOwnPlans() {
        assertEquals(listOf(NightPlan.Astro, NightPlan.StarTrails), NightPlan.of(NightFamily.Sky))
        assertEquals(listOf(NightPlan.Smooth, NightPlan.Trails), NightPlan.of(NightFamily.Motion))
    }

    @Test fun smoothAtDuskSpreadsTheExposureOverLongFramesAtLowIso() {
        // Dusk: 1/30 s at ISO 800 (exposure 26.7) -> 1/2 s at ISO 50, 10 frames for 5 s.
        val shot = NightPlanner.plan(NightPlan.Smooth, 5, 1.63, 1.0 / 30, 800)
        assertEquals(0.5, shot.frameShutterS, 1e-9)
        assertEquals(50, shot.iso)
        assertEquals(10, shot.frames)
        assertTrue(!shot.tooBright)
    }

    @Test fun smoothKeepsFourFramesInShortLengths() {
        // Night street: 1/5 s at ISO 3200 (640) -> the longest frame would be 4 s, but 1 s leaves 4 frames of 1/4 s.
        val shot = NightPlanner.plan(NightPlan.Smooth, 1, 1.63, 0.2, 3200)
        assertEquals(0.25, shot.frameShutterS, 1e-9)
        assertEquals(4, shot.frames)
        assertTrue(shot.iso <= NightPlanner.MOTION_ISO_MAX)
    }

    @Test fun lightTrailsAtNightUseFramesUpToFourSeconds() {
        // 1/5 s at ISO 3200 -> 4 s at ISO 160; 20 s = 5 frames back to back.
        val shot = NightPlanner.plan(NightPlan.Trails, 20, 1.63, 0.2, 3200)
        assertEquals(4.0, shot.frameShutterS, 1e-9)
        assertEquals(160, shot.iso)
        assertEquals(5, shot.frames)
    }

    @Test fun lightTrailsInDaylightIsTooBright() {
        // 1/1000 s at ISO 50: 1/4 s would need ISO 0.2.
        val shot = NightPlanner.plan(NightPlan.Trails, 5, 1.63, 0.001, 50)
        assertTrue(shot.tooBright)
        assertEquals(0, shot.frames)
    }

    @Test fun smoothInDaylightStacksShortFramesFromTheViewfinder() {
        // Dec 12: 1/1000 s at ISO 50 stays 1/1000 s at ISO 50, 30 frames over about a second (30 fps).
        val shot = NightPlanner.plan(NightPlan.Smooth, 5, 1.63, 0.001, 50)
        assertTrue(!shot.tooBright)
        assertEquals(0.001, shot.frameShutterS, 1e-9)
        assertEquals(50, shot.iso)
        assertEquals(NightPlanner.MAX_FRAMES, shot.frames)
        assertEquals(1.0, shot.totalS, 1e-6)
        // Brighter than 1/5 s allows but darker than 1/4 s: frames up to 1/5 s, the count fills the LENGTH.
        val dim = NightPlanner.plan(NightPlan.Smooth, 2, 1.63, 0.01, 1000)  // longest 0.2 s at ISO 50
        assertTrue(!dim.tooBright)
        assertEquals(0.2, dim.frameShutterS, 1e-9)
        assertEquals(10, dim.frames)
        // Both are taken in the hand (lined up before averaging); a tripod Smooth's longer frames are not.
        assertTrue(shot.handheld && dim.handheld)
        assertTrue(!NightPlanner.plan(NightPlan.Smooth, 5, 1.63, 1.0 / 30, 800).handheld)
    }

    @Test fun longSmoothIsCappedAtTheBurstLimit() {
        // 30 s at 1/2 s frames would be 60: 30 frames (15 s).
        val shot = NightPlanner.plan(NightPlan.Smooth, 30, 1.63, 1.0 / 30, 800)
        assertEquals(NightPlanner.MAX_FRAMES, shot.frames)
    }

    @Test fun motionDefaultsAndChoices() {
        assertEquals(5, NightPlanner.defaultTime(NightPlan.Smooth))
        assertEquals(20, NightPlanner.defaultTime(NightPlan.Trails))
        assertTrue(5 in NightPlanner.times(NightPlan.Smooth) && 60 in NightPlanner.times(NightPlan.Trails))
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
        assertEquals("1/3", NightPlanner.shutterLabel(1.0 / 3.0))
        assertEquals("0.6\"", NightPlanner.shutterLabel(0.6))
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

    @Test
    fun astroRefusesALitRoom() {
        // Dec 10 wall test: probe at 0.2 s ISO 816, key +3.5 EV over clip: even 0.25 s at the lowest ISO clips.
        val shot = NightPlanner.plan(NightPlan.Astro, 30, 1.63, 0.04, 109)
        val (out, level) = NightPlanner.astroForProbe(shot, 30, 0.2, 816.0, 3.53)
        assertTrue(out.tooBright)
        assertTrue(level > NightPlanner.ASTRO_TOO_BRIGHT)
        // A dark sky (key -10 EV) is not refused.
        val (dark, _) = NightPlanner.astroForProbe(shot, 30, 0.2, 816.0, -10.2)
        assertTrue(!dark.tooBright)
    }

    @Test
    fun starTrailsTakesTenSecondFramesForItsTimeOrUntilStopped() {
        val timed = NightPlanner.plan(NightPlan.StarTrails, 1200, 1.63, 1.0, 3200)
        assertEquals(10.0, timed.frameShutterS, 1e-9)
        assertEquals(800, timed.iso)
        assertEquals(120, timed.frames)
        val open = NightPlanner.plan(NightPlan.StarTrails, 0, 1.63, 1.0, 3200)
        assertEquals(0, open.frames)
        assertTrue(NightPlanner.shotLabel(open).startsWith("∞"))
        assertEquals(NightPlanner.STAR_TRAILS_DEFAULT_S, NightPlanner.defaultTime(NightPlan.StarTrails))
        assertTrue(0 in NightPlanner.times(NightPlan.StarTrails))
    }

    @Test
    fun starTrailsLowersTheIsoUnderABrightSkyAndKeepsTheFrame() {
        val shot = NightPlanner.plan(NightPlan.StarTrails, 1200, 1.63, 1.0, 3200)
        // The probe's key for a sky at this share of clip in a 10 s ISO 800 frame.
        fun key(share: Double) = kotlin.math.ln(share * 0.2 * 800 / (10.0 * 800)) / kotlin.math.ln(2.0)
        // A moonlit sky almost 4x over the target at ISO 800: ISO 200, still 10 s frames, the same time.
        val target = NightPlanner.STAR_TRAILS_ISO_TARGET
        val (out, level) = NightPlanner.astroForProbe(shot, 1200, 0.2, 800.0, key(target * 3.9))
        assertEquals(NightPlan.StarTrails, out.plan)
        assertEquals(10.0, out.frameShutterS, 1e-9)
        assertEquals(200, out.iso)
        assertEquals(120, out.frames)
        assertTrue(level <= target + 1e-9)
        // A dark sky, and one just at the target: as planned.
        assertEquals(shot, NightPlanner.astroForProbe(shot, 1200, 0.2, 800.0, key(target * 0.99)).first)
        // Past what the lowest ISO can do, up to the probe's own target: the frame stays 10 s.
        val (bright, share) = NightPlanner.astroForProbe(shot, 1200, 0.2, 800.0, key(0.6))
        assertEquals(50, bright.iso)
        assertEquals(10.0, bright.frameShutterS, 1e-9)
        assertTrue(share > target && share <= NightPlanner.ASTRO_SKY_TARGET)
        // Brighter still: shorter frames, the same time.
        val (dusk, _) = NightPlanner.astroForProbe(shot, 1200, 0.2, 800.0, key(3.2))
        assertEquals(50, dusk.iso)
        assertTrue(dusk.frameShutterS < 10.0 && dusk.frames > 120)
        // A lit room: too bright.
        val (lit, _) = NightPlanner.astroForProbe(shot, 1200, 0.2, 816.0, 3.53)
        assertTrue(lit.tooBright)
    }
}
