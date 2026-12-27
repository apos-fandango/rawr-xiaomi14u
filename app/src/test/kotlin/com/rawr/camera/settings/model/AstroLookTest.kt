package com.rawr.camera.settings.model

import com.rawr.camera.settings.fixtures.SettingsFixtures
import kotlin.test.*

/** Dec 27: Stars and Star trails have a look of their own; the other modes share one. */
class AstroLookTest {
    private val soft = LookSettings(tonemap = LookTonemap.Sigmoid, sigmoidContrast = 1.2f)
    private fun ready() = SettingsFixtures.initialState().values.copy(lookEngineEnabled = true).withLookLibraryReady()
    private fun SettingsValues.film() = lookLibrary.looks.first { it.look.filmOn && it.enabled }

    @Test fun astroStartsPlainAndPhotoKeepsItsFilmLook() {
        val start = ready()
        val photo = start.selectingLook(start.film().id)
        val astro = photo.withAstroLook(true)
        assertEquals(BuiltInLooks.NTRL_ID, astro.activeLookId)
        assertFalse(astro.filmOn())
        assertFalse(astro.isLookModified())
        val back = astro.withAstroLook(false)
        assertEquals(photo.activeLookId, back.activeLookId)
        assertEquals(photo.effectiveLook(), back.effectiveLook())
    }

    @Test fun eachSideKeepsItsChoiceAndUnsavedChanges() {
        val photo = ready().selectingLook(BuiltInLooks.AGX_RAWR_ID).copy(look = soft)
        val astro = photo.withAstroLook(true).let { it.selectingLook(it.film().id) }
        val again = astro.withAstroLook(false)
        assertEquals(soft, again.effectiveLook())
        assertTrue(again.isLookModified())
        assertEquals(astro.activeLookId, again.withAstroLook(true).activeLookId)
    }

    @Test fun aLookSavedInPhotoIsTheSameInAstro() {
        val made = ready().let { it.copy(lookLibrary = it.lookLibrary.add("Mine", soft, "mine")) }.selectingLook("mine")
        val photo = made.withAstroLook(true).selectingLook("mine").withAstroLook(false)
        val edited = photo.copy(look = soft.copy(sigmoidContrast = 2f)).savingActiveLook()
        val astro = edited.withAstroLook(true)
        assertEquals(2f, astro.effectiveLook().sigmoidContrast)
        assertFalse(astro.isLookModified())
    }

    @Test fun deletedOrHiddenLooks() {
        val made = ready().let { it.copy(lookLibrary = it.lookLibrary.add("Mine", soft, "mine")) }
        // Astro's look deleted from Photo: plain again. Photo's deleted from Astro: the first look shown.
        val photo = made.withAstroLook(true).selectingLook("mine").withAstroLook(false)
        assertEquals(BuiltInLooks.NTRL_ID, photo.withLookLibrary(photo.lookLibrary.delete("mine")).withAstroLook(true).activeLookId)
        val astro = made.selectingLook("mine").withAstroLook(true)
        assertEquals(BuiltInLooks.NTRL_ID, astro.withLookLibrary(astro.lookLibrary.delete("mine")).withAstroLook(false).activeLookId)
        val hidden = made.let { it.withLookLibrary(it.lookLibrary.setEnabled(BuiltInLooks.NTRL_ID, false)) }
        assertEquals(BuiltInLooks.AGX_RAWR_ID, hidden.withAstroLook(true).activeLookId)
    }

    @Test fun withoutRextoneNothingChanges() {
        val v = SettingsFixtures.initialState().values
        assertEquals(v, v.withAstroLook(true))
        // Switched off in Astro: leaving still brings the other modes' look back.
        val off = ready().selectingLook(BuiltInLooks.AGX_RAWR_ID).withAstroLook(true).copy(lookEngineEnabled = false)
        assertEquals(BuiltInLooks.AGX_RAWR_ID, off.withAstroLook(false).activeLookId)
    }

    @Test fun itIsKeptWithTheSettings() {
        val v = ready().selectingLook(BuiltInLooks.AGX_RAWR_ID).copy(look = soft).withAstroLook(true)
        assertEquals(v.astroLook, AstroLook.fromJson(v.astroLook.toJson()))
        assertEquals(AstroLook(), AstroLook.fromJson(null))
        assertEquals(AstroLook(), AstroLook.fromJson("not json"))
    }
}
