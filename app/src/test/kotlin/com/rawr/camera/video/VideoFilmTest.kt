package com.rawr.camera.video

import com.rawr.camera.settings.fixtures.SettingsFixtures
import com.rawr.camera.settings.model.FilmSimLook
import com.rawr.camera.settings.model.SettingsValues
import com.rawr.camera.settings.model.VideoStabilize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Film in video: the viewfinder shows it exactly where the recording has it. */
class VideoFilmTest {
    private val film = SettingsFixtures.initialState().values.copy(
        captureModeId = "video", videoProfiles = "", videoFps = 30, videoLogEnabled = false, lastLensId = null,
        lookEngineEnabled = false, filmSimEnabled = true, videoStabilize = VideoStabilize.Off,
        videoHorizonLock = false, videoHorizonFollow = false
    )
    private fun at(size: VideoCropSize): SettingsValues = film.copy(videoResolutionId = VideoCrop(size).persistedId())

    @Test
    fun recordedAtEverySizeUpToThirtyFrames() {
        for (size in VideoCropSize.entries) {
            assertNull(at(size).videoFilmOff())
            assertNull(at(size).copy(videoFps = 24).videoFilmOff())
            assertTrue(at(size).filmShows())
        }
        assertEquals(VideoFilmOff.Fps, at(VideoCropSize.HD).copy(videoFps = 60).videoFilmOff())
        assertEquals(VideoFilmOff.Log, at(VideoCropSize.HD).copy(videoLogEnabled = true).videoFilmOff())
        assertFalse(at(VideoCropSize.HD).copy(videoFps = 60).filmShows())
    }

    @Test
    fun onlyTheOnePassSizesGiveWayToZoomAndStabilisation() {
        val steady = { size: VideoCropSize -> at(size).copy(videoStabilize = VideoStabilize.Standard) }
        val level = { size: VideoCropSize -> at(size).copy(videoHorizonLock = true) }
        assertNull(steady(VideoCropSize.HD).videoFilmOff(zoom = 1.5f))
        assertNull(level(VideoCropSize.HD).videoFilmOff())
        assertEquals(VideoFilmOff.Zoom, at(VideoCropSize.UHD).videoFilmOff(zoom = 1.5f))
        assertEquals(VideoFilmOff.Stabilised, steady(VideoCropSize.UHD).videoFilmOff())
        assertEquals(VideoFilmOff.Level, level(VideoCropSize.UHD).videoFilmOff())
        // Open Gate's real-time profile has no stabilisation, so the setting doesn't run there.
        assertNull(steady(VideoCropSize.OpenGate).videoFilmOff())
    }

    @Test
    fun theOnePassSizesLeaveOutTheFullPathsFeatures() {
        fun lens(v: SettingsValues, zoom: Float = 1f) =
            v.copy(videoDistortionCorrectionEnabled = true).toVideoImageSettings(zoom).distortionEnabled
        assertTrue(lens(at(VideoCropSize.HD)))
        assertFalse(lens(at(VideoCropSize.UHD)))
        assertTrue(lens(at(VideoCropSize.UHD), zoom = 1.5f))
        assertTrue(lens(at(VideoCropSize.UHD).copy(filmSimEnabled = false)))
    }

    @Test
    fun photoKeepsFilmWhateverVideoIsSetTo() {
        assertTrue(at(VideoCropSize.UHD).copy(captureModeId = "photo", videoFps = 60, videoLogEnabled = true).filmShows(3f))
    }

    @Test
    fun videoFilmDropsWhatHasNoTime() {
        val look = FilmSimLook(halationEnabled = true, printDiffusionEnabled = true, scannerEnabled = true).forVideo()
        assertFalse(look.halationEnabled || look.printDiffusionEnabled || look.scannerEnabled)
        assertTrue(look.grainAnimate)
    }
}
