package com.rawr.camera.settings.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rawr.camera.registerComposeTestActivity
import com.rawr.camera.settings.architecture.PersistentSettingsController
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.settings.architecture.SettingsEditor
import com.rawr.camera.settings.model.AccentSettings
import com.rawr.camera.settings.model.SettingsCatalog
import com.rawr.camera.ui.CaptureTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * Settings → Control Style: with the accent on Style default the menu takes the new style's accent at once, with no
 * capture screen to set it (user, Dec 27). The style goes the app's way: controller, editor, accent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xhdpi")
class StyleAccentTest {
    init { registerComposeTestActivity() }

    @get:Rule val compose = createComposeRule()

    @After
    fun reset() {
        AccentSettings.select(AccentSettings.Choice.StyleDefault)
        AccentSettings.setStyle(com.rawr.camera.model.ControlSurfaceStyle.Basic)
    }

    @Test
    fun styleDefaultFollowsTheStyle() {
        val initial = SettingsCatalog.initialState()
        // As SettingsPreferencesStore makes it (the store itself needs the native lens list), loaded at once.
        val editor = SettingsEditor(initial.values, flowOf(initial.values), {}, CoroutineScope(Dispatchers.Unconfined),
            onChanged = { AccentSettings.setStyle(it.controlSurfaceStyle) })
        val controller = PersistentSettingsController(initial, initial.values, valuesEditor = editor)
        var menu = Color.Unspecified
        compose.setContent {
            val state by controller.state.collectAsState()
            CaptureTheme {
                menu = MaterialTheme.colorScheme.primary
                ControlStyleSettings(state, SettingsDispatch(controller::dispatch))
            }
        }
        for ((name, accent) in listOf("Classic" to 0xFFE8763E, "Bronze" to 0xFFFFC846, "Minimal" to 0xFFE06A61)) {
            compose.onNodeWithText(name).performClick()
            compose.waitForIdle()
            assertEquals(Color(accent), menu, name)
        }
        // A colour of one's own stays, whatever the style.
        compose.onNodeWithText("Ice blue").performClick()
        compose.onNodeWithText("Bronze").performClick()
        compose.waitForIdle()
        assertEquals(Color(0xFF78C8FF), menu)
        // Back on Style default: the colour of the style chosen meanwhile.
        compose.onNodeWithText("Style default").performClick()
        compose.waitForIdle()
        assertEquals(Color(0xFFFFC846), menu)
    }
}
