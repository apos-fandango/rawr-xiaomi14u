package com.rawr.camera.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.rawr.camera.registerComposeTestActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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
        lateinit var scope: CoroutineScope
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            Box(Modifier.size(400.dp, 700.dp)) { Box(morph.placeInLayout) }
        }
        compose.mainClock.advanceTimeBy(50)
        assertEquals(photo, morph.rect)
        // Not through a state: one written here isn't seen by the composition while the clock stands still.
        scope.launch { morph.run(true) }
        compose.mainClock.advanceTimeBy(160)
        assertTrue(morph.running && morph.covering)
        val growing = morph.rect
        assertTrue(growing.height > photo.height + 5 && growing.height < video.height - 5, "$growing")
        assertTrue(growing.top < photo.top && growing.bottom > photo.bottom, "$growing")
        compose.mainClock.advanceTimeBy(400)
        assertEquals(video, morph.rect)
        morph.surfaceVideo = true
        morph.end()
        assertFalse(morph.running || morph.covering)
        assertEquals(video, morph.rect)
        scope.launch { morph.run(false) }
        compose.mainClock.advanceTimeBy(160)
        val shrinking = morph.rect
        assertTrue(shrinking.height < video.height - 5 && shrinking.height > photo.height + 5, "$shrinking")
        compose.mainClock.advanceTimeBy(400)
        assertEquals(photo, morph.rect)
    }

    @Test fun aLateFrameIsOneStep() {
        val clock = SteadyClock(280)
        fun ms(n: Int) = 1_000_000_000L + n * 1_000_000L
        assertEquals(0f, clock.at(ms(0)))
        assertEquals(16f / 280f, clock.at(ms(16)), 1e-4f)
        // 200 ms without a frame: not most of the way at once.
        assertEquals(36f / 280f, clock.at(ms(216)), 1e-4f)
        var at = 0f
        var t = 216
        while (at < 1f) { t += 16; at = clock.at(ms(t)) }
        assertTrue(t in 216 + 230..216 + 270, "$t")
    }

    @Test fun theTapAimsAtTheOtherModeOnly() {
        try {
            PictureAim.listening = true
            PictureAim.isVideo = false
            PictureAim.to(false)
            assertEquals(null, PictureAim.video)
            PictureAim.to(true)
            assertEquals(true, PictureAim.video)
            PictureAim.shown = true
            // Back to the mode it is in: nothing to do, and what was shown doesn't count for the next.
            PictureAim.to(false)
            assertEquals(null, PictureAim.video)
            assertFalse(PictureAim.shown)
            // A photo is still being made: Video comes later, so no blur yet; back to Photo is free.
            PictureAim.waits = true
            PictureAim.to(true)
            assertEquals(null, PictureAim.video)
            PictureAim.isVideo = true
            PictureAim.to(false)
            assertEquals(false, PictureAim.video)
            PictureAim.isVideo = false
            PictureAim.waits = false
            PictureAim.to(null)
            // Without a viewfinder that answers the mode changes at once.
            PictureAim.listening = false
            var changed = false
            PictureAim.before(CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), true) { changed = true }
            assertTrue(changed)
        } finally {
            PictureAim.listening = false
            PictureAim.waits = false
            PictureAim.isVideo = false
            PictureAim.to(null)
        }
    }

    @Test fun videoTakesTheRoomTheCutoutNeeds() {
        assertEquals(0, videoTopRoom(cutout = 96, statusBar = 98))
        assertEquals(22, videoTopRoom(cutout = 120, statusBar = 98))
        assertEquals(0, videoTopRoom(cutout = 0, statusBar = 0))
    }
}
