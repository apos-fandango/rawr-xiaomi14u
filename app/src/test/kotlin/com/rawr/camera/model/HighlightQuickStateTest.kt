package com.rawr.camera.model

import com.rawr.camera.settings.fixtures.SettingsFixtures
import com.rawr.camera.settings.model.SettingsValues
import com.rawr.camera.video.VideoCrop
import com.rawr.camera.video.VideoCropSize
import com.rawr.camera.video.VideoProfileFeature
import com.rawr.camera.video.VideoProfiles
import com.rawr.camera.video.videoProfileMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The HL strip offers only what acts (user, Dec 27: both sliders did nothing at 4K30, and COMPRESSION nothing with Propagation). */
class HighlightQuickStateTest {
    private val base = SettingsFixtures.initialState().values.copy(videoProfiles = "", videoFps = 30)
    private val photo = base.copy(captureModeId = "photo", photoHighlightEnabled = true)
    private fun video(size: VideoCropSize): SettingsValues = base.copy(captureModeId = "video", videoHighlightEnabled = true,
        videoHighlightMethod = 1, videoResolutionId = VideoCrop.fromId(base.videoResolutionId).copy(size = size).id)

    private val SettingsValues.hl get() = toViewfinderQuickState().highlight

    @Test
    fun compressionOnlyWithOpposed() {
        assertTrue(photo.copy(photoHighlightMethod = 1).hl.hasCompression)
        assertFalse(photo.copy(photoHighlightMethod = 0).hl.hasCompression)
        assertFalse(photo.copy(photoHighlightEnabled = false, photoHighlightMethod = 1).hl.hasCompression)
    }

    @Test
    fun offWhereTheVideoProfileLeavesItOut() {
        assertNull(photo.hl.offAt)
        assertNull(video(VideoCropSize.HD).hl.offAt)
        assertTrue(video(VideoCropSize.HD).hl.hasCompression)
        val uhd = video(VideoCropSize.UHD)
        assertEquals("4K·30", uhd.hl.offAt)
        assertFalse(uhd.hl.hasCompression)
        val on = VideoProfiles.decode("").with(uhd.videoProfileMode(), VideoProfileFeature.Highlight, true).encode()
        assertNull(uhd.copy(videoProfiles = on).hl.offAt)
        assertTrue(uhd.copy(videoProfiles = on).hl.hasCompression)
    }
}
