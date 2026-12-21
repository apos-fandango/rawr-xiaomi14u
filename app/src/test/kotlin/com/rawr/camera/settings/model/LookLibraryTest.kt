package com.rawr.camera.settings.model

import com.rawr.camera.settings.architecture.*
import com.rawr.camera.settings.fixtures.SettingsFixtures
import com.rawr.camera.settings.preferences.ImportedLook
import com.rawr.camera.settings.preferences.LookFileCodec
import org.json.JSONArray
import kotlin.test.*

class LookLibraryTest {
    private fun base() = SettingsFixtures.initialState().values
    private val soft = LookSettings(tonemap = LookTonemap.Sigmoid, sigmoidContrast = 1.2f)

    @Test fun aFreshLibraryHasTheTwoBuiltIns() {
        val lib = LookLibrary()
        assertEquals(listOf("RAWR NTRL", "AgX RAWR"), lib.looks.map { it.name })
        assertTrue(lib.looks.all { it.builtIn && it.enabled })
        assertEquals(BuiltInLooks.NTRL_ID, lib.resolve(null).id)
        assertEquals(LookTonemap.AgX, BuiltInLooks.AgxRawr.look.tonemap)
        assertEquals(AgxPreset.Rawr, BuiltInLooks.AgxRawr.look.agx?.preset)
    }

    @Test fun addDuplicateRenameKeepNamesUnique() {
        var lib = LookLibrary().add("Soft evening", soft, "a").add("Soft evening", soft, "b")
        assertEquals(listOf("Soft evening", "Soft evening 2"), lib.looks.drop(2).map { it.name })
        lib = lib.duplicate("a", "c")
        assertEquals(listOf("a", "c", "b"), lib.looks.drop(2).map { it.id })  // right after the original
        assertEquals("Soft evening copy", lib.byId("c")?.name)
        lib = lib.rename("c", "soft evening")  // another look has it (case does not matter)
        assertEquals("soft evening 3", lib.byId("c")?.name)
        assertEquals(lib, lib.rename("c", "  "))  // blank changes nothing
        assertEquals("RAWR NTRL copy", LookLibrary().duplicate(BuiltInLooks.NTRL_ID, "d").byId("d")?.name)
    }

    @Test fun builtInsCannotBeEditedRenamedOrDeleted() {
        val lib = LookLibrary()
        assertEquals(lib, lib.save(BuiltInLooks.NTRL_ID, soft))
        assertEquals(lib, lib.rename(BuiltInLooks.NTRL_ID, "Mine"))
        assertEquals(lib, lib.delete(BuiltInLooks.AGX_RAWR_ID))
        assertFalse(lib.setEnabled(BuiltInLooks.AGX_RAWR_ID, false).byId(BuiltInLooks.AGX_RAWR_ID)!!.enabled)  // hidden is fine
    }

    @Test fun ownLooksCanBeSavedAndDeleted() {
        val lib = LookLibrary().add("Mine", soft, "a")
        assertEquals(soft, lib.save("a", soft).byId("a")?.look)
        assertNull(lib.delete("a").byId("a"))
        assertEquals(lib, lib.delete("nope"))
    }

    @Test fun theLastShownLookCannotBeHidden() {
        var lib = LookLibrary().add("Mine", soft, "a")
        lib = lib.setEnabled(BuiltInLooks.NTRL_ID, false).setEnabled(BuiltInLooks.AGX_RAWR_ID, false)
        assertEquals(listOf("a"), lib.enabled.map { it.id })
        assertEquals(lib, lib.setEnabled("a", false))
        assertEquals(lib, lib.delete("a"))  // deleting it would leave nothing shown
    }

    @Test fun moveReordersAndIgnoresOutOfRange() {
        val lib = LookLibrary().add("A", soft, "a").add("B", soft, "b")
        assertEquals(listOf("a", BuiltInLooks.NTRL_ID, BuiltInLooks.AGX_RAWR_ID, "b"), lib.move(2, 0).looks.map { it.id })
        assertEquals(lib, lib.move(0, 9))
        assertEquals(lib, lib.move(1, 1))
    }

    @Test fun theLookInUseFallsBackToTheFirstShownOne() {
        val lib = LookLibrary().add("A", soft, "a").setEnabled(BuiltInLooks.NTRL_ID, false)
        assertEquals("a", lib.resolve("a").id)
        assertEquals(BuiltInLooks.AGX_RAWR_ID, lib.resolve(BuiltInLooks.NTRL_ID).id)  // hidden
        assertEquals(BuiltInLooks.AGX_RAWR_ID, lib.resolve("gone").id)
    }

