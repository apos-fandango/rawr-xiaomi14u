package com.rawr.camera.renderer

import com.rawr.camera.integration.CaptureRecipe
import com.rawr.camera.settings.architecture.SetAgxPreset
import com.rawr.camera.settings.architecture.SetAgxValue
import com.rawr.camera.settings.architecture.SetColorRenderProfile
import com.rawr.camera.settings.architecture.SetFilmSimEnabled
import com.rawr.camera.settings.architecture.SetLook
import com.rawr.camera.settings.model.AgxLookData
import com.rawr.camera.settings.model.AgxParameter
import com.rawr.camera.settings.model.AgxPreset
import com.rawr.camera.settings.model.BuiltInLooks
import com.rawr.camera.settings.model.ColorRenderProfile
import com.rawr.camera.settings.model.LookLibrary
import com.rawr.camera.settings.model.LookSettings
import com.rawr.camera.settings.model.LookTonemap
import com.rawr.camera.settings.model.SettingsCatalog
import com.rawr.camera.settings.model.SettingsValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererLookSyncTest {
    private val agxLook = SettingsCatalog.initialState().values.copy(
        lookEngineEnabled = true, colorRenderProfile = ColorRenderProfile.AgX,
        look = LookSettings(tonemap = LookTonemap.AgX, agx = AgxLookData.Rawr, saturation = 12f))

    @Test fun aProfileChoiceGoesIntoTheLook() {
        val session = RendererEditorSession(agxLook) {}
        session.controller.value.dispatch(SetColorRenderProfile(ColorRenderProfile.RawrBase))
        val v = session.applied.value
        assertEquals(LookTonemap.Ntrl, v.look?.tonemap)
        assertEquals(12f, v.look!!.saturation, 0f)
        assertEquals(v.regularRenderProfile(), v.colorRenderProfile)
    }

    @Test fun agxChosenFromRawrIsRenderedAndShown() {
        val session = RendererEditorSession(agxLook.copy(colorRenderProfile = ColorRenderProfile.RawrBase, look = LookSettings())) {}
        session.controller.value.dispatch(SetAgxPreset(AgxPreset.Smooth))
        val v = session.applied.value
        assertEquals(ColorRenderProfile.AgX, v.colorRenderProfile)
        assertEquals(AgxPreset.Smooth, v.agxPreset)
        assertEquals(AgxPreset.Smooth, v.regularAgxPreset())
        session.controller.value.dispatch(SetAgxValue(AgxParameter.Contrast, 3.3f))
        val edited = session.applied.value
        assertEquals(3.3f, edited.activeAgxValues().valueOf(AgxParameter.Contrast), 1e-6f)
        assertEquals(edited.activeAgxValues(), edited.agxValuesFor(edited.agxPreset))  // what the recipe holds
    }

    @Test fun aPhotoCarriesTheLooksOwnAgxValues() {
        // The viewfinder draws the look's values; the photo's recipe and native values come from the app's fields.
        val values = AgxPreset.Smooth.defaults.with(AgxParameter.Contrast, 3.3f)
        val photo = agxLook.copy(look = LookSettings(tonemap = LookTonemap.AgX, agx = AgxLookData(AgxPreset.Smooth, values))).lookResolved()
        assertEquals(AgxPreset.Smooth, photo.agxPreset)
        assertEquals(photo.activeAgxValues(), photo.agxValuesFor(photo.agxPreset))
    }

    @Test fun filmStaysAFilmEdit() {
        val session = RendererEditorSession(agxLook) {}
        session.controller.value.dispatch(SetFilmSimEnabled(true))
        assertTrue(session.applied.value.filmOn())
        session.controller.value.dispatch(SetColorRenderProfile(ColorRenderProfile.RawrBase))
        assertTrue(session.applied.value.filmOn())
    }

    @Test fun aDngFromElsewhereOpensInTheLookInUse() {
        // The app's own profile field is older than looks: here it still says RAWR while the look is AgX.
        val app = agxLook.copy(colorRenderProfile = ColorRenderProfile.RawrBase)
        val source = RendererRecipe.encode(RendererRecipe.neutral(app))
        val opened = RendererRecipe.decode(RendererRecipe.startingDraft(source, app, captured = false), app)
        assertEquals(ColorRenderProfile.AgX, opened.colorRenderProfile)
        assertEquals(LookTonemap.AgX, opened.effectiveLook().tonemap)
    }

    @Test fun aToneMapperOfTheLookIsRendered() {
        val session = RendererEditorSession(agxLook) {}
        fun pick(mapper: LookTonemap?) = session.controller.value.dispatch(
            SetLook(session.applied.value.effectiveLook().withEditorMapper(mapper, emptyList())))
        pick(LookTonemap.Sigmoid)
        assertEquals(ColorRenderProfile.RawrBase, session.applied.value.colorRenderProfile)
        pick(null)
        assertTrue(session.applied.value.filmSimEnabled)
        pick(LookTonemap.AgX)
        assertFalse(session.applied.value.filmSimEnabled)
        assertEquals(ColorRenderProfile.AgX, session.applied.value.colorRenderProfile)
        assertEquals(12f, session.applied.value.look!!.saturation, 0f)
    }

    /** What the camera writes for a photo with [look]. */
    private fun photo(library: SettingsValues, look: LookSettings): String =
        CaptureRecipe.encode(library.copy(lookEngineEnabled = true, look = look).lookResolved())

    @Test fun aPhotoOpensUnderItsLooksName() {
        val mine = LookSettings(tonemap = LookTonemap.Sigmoid, sigmoidContrast = 2.25f, chroma = -10f, dehazeDistance = .4f,
            localToneInVideo = false)
        val agx = LookSettings(tonemap = LookTonemap.AgX,
            agx = AgxLookData(AgxPreset.Smooth, AgxPreset.Smooth.defaults.with(AgxParameter.Contrast, 3.3f)))
        val film = LookSettings(filmOn = true, film = LookSettings().film.copy(filmExposureEv = .5f, grainAmount = .7f))
        val app = SettingsCatalog.initialState().values.copy(lookEngineEnabled = true, activeLookId = BuiltInLooks.NTRL_ID,
            lookLibrary = LookLibrary().add("Mine", mine, "mine").add("Agx mine", agx, "agx").add("Film mine", film, "film"))
        for ((look, name) in listOf(mine to "Mine", agx to "Agx mine", film to "Film mine",
            BuiltInLooks.byId(BuiltInLooks.AGX_RAWR_ID)!!.look to "AgX RAWR", LookSettings() to "RAWR NTRL")) {
            val opened = RendererRecipe.decode(photo(app, look), app)
            assertEquals(name, opened.editorLookLabel())
            assertEquals(look, opened.look)
        }
        // A look nobody saved has no name; an edit of a saved one keeps its name through the draft.
        assertEquals("Custom", RendererRecipe.decode(photo(app, mine.copy(chroma = 3f)), app).editorLookLabel())
        val session = RendererEditorSession(RendererRecipe.decode(photo(app, mine), app)) {}
        session.controller.value.dispatch(SetLook(mine.copy(chroma = 5f)))
        val again = RendererRecipe.decode(RendererRecipe.encode(session.applied.value), app)
        assertEquals("Mine · Modified", again.editorLookLabel())
        assertEquals(5f, again.look!!.chroma, 0f)
    }

    @Test fun savingHereChangesOnlyThatLookInTheCamera() {
        val before = LookLibrary().add("A", LookSettings(chroma = 1f), "a").add("B", LookSettings(chroma = 2f), "b")
        val camera = before.save("b", LookSettings(chroma = 9f)).add("C", LookSettings(chroma = 3f), "c")  // edited there meanwhile
        val editor = before.save("a", LookSettings(chroma = 5f)).add("D", LookSettings(chroma = 4f), "d")
        val merged = camera.withEdits(before, editor)
        assertEquals(listOf(5f, 9f, 3f, 4f), listOf("a", "b", "c", "d").map { merged.byId(it)!!.look.chroma })
        // A look deleted in the camera does not come back.
        assertEquals(null, before.delete("a").withEdits(before, before.save("a", LookSettings(chroma = 7f))).byId("a"))
    }
}
