package com.rawr.camera.ui

import kotlin.test.*

class PanelTargetTest {
    private fun at(from: Int, columns: Float, rows: Float) = panelTarget(from, columns * 300f, rows * 200f, 300f, 200f)

    @Test fun aSmallMoveStaysHome() {
        assertEquals(5, at(5, 0f, 0f))
        assertEquals(5, at(5, .45f, -.45f))
    }

    @Test fun theNearestPlaceIsTheTarget() {
        assertEquals(6, at(5, .6f, 0f))
        assertEquals(4, at(5, -1.4f, .3f))
        assertEquals(1, at(5, 0f, -.8f))
        assertEquals(11, at(0, 3f, 2f))
    }

    @Test fun pastTheEdgeItIsTheLastPlaceThere() {
        assertEquals(3, at(1, 9f, -4f))
        assertEquals(8, at(6, -9f, 9f))
        assertEquals(7, panelTarget(7, 50f, 50f, 0f, 0f))
    }
}
