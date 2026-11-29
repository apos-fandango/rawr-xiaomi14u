package com.rawr.camera.settings.model

import com.rawr.camera.settings.preferences.ModeLookTestAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeLooksTest {
    private val base = SettingsCatalog.initialState().values.copy(x14uProUi = false)

    @Test
    fun switchingModeKeepsTheSettings() {
        val pro = base.copy(x14uProUi = true, filmSimEnabled = true, colorRenderProfile = ColorRenderProfile.AgX)
            .withModeLookSwitch(base)
        assertTrue(pro.filmSimEnabled)
        assertEquals(ColorRenderProfile.AgX, pro.colorRenderProfile)
        assertTrue(pro.x14uModeLooks.isEmpty())
        val video = base.copy(captureModeId = "video").withModeLookSwitch(base)
        assertEquals(ModeLooks.VIDEO, video.lookMode())
        assertTrue(video.x14uModeLooks.isEmpty())
    }

    @Test
    fun codecRoundTrips() {
        val look = base.copy(
            filmSimEnabled = true,
            colorRenderProfile = ColorRenderProfile.SRgb,
            srgbTone = ProfileTone(contrast = 12f, saturation = 1.2f),
            photoHighlightCompression = 80f,
            rawrAe = RawrAeSettings(metering = RawrMetering.entries.last(), nightLook = RawrNightLook.entries.last())
        ).modeLook()
        val looks = mapOf(ModeLooks.PRO to look)
        assertEquals(looks, ModeLookTestAccess.roundTrip(looks))
    }
}
