package com.rawr.camera.settings.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rawr.camera.model.ControlSurfaceStyle
import com.rawr.camera.registerComposeTestActivity
import com.rawr.camera.settings.architecture.SetControlSurfaceStyle
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.settings.fixtures.SettingsFixtures
import com.rawr.camera.settings.model.AccentSettings
import com.rawr.camera.ui.CaptureColors
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** Settings → Control Style: with the accent on Style default the menu takes the new style's accent at once (user, Dec 27). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xhdpi")
class StyleAccentTest {
    init { registerComposeTestActivity() }

    @get:Rule val compose = createComposeRule()

    @After
    fun reset() {
        AccentSettings.select(AccentSettings.Choice.StyleDefault)
        CaptureColors.follow(ControlSurfaceStyle.Basic)
    }

    @Test
    fun styleDefaultFollowsTheStyle() {
        var menu = Color.Unspecified
        compose.setContent {
            var state by remember { mutableStateOf(SettingsFixtures.initialState()) }
            SettingsTheme(state) {
                menu = MaterialTheme.colorScheme.primary
                ControlStyleSettings(state, SettingsDispatch { action ->
                    if (action is SetControlSurfaceStyle) state = state.copy(values = state.values.copy(controlSurfaceStyle = action.style))
                })
            }
        }
        for ((name, accent) in listOf("Classic" to 0xFFE8763E, "Bronze" to 0xFFFFC846, "Minimal" to 0xFFE06A61)) {
            compose.onNodeWithText(name).performClick()
            compose.waitForIdle()
            // The capture screen behind still shows the style it had; the menu doesn't care.
            compose.runOnIdle { CaptureColors.follow(ControlSurfaceStyle.Basic) }
            compose.waitForIdle()
            assertEquals(Color(accent), menu, name)
        }
        // A colour of one's own stays, whatever the style.
        compose.onNodeWithText("Ice blue").performClick()
        compose.onNodeWithText("Bronze").performClick()
        compose.waitForIdle()
        assertEquals(Color(0xFF78C8FF), menu)
    }
}