    @Test fun theLibraryRoundTripsThroughJsonAndTakesBuiltInsFromCode() {
        val lib = LookLibrary().add("Mine", soft, "a").setEnabled(BuiltInLooks.AGX_RAWR_ID, false).move(2, 0)
        val back = LookLibrary.fromJson(JSONArray(lib.toJson().toString()))
        assertEquals(lib, back)
        // A built-in stores no settings: an app update that changes them reaches every install.
        assertFalse(lib.toJson().getJSONObject(1).has("look"))
        // Damaged entries are dropped and a missing built-in comes back.
        val damaged = JSONArray("""[{"id":"x"},{"id":"a","name":"Ok","look":{"tonemap":"Sigmoid"}},7]""")
        assertEquals(listOf("a", BuiltInLooks.NTRL_ID, BuiltInLooks.AGX_RAWR_ID), LookLibrary.fromJson(damaged).looks.map { it.id })
        assertEquals(LookLibrary(), LookLibrary.fromJson(null))
    }

    @Test fun anEngineLookKeepsItsAgxControlsAndVideoSwitch() {
        val agx = AgxLookData(AgxPreset.Default, AgxPreset.Default.defaults.with(AgxParameter.Contrast, 2.5f))
        val look = LookSettings(tonemap = LookTonemap.AgX, agx = agx, localToneInVideo = false, dehazeInVideo = false)
        val back = LookSettings.fromJson(org.json.JSONObject(look.toJson().toString()))
        assertEquals(look, back)
        assertTrue(LookSettings.fromJson(org.json.JSONObject("{}")).dehazeInVideo)
    }

    @Test fun spatialToolsFollowTheVideoSwitchOnlyInVideo() {
        val look = LookSettings(dehazeOn = true, localToneInVideo = false, dehazeInVideo = false)
        val photo = base().copy(look = look, lookEngineEnabled = true, captureModeId = "photo")
        val video = photo.copy(captureModeId = "video")
        assertTrue(photo.effectiveLookForMode().localToneOn && photo.effectiveLookForMode().dehazeOn)
        assertFalse(video.effectiveLookForMode().localToneOn || video.effectiveLookForMode().dehazeOn)
        assertTrue(video.copy(look = look.copy(dehazeInVideo = true)).effectiveLookForMode().dehazeOn)
    }

    @Test fun aLookFileHoldsTheWholeLookAndOldFilesStillImport() {
        val look = soft.copy(vibrance = 12f, localToneTarget = 9f)
        val file = LookFileCodec.exportLook("Soft evening", look)
        val imported = LookFileCodec.import(file) as ImportedLook.Look
        assertEquals("Soft evening", imported.name)
        assertEquals(look, imported.look)
        // A version 1 AgX file becomes an AgX look.
        val v1 = LookFileCodec.exportAgx(AgxLook("i", "Punchy mine", AgxPreset.BlenderPunchy, AgxPreset.BlenderPunchy.defaults))
        val old = LookFileCodec.import(v1)
        val asLook = old.toLookSettings()!!
        assertEquals(LookTonemap.AgX, asLook.tonemap)
        assertEquals(AgxPreset.BlenderPunchy, asLook.agx?.preset)
        assertFailsWith<IllegalArgumentException> { LookFileCodec.import("""{"format":"rawr-look","version":3}""") }
    }

    // ---- the settings the library lives in ----

    private fun controller(values: SettingsValues = SettingsFixtures.initialState().values.copy(lookEngineEnabled = true)) =
        PersistentSettingsController(SettingsFixtures.initialState().let { it.copy(values = values) })

