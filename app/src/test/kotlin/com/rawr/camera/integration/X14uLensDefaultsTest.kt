package com.rawr.camera.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled X14U lens list (Dec 20): decodes, keeps the X14U options, carries no overrides or colour profiles. */
class X14uLensDefaultsTest {
    private val lenses = requireNotNull(DeviceLensDefaults.x14uLenses()) { "bundled X14U lens list missing" }

    @Test fun decodesEveryLensInOrder() {
        assertEquals(listOf("0.5x", "1x", "1xV", "2x", "3.2x", "5x", "Front", "50MP", "UW50MP", "3x50MP"), lenses.map { it.name })
    }

    @Test fun keepsTheX14uOptionsAndVideoLens() {
        val oneX = lenses.first { it.name == "1x" }
        assertEquals("1xV", oneX.videoLens)
        assertEquals(listOf("Aperture", "DCG", "50 mp"), oneX.options.map { it.name })
        val aperture = oneX.options.first { it.name == "Aperture" }
        assertEquals("f/1.63", aperture.choices[aperture.selected].label)
        assertEquals(33011, lenses.first { it.name == "50MP" }.session.opMode)
    }

    @Test fun startsCleanWithoutOverridesOrColourProfiles() {
        assertTrue(lenses.all { it.overrides.isEmpty() })
        assertTrue(lenses.all { it.image.availableDcps.isEmpty() })
        assertTrue(lenses.flatMap { it.options }.filter { it.toggle && it.name.equals("50 mp", true) }.all { it.selected == 0 })
    }
}
