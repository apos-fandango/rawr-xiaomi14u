package com.rawr.camera.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Test
import kotlin.math.abs
import kotlin.test.assertTrue

/** The photo's picture: the largest whole 4:3 between the top bar and the readouts. */
class PhotoFrameTest {
    private fun check(expected: Float, actual: Dp) = assertTrue(abs(expected - actual.value) < .1f, "$expected, was $actual")

    @Test fun fillsTheSpaceOnTheXiaomi14Ultra() {
        val (top, size) = x14uPhotoFrame(411.4.dp, 51.dp, 577.dp, 380.dp)
        check(51f, top)
        check(394.5f, size.width)
        check(526f, size.height)
    }

    @Test fun keepsAStripAtTheSidesOfANarrowScreen() {
        val (top, size) = x14uPhotoFrame(360.dp, 51.dp, 577.dp, 344.dp)
        check(346f, size.width)
        check(346f * 4 / 3, size.height)
        check(577f, top + size.height)
    }

    @Test fun neverSmallerThanStocks() {
        val (top, size) = x14uPhotoFrame(411.4.dp, 80.dp, 577.dp, 380.dp)
        check(380f, size.width)
        check(577f, top + size.height)
    }
}
