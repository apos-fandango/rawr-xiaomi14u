package com.rawr.camera.video

import org.junit.Assert.assertEquals
import org.junit.Test

class FirstFramesTest {
    @Test fun `a take with frames stops at once`() {
        assertEquals(0L, waitForFirstFrames({ 120L }, sleep = { error("waited") }))
    }

    @Test fun `a take stopped before its first frame waits for a few`() {
        var frames = 0L
        assertEquals(20 * MIN_TAKE_FRAMES, waitForFirstFrames({ frames }, sleep = { frames++ }))
    }

    @Test fun `a camera that gives none doesn't hold the stop for good`() {
        assertEquals(1_500L, waitForFirstFrames({ 0L }, sleep = {}))
    }
}
