package com.rawr.camera.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.rawr.camera.registerComposeTestActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Photo <-> Video: the blurred picture grows and shrinks between the two frames, and the screen stays where it is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h800dp-mdpi")
class PictureMorphTest {
    init { registerComposeTestActivity() }

    @get:Rule val compose = createComposeRule()
    private val photo = Rect(10f, 80f, 310f, 480f)
    private val video = Rect(10f, 40f, 310f, 573f)

    @Test fun growsToTheVideoFrameAndShrinksBack() {
        val morph = PictureMorph().also { it.photo = photo; it.video = video }
        var toVideo by mutableStateOf<Boolean?>(null)
        var at = Rect.Zero
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LaunchedEffect(toVideo) { toVideo?.let { morph.run(it) } }
            Box(Modifier.size(400.dp, 700.dp)) {
                Box(morph.placeInLayout) { Box(Modifier.matchParentSize().onGloballyPositioned { at = morph.rect }) }
            }
        }
        compose.mainClock.advanceTimeBy(50)
        assertEquals(photo, morph.rect)
        toVideo = true
        compose.mainClock.advanceTimeBy(160)
        assertTrue(morph.running && morph.covering)
        assertTrue(at.height > photo.height + 5 && at.height < video.height - 5, "$at")
        assertTrue(at.top < photo.top && at.bottom > photo.bottom, "$at")
        compose.mainClock.advanceTimeBy(400)
        assertEquals(video, morph.rect)
        morph.surfaceVideo = true
        morph.end()
        compose.mainClock.advanceTimeBy(50)
        assertFalse(morph.running || morph.covering)
        assertEquals(video, morph.rect)
        toVideo = false
        compose.mainClock.advanceTimeBy(160)
        assertTrue(at.height < video.height - 5 && at.height > photo.height + 5, "$at")
        compose.mainClock.advanceTimeBy(400)
        assertEquals(photo, morph.rect)
    }

    @Test fun videoTakesTheRoomTheStatusBarLeaves() {
        // As the bar slides away the padding around the layout shrinks and the room in it grows: together the same.
        for (shown in listOf(98, 60, 20, 0)) assertEquals(98, shown + videoTopRoom(cutout = 96, statusBar = 98, shown = shown))
        assertEquals(0, videoTopRoom(cutout = 0, statusBar = 0, shown = 0))
        assertEquals(0, videoTopRoom(cutout = 60, statusBar = 60, shown = 98))
    }
}
