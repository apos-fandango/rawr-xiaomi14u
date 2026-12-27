package com.rawr.camera.settings.model

import com.rawr.camera.settings.fixtures.SettingsFixtures
import com.rawr.camera.video.toVideoImageSettings
import com.rawr.camera.video.toViewfinderImageSettings
import kotlin.test.Test
import kotlin.test.assertEquals

/** The viewfinder shows the highlights the mode in use saves (fix and test: Paulo Gonçalves, utalpt/rawr, 35ee48b6). */
class ViewfinderHighlightsTest {
    private val photo = SettingsFixtures.initialState().values.copy(
        captureModeId = "photo", photoHighlightEnabled = true, photoHighlightMethod = 1, photoHighlightThreshold = .8f,
        photoHighlightCompression = 300f, videoHighlightMethod = 0, videoHighlightThreshold = 1.2f, videoHighlightCompression = 100f
    )

    @Test
    fun photoShowsPhotosHighlights() {
        val shown = photo.toViewfinderImageSettings()
        assertEquals(listOf(1, .8f, 300f), listOf(shown.highlightMethod, shown.highlightThreshold, shown.highlightCompression))
        // Nothing else moves: the rest is the recorder's.
        assertEquals(photo.toVideoImageSettings(), shown.copy(highlightEnabled = photo.videoHighlightEnabled,
            highlightMethod = 0, highlightThreshold = 1.2f, highlightCompression = 100f))
    }

    @Test
    fun videoKeepsItsOwn() {
        val video = photo.copy(captureModeId = "video")
        assertEquals(video.toVideoImageSettings(), video.toViewfinderImageSettings())
    }
}
