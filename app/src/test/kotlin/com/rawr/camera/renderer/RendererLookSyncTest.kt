package com.rawr.camera.renderer

import com.rawr.camera.settings.architecture.SetAgxPreset
import com.rawr.camera.settings.architecture.SetAgxValue
import com.rawr.camera.settings.architecture.SetColorRenderProfile
import com.rawr.camera.settings.architecture.SetFilmSimEnabled
import com.rawr.camera.settings.model.AgxLookData
import com.rawr.camera.settings.model.AgxParameter
import com.rawr.camera.settings.model.AgxPreset
import com.rawr.camera.settings.model.ColorRenderProfile
import com.rawr.camera.settings.model.LookSettings
import com.rawr.camera.settings.model.LookTonemap
import com.rawr.camera.settings.model.SettingsCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererLookSyncTest {
    private val agxLook = SettingsCatalog.initialState().values.copy(
        lookEngineEnabled = true, colorRenderProfile = ColorRenderProfile.AgX,
        look = LookSettings(tonemap = LookTonemap.AgX, agx = AgxLookData.Rawr, saturation = 12f))

    @Test fun theProfileTextFollowsTheChoice() {
        val session = RendererEditorSession(agxLook) {}
        fun now() = session.applied.value
        session.controller.value.dispatch(SetColorRenderProfile(ColorRenderProfile.RawrBase))
        assertEquals(ColorRenderProfile.RawrBase.label, now().editorProfileLabel())
        assertEquals(LookTonemap.Ntrl, now().look?.tonemap)
        assertEquals(12f, now().look?.saturation)
        session.controller.value.dispatch(SetColorRenderProfile(ColorRenderProfile.SRgb))
        assertEquals(ColorRenderProfile.SRgb.label, now().editorProfileLabel())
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

    @Test fun aLooksOwnToneMapperIsNamedUntilAProfileIsChosen() {
        val sigmoid = agxLook.copy(colorRenderProfile = ColorRenderProfile.RawrBase, look = LookSettings(tonemap = LookTonemap.Sigmoid))
        assertEquals(LookTonemap.Sigmoid.label, sigmoid.editorProfileLabel())
        val session = RendererEditorSession(sigmoid) {}
        session.controller.value.dispatch(SetColorRenderProfile(ColorRenderProfile.RawrBase))
        assertEquals(ColorRenderProfile.RawrBase.label, session.applied.value.editorProfileLabel())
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
}
