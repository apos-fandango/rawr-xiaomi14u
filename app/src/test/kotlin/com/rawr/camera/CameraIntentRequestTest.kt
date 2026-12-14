package com.rawr.camera

import com.rawr.camera.model.CaptureMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraIntentRequestTest {
    @After fun clear() { CameraIntentRequest.mode = null }

    @Test fun aRequestedModeIsTakenOnce() {
        CameraIntentRequest.mode = CaptureMode.Video
        assertEquals(CaptureMode.Video, CameraIntentRequest.take())
        assertNull(CameraIntentRequest.take())
    }

    @Test fun noRequestLeavesTheModeAlone() {
        assertNull(CameraIntentRequest.take())
    }
}
