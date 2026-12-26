package com.rawr.camera.ui

import kotlin.test.*

/** Cards 100 wide in a row seen from 10 to 410. */
class RowEdgePullTest {
    private fun pull(cardLeft: Float, grip: Float = 50f) = rowEdgePull(cardLeft, cardLeft + 100f, cardLeft + grip, 10f, 410f, 100f)

    @Test fun aCardWithinTheRowDoesNotScrollIt() {
        for (x in 10..310 step 10) assertEquals(0f, pull(x.toFloat()), "card at $x")
    }

    @Test fun furtherOutPullsHarderBothWays() {
        assertEquals(.5f, pull(335f), .001f)
        assertEquals(1f, pull(360f))
        assertEquals(1f, pull(500f))
        assertEquals(-.5f, pull(-15f), .001f)
        assertEquals(-1f, pull(-40f))
    }

    @Test fun aCardHeldByItsEdgeScrollsByTheFinger() {
        // The finger at the row's end, the card barely over it.
        assertEquals(1f, pull(315f, grip = 95f), .001f)
        assertEquals(-1f, pull(5f, grip = 5f), .001f)
    }

    @Test fun noRoomNoScroll() {
        assertEquals(0f, rowEdgePull(0f, 100f, 50f, 0f, 60f, 100f))
    }
}
