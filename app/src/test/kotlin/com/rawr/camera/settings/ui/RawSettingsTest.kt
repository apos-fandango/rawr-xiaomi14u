package com.rawr.camera.settings.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.rawr.camera.registerComposeTestActivity
import com.rawr.camera.settings.architecture.OpenSection
import com.rawr.camera.settings.architecture.SetHotPixelCleanup
import com.rawr.camera.settings.architecture.SetHotPixelStrength
import com.rawr.camera.settings.architecture.SetKeepBrightAreas
import com.rawr.camera.settings.architecture.SettingsAction
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.settings.fixtures.SettingsFixtures
import com.rawr.camera.settings.model.HotPixelStrength
import com.rawr.camera.settings.model.SettingsSection
import com.rawr.camera.settings.model.SettingsUiState
import com.rawr.camera.ui.CaptureTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** Settings → RAW, Learned pixels and the regrouped Image page (Dec 27). Pictures go to build/reports/ui-shots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xhdpi")
class RawSettingsTest {
    init { registerComposeTestActivity() }

    @get:Rule val compose = createComposeRule()
    private var view: View? = null
    private val sent = mutableListOf<SettingsAction>()

    private fun page(content: @Composable (SettingsUiState, SettingsDispatch) -> Unit) {
        compose.setContent {
            view = LocalView.current
            var state by remember { mutableStateOf(SettingsFixtures.initialState()) }
            CaptureTheme {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    content(state, SettingsDispatch { action ->
                        sent += action
                        if (action is SetHotPixelStrength) state = state.copy(values = state.values.copy(hotPixelStrength = action.strength))
                        if (action is SetHotPixelCleanup) state = state.copy(values = state.values.copy(hotPixelCleanup = action.enabled))
                    })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.runOnUiThread {
            val v = view!!
            val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bitmap))
            val out = File("build/reports/ui-shots").apply { mkdirs() }
            File(out, "$name.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        }
    }

    @Test fun rawPage() {
        page { state, dispatch -> DngSettings(state, dispatch) }
        shot("settings-raw")
        compose.onNodeWithText("High").performClick()
        compose.onNodeWithTag(SettingsTestTags.row("Dng", "hot_pixel_cleanup")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("High").assertDoesNotExist()  // no strength while it is off
        compose.onNodeWithTag(SettingsTestTags.row("Dng", "learned_pixels")).performClick()
        compose.runOnIdle {
            assertEquals(listOf(SetHotPixelStrength(HotPixelStrength.High), SetHotPixelCleanup(false),
                OpenSection(SettingsSection.HotPixels)), sent.toList())
        }
    }

    @Test fun learnedPixelsPage() {
        page { _, _ -> LearnedPixelSettings() }
        compose.onNodeWithTag("hot_pixels_none").assertExists()
        compose.onNodeWithTag("hot_pixels_learn").assertExists()
        shot("settings-learned")
    }

    @Test fun keepBrightAreas() {
        page { state, dispatch -> HighlightReconstructionSettings(state, dispatch) }
        val row = SettingsTestTags.row("Highlight Reconstruction", "keep_bright_areas")
        compose.onNodeWithTag(row).performScrollTo()
        compose.onNodeWithText("Needs Rextone looks").assertExists()
        compose.onNodeWithTag(row).performClick()
        compose.runOnIdle { assertEquals(emptyList<SettingsAction>(), sent.toList()) }
    }

    @Test fun keepBrightAreasWithLooks() {
        page { state, dispatch -> HighlightReconstructionSettings(
            state.copy(values = state.values.copy(lookEngineEnabled = true)), dispatch) }
        val row = SettingsTestTags.row("Highlight Reconstruction", "keep_bright_areas")
        compose.onNodeWithTag(row).performScrollTo()
        shot("settings-highlights")
        compose.onNodeWithTag(row).performClick()
        compose.runOnIdle { assertEquals(listOf<SettingsAction>(SetKeepBrightAreas(false)), sent.toList()) }
    }

    @Test fun imagePage() {
        page { state, dispatch -> ImageSettings(state, dispatch) }
        shot("settings-image")
    }
}
