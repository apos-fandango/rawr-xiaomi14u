package com.rawr.camera.settings.model

import com.rawr.camera.model.ExposureMode
import kotlin.test.*

class GripDialTest {
    private fun resolved(vararg dials: Pair<GripDialSlot, GripTarget>) =
        GripResolved(dials.toMap(), GripLever.LENS_STEPS, GripButton.Record, GripButton.Nothing, GripButton.Focus)

    @Test fun apertureOnlyWhereThereIsOne() {
        GripDialSlot.entries.forEach { slot -> assertEquals(slot.aperture, GripTarget.Aperture in slot.targets, slot.name) }
        assertEquals(setOf(GripDialSlot.AutoOn1x, GripDialSlot.On1x), GripDialSlot.entries.filter { it.aperture }.toSet())
        assertEquals(GripDialSlot.entries.toSet(), GripMode.entries.flatMap { GripDialSlot.of(it) }.toSet())
    }

    @Test fun theSettingFromBeforeCarriesOver() {
        // Anything but the aperture goes to every row.
        GripDialSlot.entries.forEach { assertEquals(GripTarget.WhiteBalance, it.from(GripTarget.WhiteBalance)) }
        val photo = GripDialSlot.of(GripMode.Photo).associateWith { it.from(GripTarget.Aperture) }
        assertEquals(listOf(GripTarget.Shutter, GripTarget.Shutter, GripTarget.Aperture, GripTarget.Ev, GripTarget.Iso), photo.values.toList())
        GripDialSlot.entries.forEach { assertTrue(it.from(GripTarget.Aperture) in it.targets) }
    }

    @Test fun inAItFollowsTheLens() {
        val r = resolved(GripDialSlot.AutoOn1x to GripTarget.Aperture, GripDialSlot.AutoElsewhere to GripTarget.Ev,
            GripDialSlot.Manual to GripTarget.Shutter)
        assertEquals(GripTarget.Aperture, r.dial(GripMode.Photo, ExposureMode.Auto, on1x = true, apertureFree = true))
        assertEquals(GripTarget.Ev, r.dial(GripMode.Photo, ExposureMode.Auto, on1x = false, apertureFree = false))
        assertEquals(GripTarget.Shutter, r.dial(GripMode.Photo, ExposureMode.Manual, on1x = true, apertureFree = true))
        // 50 MP holds the aperture: as on the other lenses.
        assertEquals(GripTarget.Ev, r.dial(GripMode.Photo, ExposureMode.Auto, on1x = true, apertureFree = false))
    }

    @Test fun aHeldApertureChangesNothingElse() {
        val r = resolved(GripDialSlot.On1x to GripTarget.Iso, GripDialSlot.Elsewhere to GripTarget.Ev)
        assertEquals(GripTarget.Iso, r.dial(GripMode.Video, ExposureMode.Auto, on1x = true, apertureFree = false))
        assertEquals(GripTarget.Ev, r.dial(GripMode.Video, ExposureMode.Manual, on1x = false, apertureFree = false))
    }
}
