package com.rawr.camera.settings.model

import kotlin.test.*

class MyPanelSettingsTest {
    private val start = MyPanelSettings.DEFAULT

    @Test fun theFirstSetFillsThePanelOnceEach() {
        assertEquals(MyPanelSettings.SLOTS, start.size)
        assertEquals(start.size, start.filterNotNull().toSet().size)
        assertEquals(MyPanelItem.entries.size, MyPanelItem.entries.map { it.key }.toSet().size)
    }

    @Test fun aNewSettingTakesThePlace() {
        val next = MyPanelSettings.placed(start, 3, MyPanelItem.Grid)
        assertEquals(MyPanelItem.Grid, next[3])
        assertEquals(start.filterIndexed { i, _ -> i != 3 }, next.filterIndexed { i, _ -> i != 3 })
    }

    @Test fun oneAlreadyThereChangesPlaces() {
        val next = MyPanelSettings.placed(start, 0, start[9])
        assertEquals(start[9], next[0])
        assertEquals(start[0], next[9])
        assertEquals(start.toSet(), next.toSet())
    }

    @Test fun aPlaceCanBeEmptyAndFilledAgain() {
        val empty = MyPanelSettings.placed(start, 5, null)
        assertNull(empty[5])
        assertEquals(start, MyPanelSettings.placed(empty, 5, start[5]))
        // Moving one into the empty place leaves its old place empty.
        val moved = MyPanelSettings.placed(empty, 5, start[1])
        assertEquals(start[1], moved[5])
        assertNull(moved[1])
        assertEquals(start, MyPanelSettings.placed(start, 12, MyPanelItem.Grid))
    }

    @Test fun dynamicRangeKeepsItsStrength() {
        val strong = SettingsCatalog.initialState().values.copy(autoKeyExposure = AutoKeyExposure.Strong)
        val local = strong.withDynamicRange(DynamicRangeMethod.Local, video = false)
        assertEquals(DynamicRangeMethod.Local, local.photoDynamicRange())
        assertEquals(AutoKeyExposure.Strong, local.withDynamicRange(DynamicRangeMethod.Global, video = false).autoKeyExposure)
        val off = local.withDynamicRange(DynamicRangeMethod.Off, video = false)
        assertEquals(DynamicRangeMethod.Off, off.photoDynamicRange())
        assertEquals(AutoKeyExposure.Medium, off.withDynamicRange(DynamicRangeMethod.Global, video = false).autoKeyExposure)
        // Video on its own.
        val video = strong.withDynamicRange(DynamicRangeMethod.Off, video = true)
        assertEquals(DynamicRangeMethod.Off, video.videoDynamicRange())
        assertEquals(AutoKeyExposure.Strong, video.autoKeyExposure)
    }

    @Test fun savedPlacesComeBack() {
        val slots = MyPanelSettings.placed(MyPanelSettings.placed(start, 5, null), 0, MyPanelItem.FiftyMp)
        assertEquals(slots, MyPanelSettings.decode(MyPanelSettings.encode(slots)))
        assertEquals(start, MyPanelSettings.decode(null))
        val odd = MyPanelSettings.decode("Meter,Gone,Meter")
        assertEquals(MyPanelSettings.SLOTS, odd.size)
        assertEquals(listOf(MyPanelItem.Meter, null, null), odd.take(3))
    }
}
