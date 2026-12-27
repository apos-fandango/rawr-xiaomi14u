package com.rawr.camera.ui

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The grip's ring on the Tools panel and My panel: there once the grip is used, away at a touch. */
class GripRingTest {
    private val done = mutableListOf<String>()
    private fun nav() = X14uToolsNav().apply {
        active = true
        reset()
        taps = List(3) { i -> { done += "tap$i" } }
        steps = List(3) { i -> { by: Int -> done += "step$i:$by" } }
    }

    @Test fun waitsForTheGripAndItsFirstInputOnlyShowsIt() {
        for (first in listOf<(X14uToolsNav) -> Unit>({ it.move(1) }, { it.tap() }, { it.stepValue(1) })) {
            val nav = nav()
            assertFalse(nav.ring)
            first(nav)
            assertTrue(nav.ring)
            assertEquals(0, nav.focus)
        }
        assertTrue(done.isEmpty())
    }

    @Test fun thenItMovesAndChanges() {
        val nav = nav()
        nav.move(1)
        nav.move(1)
        assertTrue(nav.stepValue(-1))
        nav.tap()
        assertEquals(listOf("step1:-1", "tap1"), done.toList())
    }

    @Test fun aTouchPutsItAway() {
        val nav = nav()
        nav.move(1)
        nav.hide()
        assertFalse(nav.ring)
    }

    @Test fun openedByTheGripItIsThereAtOnce() {
        val nav = nav()
        nav.openedByGrip = true
        nav.reset()
        assertTrue(nav.ring)
        nav.reset()
        assertFalse(nav.ring)
    }
}