    @Test fun existingSettingsLandOnABuiltInOrBecomeTheUsersOwnLook() {
        val ntrl = base().copy(lookEngineEnabled = true).withLookLibraryReady()
        assertEquals(BuiltInLooks.NTRL_ID, ntrl.activeLookId)
        // X14U: the film recipes join as film looks; the tone looks are the two built-ins.
        assertEquals(2, ntrl.lookLibrary.looks.count { !it.id.startsWith(FILM_LOOK_PREFIX) })
        val custom = base().copy(lookEngineEnabled = true, look = soft).withLookLibraryReady()
        assertEquals("My Sigmoid", custom.activeSavedLook()?.name)
        assertEquals(soft, custom.activeSavedLook()?.look)
        assertEquals(soft, custom.effectiveLook())  // the picture does not change
        assertFalse(custom.isLookModified())
        // An install that never used the look engine is left alone.
        assertNull(base().withLookLibraryReady().activeLookId)
        // An AgX setup from before becomes AgX with its own controls.
        val agx = base().copy(lookEngineEnabled = true, colorRenderProfile = ColorRenderProfile.AgX, agxPreset = AgxPreset.Default)
        assertEquals("My AgX", agx.withLookLibraryReady().activeSavedLook()?.name)
        assertEquals(AgxPreset.Default, agx.withLookLibraryReady().regularAgxPreset())
        // Exactly the shipped AgX RAWR look lands on the built-in.
        val rawr = base().copy(lookEngineEnabled = true, colorRenderProfile = ColorRenderProfile.AgX, agxPreset = AgxPreset.Rawr)
        assertEquals(BuiltInLooks.AGX_RAWR_ID, rawr.withLookLibraryReady().activeLookId)
    }

    @Test fun tweakSaveRevertAndSaveAsNew() {
        val c = controller()
        c.dispatch(SelectLook(BuiltInLooks.NTRL_ID))
        c.dispatch(SetLook(soft))  // a tweak
        assertTrue(c.state.value.values.isLookModified())
        c.dispatch(SaveActiveLook)  // a built-in cannot take it
        assertEquals(LookSettings(), c.state.value.values.lookLibrary.byId(BuiltInLooks.NTRL_ID)?.look)
        c.dispatch(SaveLookAsNew("Soft evening"))
        val v = c.state.value.values
        assertEquals("Soft evening", v.activeSavedLook()?.name)
        assertFalse(v.isLookModified())
        c.dispatch(SetLook(soft.copy(vibrance = 30f)))
        assertTrue(c.state.value.values.isLookModified())
        c.dispatch(RevertLook)
        assertEquals(soft, c.state.value.values.effectiveLook())
        c.dispatch(SetLook(soft.copy(vibrance = 30f)))
        c.dispatch(SaveActiveLook)
        assertEquals(30f, c.state.value.values.activeSavedLook()?.look?.vibrance)
        assertFalse(c.state.value.values.isLookModified())
    }

    @Test fun switchingLookDropsTweaksAndHidingTheLookInUseMovesOn() {
        val c = controller()
        c.dispatch(SelectLook(BuiltInLooks.NTRL_ID))
        c.dispatch(SetLook(soft))
        c.dispatch(SelectLook(BuiltInLooks.AGX_RAWR_ID))
        assertEquals(LookTonemap.AgX, c.state.value.values.effectiveLook().tonemap)
        c.dispatch(SetLookEnabled(BuiltInLooks.AGX_RAWR_ID, false))  // the look in use is hidden
        assertEquals(BuiltInLooks.NTRL_ID, c.state.value.values.activeLookId)
        assertEquals(LookSettings(), c.state.value.values.effectiveLook())
        c.dispatch(AddLookToLibrary("From a file", soft))
        c.dispatch(DeleteLook(c.state.value.values.lookLibrary.looks.last().id))
        assertEquals(2, c.state.value.values.lookLibrary.looks.count { !it.id.startsWith(FILM_LOOK_PREFIX) })
    }

    // ---- X14U Rextone step 3: film recipes as film looks ----

    @Test fun filmRecipesBecomeFilmLooksOnce() {
        val v = base().copy(lookEngineEnabled = true).withLookLibraryReady()
        val recipes = v.orderedFilmPresets()
        val filmLooks = v.lookLibrary.looks.filter { it.id.startsWith(FILM_LOOK_PREFIX) }
        assertEquals(recipes.map { filmLookId(it.id) }, filmLooks.map { it.id })
        assertTrue(filmLooks.all { it.look.filmOn })
        assertEquals(recipes.first().look, filmLooks.first().look.film)
        // Hidden recipes (the plain stocks) are hidden looks.
        assertEquals(v.hiddenFilmPresetIds().map(::filmLookId).toSet(), filmLooks.filter { !it.enabled }.map { it.id }.toSet())
        assertTrue(v.filmLooksMade)
        // Once: a deleted film look stays deleted.
        val gone = v.withLookLibrary(v.lookLibrary.delete(filmLooks.first().id)).withLookLibraryReady()
        assertNull(gone.lookLibrary.byId(filmLooks.first().id))
        // Numbers: L for tone looks, F for film looks, each in list order.
        val n = v.lookLibrary.numbers()
        assertEquals("L1", n[BuiltInLooks.NTRL_ID])
        assertEquals("L2", n[BuiltInLooks.AGX_RAWR_ID])
        assertEquals("F1", n[filmLooks.first().id])
        assertEquals("F${filmLooks.size}", n[filmLooks.last().id])
    }

