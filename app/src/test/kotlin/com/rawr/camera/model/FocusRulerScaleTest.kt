package com.rawr.camera.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRulerScaleTest {
    private fun capability(minimum: Float, infinity: Float) =
        ManualFocusCapability(supported = true, minimumFocusDistance = minimum, infinityDiopters = infinity)

    @Test
    fun `the ruler runs from the closest distance to the lens's own infinity`() {
        for ((minimum, infinity) in listOf(6.667f to .5f, 6.667f to 0f, 10f to 0f, 3.333f to 0f)) {
            val c = capability(minimum, infinity)
            val scale = FocusRulerScale(c, 150)
            assertEquals(minimum, scale.diopters(0), 1e-4f)
            assertEquals(infinity, scale.diopters(150), 1e-6f)
            assertEquals(0f, scale.normalized(0), 1e-6f)
            assertEquals(c.infinityNormalized, scale.normalized(150), 0f)
            assertEquals(infinity, (1f - scale.normalized(150)) * minimum, 1e-4f)
            for (i in 0..150) assertEquals(i, scale.indexOf(scale.normalized(i)))
            for (i in 1..150) assertTrue(scale.normalized(i) > scale.normalized(i - 1))
            // A value set past it before (0 D) sits at the end.
            assertEquals(150, scale.indexOf(1f))
        }
    }

    @Test
    fun `the 1x shows true distances`() {
        val c = capability(6.667f, MAIN_LENS_INFINITY_D)
        // The user's taps (Dec 29): 30 cm read 28 cm, 1 m 0.67 m, 2 m 0.88 m; far subjects 0.38 to 0.49 D.
        assertEquals(.3f, 1f / c.trueDiopters(1f / .28f), .003f)
        assertEquals(1f, 1f / c.trueDiopters(1f / .67f), .03f)
        assertEquals(1.6f, 1f / c.trueDiopters(1f / .88f), .05f)
        for (far in listOf(.376f, .414f, .471f, .486f, .5208f)) assertEquals(0f, c.trueDiopters(far), 0f)
        assertEquals(6.667f, c.trueDiopters(6.667f), 0f)
        for (i in 1..150) FocusRulerScale(c, 150).let { assertTrue(c.trueDiopters(it.diopters(i)) < c.trueDiopters(it.diopters(i - 1)) || c.trueDiopters(it.diopters(i)) == 0f) }
        // A true scale is left alone.
        assertEquals(1.5f, capability(10f, 0f).trueDiopters(1.5f), 0f)
    }

    @Test
    fun `only the X14U's main lens has its infinity elsewhere`() {
        for (lens in listOf("1x", "2x", "35mm", "Night")) for (camera in listOf("0", "2"))
            assertEquals(MAIN_LENS_INFINITY_D, mainLensInfinityDiopters("aurora", camera, lens), 0f)
        assertEquals(0f, mainLensInfinityDiopters("aurora", "0", "0.5x"), 0f)
        assertEquals(0f, mainLensInfinityDiopters("aurora", "4", "3.2x"), 0f)
        assertEquals(0f, mainLensInfinityDiopters("aurora", "5", "5x"), 0f)
        assertEquals(0f, mainLensInfinityDiopters("shennong", "0", "1x"), 0f)
        assertEquals(1f, capability(0f, 0f).infinityNormalized, 0f)
    }
}
