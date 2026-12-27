package com.rawr.camera.ui

import org.junit.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Photo <-> Video: the blurred last picture covers the new frame in its own shape. */
class BlurRectTest {
    @Test
    fun coversTheNewFrameWithoutStretching() {
        for ((frame, shape) in listOf((394f to 700f) to .75f, (395f to 526f) to 9f / 16f, (300f to 300f) to .75f, (700f to 394f) to .75f)) {
            val r = blurRect(frame.first, frame.second, shape)
            assertTrue(abs(r.width / r.height - shape) < .001f)
            assertTrue(r.left <= .01f && r.top <= .01f && r.right >= frame.first - .01f && r.bottom >= frame.second - .01f)
            assertEquals(frame.first / 2, r.center.x, .01f)
            assertEquals(frame.second / 2, r.center.y, .01f)
            // No bigger than needed.
            assertTrue(abs(r.width - frame.first) < .01f || abs(r.height - frame.second) < .01f)
        }
    }

    @Test
    fun withoutAShapeItFillsTheFrame() {
        assertEquals(androidx.compose.ui.geometry.Rect(0f, 0f, 395f, 526f), blurRect(395f, 526f, 0f))
    }
}
