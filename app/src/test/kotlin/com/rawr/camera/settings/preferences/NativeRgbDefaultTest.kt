package com.rawr.camera.settings.preferences

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.rawr.camera.settings.model.SettingsCatalog
import kotlin.test.*
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Rexture Native RGB on by default (Dec 30): older installs, presets and backups adopt it once, a later choice stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeRgbDefaultTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val defaults = SettingsCatalog.initialState().values
    private val codec = PresetSettingsCodec(app, defaults)
    private val off = defaults.copy(multiframeRextureNativeRgb = false)

    @Test fun startsOn() = assertTrue(defaults.multiframeRextureNativeRgb)

    @Test fun anOlderPresetTurnsItOnAndKeepsTheRest() {
        val kept = !defaults.multiframeChromaDenoise
        val saved = JSONObject(codec.encode(off.copy(multiframeChromaDenoise = kept)))
        saved.put("settings_schema_version", JSONObject().put("type", "int").put("value", 39))
        val v = assertNotNull(codec.decode(saved.toString(), defaults))
        assertTrue(v.multiframeRextureNativeRgb)
        assertEquals(kept, v.multiframeChromaDenoise)
    }

    @Test fun turnedOffAfterTheUpdateItStaysOff() {
        val v = assertNotNull(codec.decode(codec.encode(off), defaults))
        assertFalse(v.multiframeRextureNativeRgb)
    }
}
