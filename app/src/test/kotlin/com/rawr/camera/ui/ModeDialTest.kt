package com.rawr.camera.ui

import com.rawr.camera.model.ExposureMode
import kotlin.test.*

class ModeDialTest {
    @Test fun photoIsItsFourLetters() {
        val items = dialItems(listOf(X14uMode.Motion, X14uMode.Photo, X14uMode.Video))
        assertEquals(listOf("Long exp.", "M", "S", "A", "I", "Video"), items.map { it.label })
        assertEquals(ExposureMode.entries.toSet(), items.mapNotNull { it.exposure }.toSet())
    }

    @Test fun theMarksFollowEachOther() {
        assertEquals(listOf(30f, 80f, 120f), dialCentres(listOf(60f, 40f, 40f)))
    }

    @Test fun itStopsAtTheNearestUsableMark() {
        val centres = listOf(30f, 80f, 120f)
        assertEquals(1, dialNearest(centres, 95f) { true })
        assertEquals(2, dialNearest(centres, 95f) { it != 1 })
        assertEquals(0, dialNearest(centres, -500f) { true })
        assertEquals(-1, dialNearest(centres, 50f) { false })
        assertEquals(-1, dialNearest(emptyList(), 50f) { true })
    }

    @Test fun aCarriedModeChangesPlacesPastItsNeighboursMiddle() {
        // Photo is four times as wide; middles 30, 160, 290.
        val width: (String) -> Float = { if (it == "photo") 200f else 60f }
        val modes = listOf("long", "photo", "video")
        assertEquals(modes, dialOrder(modes, "long", 150f, width))
        val past = dialOrder(modes, "long", 170f, width)
        assertEquals(listOf("photo", "long", "video"), past)
        // It stays there until it is carried back past the letters' new middle (100).
        assertEquals(past, dialOrder(past, "long", 110f, width))
        assertEquals(modes, dialOrder(past, "long", 90f, width))
        assertEquals(listOf("photo", "video", "long"), dialOrder(modes, "long", 400f, width))
        assertEquals(modes, dialOrder(modes, "gone", 0f, width))
    }
}
