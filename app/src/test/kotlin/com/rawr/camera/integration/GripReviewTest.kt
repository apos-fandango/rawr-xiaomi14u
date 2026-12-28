package com.rawr.camera.integration

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The grip's shutter brings the shooting screen back from the gallery, and that press does nothing else. */
class GripReviewTest {
    private val none = emptySet<Int>()
    private val half = setOf(GripReview.HALF)
    private val both = setOf(GripReview.HALF, GripReview.FULL)

    @Test fun oneFullPressOnlyComesBack() {
        var back = 0
        val review = GripReview()
        assertFalse(review.take(none, half))
        review.start { back++ }
        assertTrue(review.away)
        assertTrue(review.take(none, half))
        assertEquals(1, back)
        assertTrue(review.take(half, both))
        review.returned()
        assertTrue(review.take(both, half))
        assertTrue(review.away)
        assertTrue(review.take(half, none))
        assertFalse(review.away)
        assertFalse(review.take(none, half))
        assertEquals(1, back)
    }

    @Test fun aButtonHeldWhileThePhotoOpenedDoesNotCount() {
        var back = 0
        val review = GripReview().apply { start { back++ } }
        assertTrue(review.take(both, half))
        assertTrue(review.take(half, none))
        assertEquals(0, back)
        assertTrue(review.take(none, setOf(GripReview.FULL)))
        assertEquals(1, back)
    }

    @Test fun backByHandGivesTheGripBack() {
        val review = GripReview().apply { start { error("not pressed") } }
        review.returned()
        assertFalse(review.away)
        assertFalse(review.take(none, half))
    }
}
