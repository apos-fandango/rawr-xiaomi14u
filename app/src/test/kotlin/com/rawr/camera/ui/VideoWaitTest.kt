package com.rawr.camera.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.rawr.camera.architecture.CaptureAction
import com.rawr.camera.architecture.CaptureReducer
import com.rawr.camera.architecture.SetCaptureMode
import com.rawr.camera.architecture.TriggerCapture
import com.rawr.camera.fixtures.CaptureFixtures
import com.rawr.camera.model.CaptureMode
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.ControlSurfaceStyle
import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.LongExposureUiState
import com.rawr.camera.model.Orientation
import com.rawr.camera.registerComposeTestActivity
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Video chosen while a photo is being made (Dec 30). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h800dp-xhdpi")
class VideoWaitTest {
    init { registerComposeTestActivity() }

    @get:Rule val compose = createComposeRule()

    @After fun restore() { ClassicColors.bronze = false }

    private fun photo() = CaptureUiState(capabilities = CaptureFixtures.baseline(), captureMode = CaptureMode.Photo)

    @Test fun aPhotoIsInWorkUntilItsGpuPartIsDone() {
        val idle = photo().copy(stillGpuOpened = 4L, stillGpuDone = 4L)
        assertFalse(idle.photoInWork)
        assertTrue(idle.copy(stillPressesQueued = 1).photoInWork)
        assertTrue(idle.copy(stillGpuOpened = 5L).photoInWork)
        assertTrue(idle.copy(bracketHoldOpened = 1L).photoInWork)
        assertTrue(idle.copy(longExposure = LongExposureUiState(activeNs = 1_000_000_000L, startMs = 5L)).photoInWork)
    }

    @Test fun theWaitEndsWithEitherMode() {
        val waiting = photo().copy(videoPending = true)
        val video = CaptureReducer.reduce(waiting, SetCaptureMode(CaptureMode.Video))
        assertEquals(CaptureMode.Video to false, video.captureMode to video.videoPending)
        val stays = CaptureReducer.reduce(waiting, SetCaptureMode(CaptureMode.Photo))
        assertEquals(CaptureMode.Photo to false, stays.captureMode to stays.videoPending)
    }

    @Test fun theDialShowsVideoAndAPhotoModeEndsTheWait() {
        val waiting = photo().copy(videoPending = true)
        assertEquals(X14uMode.Video, shownX14uMode(waiting, currentX14uMode(waiting)))
        assertEquals(X14uMode.Photo, shownX14uMode(photo(), currentX14uMode(photo())))
        val sent = mutableListOf<CaptureAction>()
        // The letter Photo is on already, chosen again.
        val now = X14uDialItem(X14uMode.Photo, waiting.exposureControl.mode)
        X14uDialState.choose(now, X14uMode.Photo, waiting, { sent += it }, CaptureExtras())
        assertEquals(listOf<CaptureAction>(SetCaptureMode(CaptureMode.Photo)), sent)
        // Without a wait that is nothing to do.
        sent.clear()
        X14uDialState.choose(now, X14uMode.Photo, photo(), { sent += it }, CaptureExtras())
        assertTrue(sent.isEmpty(), "$sent")
    }

    @Test fun theMessageShowsAndTheShutterRests() {
        var view: View? = null
        var waiting by mutableStateOf(true)
        var style by mutableStateOf(ControlSurfaceStyle.Basic)
        val sent = mutableListOf<CaptureAction>()
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalControlSurfaceStyle provides style) {
                CaptureTheme {
                    Column(Modifier.fillMaxWidth().background(Color(0xFF3A3A38)).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        CaptureStatusNotice(LongExposureUiState(), holdActive = false, restoringPreview = false, stacked = true,
                            orientation = Orientation.Portrait, finishingPhoto = waiting)
                        X14uModeDial(listOf(X14uMode.Photo, X14uMode.Video), if (waiting) X14uMode.Video else X14uMode.Photo,
                            ExposureMode.Auto, ExposureMode.entries.toSet(), true, Orientation.Portrait, onSelect = {},
                            modifier = Modifier.height(79.dp), handle = true)
                        X14uRestingShutter(waiting) { Shutter(dispatch = { sent += it }, modifier = Modifier) }
                    }
                }
            }
        }
        compose.onNodeWithText("Finishing photo…").assertIsDisplayed()
        compose.onNodeWithTag("x14u_shutter_rest").performTouchInput { click(center) }
        compose.runOnIdle { assertTrue(sent.isEmpty(), "$sent") }
        for ((name, s, bronze) in listOf(Triple("min", ControlSurfaceStyle.Basic, false),
            Triple("cla", ControlSurfaceStyle.Classic, false), Triple("bro", ControlSurfaceStyle.Bronze, true))) {
            compose.runOnUiThread { ClassicColors.bronze = bronze; style = s }
            compose.waitForIdle()
            compose.runOnUiThread {
                val v = view!!
                val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(bitmap))
                val out = File("build/reports/ui-shots").apply { mkdirs() }
                File(out, "video-wait-$name.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            }
        }
        compose.runOnUiThread { waiting = false }
        compose.waitForIdle()
        compose.onNodeWithTag("x14u_shutter_rest").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(listOf<CaptureAction>(TriggerCapture), sent) }
    }
}
