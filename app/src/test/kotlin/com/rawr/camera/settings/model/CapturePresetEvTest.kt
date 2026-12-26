package com.rawr.camera.settings.model

import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.WhiteBalanceMode
import com.rawr.camera.settings.architecture.editActiveProfileTone
import com.rawr.camera.settings.fixtures.SettingsFixtures
import kotlin.test.*

/** Dec 26: a preset's EV is a value of its own: kept as saved, never added to or left over from the one before. */
class CapturePresetEvTest {
    private fun rextone() = SettingsFixtures.initialState().values.copy(lookEngineEnabled = true).withLookLibraryReady()
    private fun SettingsValues.manualEv(ev: Float) = editActiveProfileTone { it.copy(renderExposure = ev) }
    private fun preset(e: PresetExposure) = CapturePreset("p1", "Test", setOf(PresetGroup.Exposure), "{}", PresetCamera(exposure = e))

    @Test fun bothEvsSurviveSaving() {
        val auto = preset(PresetExposure(ExposureMode.Auto.name, "ss:1", "iso:50", "ev:-6", "A · EV -1"))
        val manual = preset(PresetExposure(ExposureMode.Manual.name, "ss:1", "iso:50", "ev:0", "M", renderEvTenths = -7))
        val list = listOf(auto, manual.copy(id = "p2"))
        assertEquals(list, CapturePreset.decodeList(CapturePreset.encodeList(list)))
    }

    @Test fun aLookDoesNotBringAnEv() {
        val saved = rextone().manualEv(1f)
        val now = rextone().manualEv(-.5f)
        val applied = now.withPresetGroups(saved, setOf(PresetGroup.Look))
        assertEquals(-.5f, applied.activeProfileTone().renderExposure)
    }

    @Test fun manualEvIsTheSameForEveryToneMapper() {
        val v = rextone().manualEv(1f)
        assertEquals(1f, v.selectingLook(BuiltInLooks.AGX_RAWR_ID).activeProfileTone().renderExposure)
        val zero = v.selectingLook(BuiltInLooks.AGX_RAWR_ID).manualEv(0f)
        assertEquals(0f, zero.selectingLook(BuiltInLooks.NTRL_ID).activeProfileTone().renderExposure)
    }

    @Test fun anOlderManualPresetTakesItsEvFromItsSettings() {
        val snap = rextone().manualEv(.7f)
        val old = PresetCamera(exposure = PresetExposure(ExposureMode.Manual.name, "ss:1", "iso:50", "ev:0"))
        assertEquals(7, old.withRenderEvFrom(snap, true).exposure?.renderEvTenths)
        assertNull(old.withRenderEvFrom(snap, false).exposure?.renderEvTenths)
        val auto = PresetCamera(exposure = PresetExposure(ExposureMode.Auto.name, "", "", "ev:6"))
        assertEquals(auto, auto.withRenderEvFrom(snap, true))
        val set = old.copy(exposure = old.exposure?.copy(renderEvTenths = 0))
        assertEquals(set, set.withRenderEvFrom(snap, true))
    }

    @Test fun aBaselineWithoutCameraValuesGoesBackToAuto() {
        val c = PresetCamera().withBaselineDefaults()
        assertEquals(ExposureMode.Auto.name, c.exposure?.mode)
        assertEquals("", c.exposure?.evId)  // none saved: applied as EV 0
        assertEquals(WhiteBalanceMode.Auto.name, c.whiteBalance?.mode)
        assertEquals(0 to 0, c.whiteBalance?.shiftMg to c.whiteBalance?.shiftAb)
        assertNull(c.lens)
        // What was saved into P0 stays.
        val own = PresetCamera(exposure = PresetExposure(ExposureMode.ShutterPriority.name, "ss:1", "iso:50", "ev:3"))
        assertEquals(own.exposure, own.withBaselineDefaults().exposure)
    }
}
