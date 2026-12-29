package com.rawr.camera.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusCheckTest {
    @Test
    fun `positions run far to near and hold the autofocus distance once`() {
        for (camera in listOf("0", "2", "4", "5")) for (af in listOf(.005f, .1f, .36f, .69f)) {
            val steps = focusCheckSteps(camera, af)
            assertEquals(steps.sorted(), steps)
            assertEquals(1, steps.count { kotlin.math.abs(it - af) < .0045f })
            assertTrue(steps.first() < 0f)
        }
        assertEquals(focusCheckSteps("4", 0f), focusCheckSteps("4", -1f))
        assertEquals(focusCheckSteps("4", 0f), focusCheckSteps("4", Float.NaN))
    }

    @Test
    fun `a request is taken once`() {
        FocusCheckRequest.ask()
        assertTrue(FocusCheckRequest.take())
        assertFalse(FocusCheckRequest.take())
    }
}