    @Test fun aRecipeInUseLandsOnItsFilmLook() {
        val recipe = base().orderedFilmPresets()[2]
        val before = base().copy(filmSimEnabled = true, filmSimLook = recipe.look, selectedFilmPresetId = recipe.id)
        val v = before.copy(lookEngineEnabled = true).withLookLibraryReady()
        assertEquals(filmLookId(recipe.id), v.activeLookId)
        assertTrue(v.filmOn())
        assertEquals(recipe.look, v.filmValues())
        assertFalse(v.isLookModified())
    }

    @Test fun presetLookGroupKeepsTheLook() {
        val v = base().copy(lookEngineEnabled = true).withLookLibraryReady()
        val film = v.lookLibrary.looks.first { it.id.startsWith(FILM_LOOK_PREFIX) && it.enabled }
        val snap = v.selectingLook(film.id)
        val back = v.withPresetGroups(snap, setOf(PresetGroup.Look))
        assertEquals(film.id, back.activeLookId)
        assertEquals(film.look, back.effectiveLook())
        // A Film group alone gives the look in use the preset's film.
        val filmOnly = v.withPresetGroups(snap, setOf(PresetGroup.Film))
        assertEquals(BuiltInLooks.NTRL_ID, filmOnly.activeLookId)
        assertTrue(filmOnly.effectiveLook().filmOn)
        assertEquals(film.look.film, filmOnly.effectiveLook().film)
        // Presets saved without the engine leave the look alone.
        assertEquals(v.activeLookId, v.withPresetGroups(base(), setOf(PresetGroup.Look)).activeLookId)
    }

    // ---- X14U look picker (Dec 22) ----

    @Test fun lookRowHoldsPinsTheLookInUseAndRecents() {
        var v = base().copy(lookEngineEnabled = true).withLookLibraryReady()
        val films = v.lookLibrary.enabled.filter { it.look.filmOn }.map { it.id }
        v = v.selectingLook(films[0]).withLookRecent(films[0])
        v = v.selectingLook(films[1]).withLookRecent(films[1])
        v = v.selectingLook(films[2]).withLookRecent(films[2])
        // In use first (no pins), then the recent ones, four at most.
        assertEquals(listOf(films[2], films[1], films[0]), v.lookRow().take(3))
        assertTrue(v.lookRow().size <= LOOK_ROW_SIZE)
        // Pins lead, in list order; the look in use stays in the row however many are pinned.
        v = v.withLookPinned(BuiltInLooks.AGX_RAWR_ID, true).withLookPinned(BuiltInLooks.NTRL_ID, true)
        assertEquals(listOf(BuiltInLooks.NTRL_ID, BuiltInLooks.AGX_RAWR_ID, films[2]), v.lookRow().take(3))
        v = films.take(4).fold(v) { acc, id -> acc.withLookPinned(id, true) }
        assertTrue(films[2] in v.lookRow())
        assertEquals(LOOK_ROW_SIZE, v.lookRow().size)
        // Unpinned again; recents keep at most LOOK_RECENTS_KEPT, most recent first, once each.
        assertFalse(BuiltInLooks.NTRL_ID in v.withLookPinned(BuiltInLooks.NTRL_ID, false).pinnedLookIds())
        val many = films.fold(v) { acc, id -> acc.withLookRecent(id) }.withLookRecent(films[0])
        assertEquals(films[0], many.recentLookIds().first())
        assertEquals(minOf(LOOK_RECENTS_KEPT, films.size), many.recentLookIds().size)
        val past = (films + BuiltInLooks.NTRL_ID + BuiltInLooks.AGX_RAWR_ID + (1..10).map { "look:x$it" })
            .fold(v) { acc, id -> acc.withLookRecent(id) }
        assertEquals(LOOK_RECENTS_KEPT, past.recentLookIds().size)
        assertEquals(many.recentLookIds().distinct(), many.recentLookIds())
    }

