package com.rawr.camera.settings.model

import kotlin.test.Test
import kotlin.test.assertEquals

/** Dec 27: with Rextone on, a preset's Look stands for the look and its film. */
class PresetGroupsShownTest {
    private val all = PresetGroup.entries
    private val withoutFilm = all - PresetGroup.Film

    @Test fun filmHasNoTileBesideALook() {
        assertEquals(withoutFilm, presetGroupsShown(true))
        assertEquals(withoutFilm, presetGroupsShown(true, all.toSet()))
        assertEquals(withoutFilm, presetGroupsShown(true, setOf(PresetGroup.Exposure)))
    }

    @Test fun filmAloneKeepsItsTile() = assertEquals(all, presetGroupsShown(true, setOf(PresetGroup.Film)))

    @Test fun withoutRextoneNothingChanges() {
        assertEquals(all, presetGroupsShown(false))
        assertEquals(all, presetGroupsShown(false, setOf(PresetGroup.Look)))
        val look = setOf(PresetGroup.Look)
        assertEquals(look, look.withFilmOfLook(false))
        assertEquals(setOf(PresetGroup.Film), setOf(PresetGroup.Look, PresetGroup.Film).leavingOut(PresetGroup.Look, false))
    }

    @Test fun filmGoesWithTheLook() {
        assertEquals(setOf(PresetGroup.Look, PresetGroup.Film), setOf(PresetGroup.Look).withFilmOfLook(true))
        // The save sheet starts with film ticked; with the look left out it isn't saved unseen.
        assertEquals(setOf(PresetGroup.Exposure), setOf(PresetGroup.Exposure, PresetGroup.Film).withFilmOfLook(true))
        assertEquals(setOf(PresetGroup.Exposure),
            setOf(PresetGroup.Exposure, PresetGroup.Look, PresetGroup.Film).leavingOut(PresetGroup.Look, true))
        assertEquals(emptySet(), setOf(PresetGroup.Look, PresetGroup.Film).leavingOut(PresetGroup.Look, true))
    }
}