    @Test fun groupsSortAndMove() {
        val v = base().copy(lookEngineEnabled = true).withLookLibraryReady()
        val lib = v.lookLibrary
        assertEquals(LookGroup.Tone, lib.byId(BuiltInLooks.NTRL_ID)?.group())
        assertTrue(lib.looks.any { it.group() == LookGroup.BuiltIn })
        assertTrue(lib.looks.filter { it.id.startsWith(FILM_LOOK_PREFIX + "stock_") }.all { it.group() == LookGroup.PlainStock })
        // By name: tone looks first, then film looks, each A to Z; nothing is lost and show / hide stays.
        val byName = lib.sorted(LookSort.Name)
        assertEquals(lib.looks.map { it.id }.toSet(), byName.looks.map { it.id }.toSet())
        val film = byName.looks.dropWhile { !it.look.filmOn }
        assertTrue(byName.looks.takeWhile { !it.look.filmOn }.size == lib.looks.count { !it.look.filmOn })
        assertEquals(film.map { it.name.lowercase() }.sorted(), film.map { it.name.lowercase() })
        assertEquals(lib.looks.associate { it.id to it.enabled }, byName.looks.associate { it.id to it.enabled })
        // By film stock: the same stock together.
        val byStock = lib.sorted(LookSort.FilmStock).looks.filter { it.look.filmOn }.map { it.look.film.film }
        assertEquals(byStock.distinct().size, byStock.zipWithNext().count { (a, b) -> a != b } + 1)
        // A drag: before or after the target.
        val ids = lib.looks.map { it.id }
        val moved = lib.moveTo(ids[5], ids[2], after = false).looks.map { it.id }
        assertEquals(ids[5], moved[2])
        assertEquals(ids[2], moved[3])
        val after = lib.moveTo(ids[2], ids[5], after = true).looks.map { it.id }
        assertEquals(after.indexOf(ids[5]) + 1, after.indexOf(ids[2]))
        assertSame(lib, lib.moveTo(ids[1], ids[1], after = true))
    }

    @Test fun agxEditsGoIntoTheLookNotIntoTheAppsOwnAgxSettings() {
        val c = controller()
        c.dispatch(SelectLook(BuiltInLooks.AGX_RAWR_ID))
        c.dispatch(SetAgxValue(AgxParameter.Contrast, 3.3f))
        val v = c.state.value.values
        assertEquals(3.3f, v.activeAgxValues().valueOf(AgxParameter.Contrast), 1e-6f)
        assertTrue(v.isLookModified())
        assertEquals(AgxPreset.Rawr.defaults, v.agxValuesFor(AgxPreset.Rawr))  // the app's own settings are untouched
        c.dispatch(SetAgxPreset(AgxPreset.Default))  // a starting point
        assertEquals(AgxPreset.Default.defaults, c.state.value.values.activeAgxValues())
        c.dispatch(RevertLook)
        assertEquals(AgxPreset.Rawr.defaults, c.state.value.values.activeAgxValues())
    }

    @Test fun referencePicturesAreOneListForEveryLookAndStayOnThePhone() {
        val a = LookReference("rextone-1", "IMG_1.dng")
        val b = LookReference("rextone-2", "IMG_2.dng")
        val c = controller()
        assertEquals(emptyList(), c.state.value.values.rextoneReferences)  // empty = the chart
        c.dispatch(SetRextoneReferences(listOf(a, b, a, LookReference("", "x"))))  // duplicates and blanks are dropped
        assertEquals(listOf(a, b), c.state.value.values.rextoneReferences)
        // Switching, saving and deleting looks leave the list alone.
        c.dispatch(SaveLookAsNew("Mine"))
        c.dispatch(DeleteLook(c.state.value.values.activeLookId!!))
        assertEquals(listOf(a, b), c.state.value.values.rextoneReferences)
        // Stored as JSON, capped, and never part of a backup.
        val json = c.state.value.values.rextoneReferences.toJson()
        assertEquals(listOf(a, b), rextoneReferencesFromJson(JSONArray(json.toString())))
        assertEquals(LookReference.MAX, LookReference.tidy((0 until 40).map { LookReference("u$it", "n") }).size)
        assertTrue(com.rawr.camera.settings.preferences.SettingsBackupStore.isDeviceLocal("rextone_references_v1"))
    }
}
