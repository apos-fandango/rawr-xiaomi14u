package com.rawr.camera.renderer

import com.rawr.camera.settings.architecture.SetColorRenderProfile
import com.rawr.camera.settings.architecture.SettingsAction
import com.rawr.camera.settings.model.AgxLookData
import com.rawr.camera.settings.model.ColorRenderProfile
import com.rawr.camera.settings.model.LookLibrary
import com.rawr.camera.settings.model.LookSettings
import com.rawr.camera.settings.model.LookTonemap
import com.rawr.camera.settings.model.SettingsValues

/*
 * X14U (Jan 2, 2027; user: "the profile text does not update with a selection"). The recipe the editor renders from holds the
 * profile fields (profile, LUT, AgX values); with looks on, the texts and sliders read the look. A choice changed one of
 * the two and not the other, so the text stayed, or the picture did.
 */

/** [after] an editor action, with the look and the profile fields saying the same: the one the action changed leads. */
internal fun lookAndProfileAlike(action: SettingsAction, before: SettingsValues, after: SettingsValues): SettingsValues {
    if (!after.lookEngineEnabled) return after
    if (before.look != after.look) {
        // The editor shows photos, whatever mode the camera is in.
        return after.copy(captureModeId = "photo").lookResolved().copy(captureModeId = after.captureModeId)
    }
    val agx = AgxLookData(after.agxPreset, after.agxValuesFor(after.agxPreset))
    val changed = action is SetColorRenderProfile || before.colorRenderProfile != after.colorRenderProfile ||
        before.selectedUserLutProfileId != after.selectedUserLutProfileId ||
        (after.colorRenderProfile == ColorRenderProfile.AgX &&
            agx != AgxLookData(before.agxPreset, before.agxValuesFor(before.agxPreset)))
    if (!changed) return after
    val look = after.effectiveLook()
    return after.copy(look = when (after.colorRenderProfile) {
        ColorRenderProfile.AgX -> look.copy(tonemap = LookTonemap.AgX, technicalLutId = null, agx = agx)
        ColorRenderProfile.UserLut -> look.copy(tonemap = LookTonemap.TechnicalLut, technicalLutId = after.selectedUserLutProfileId)
        else -> look.copy(tonemap = LookTonemap.Ntrl, technicalLutId = null)
    })
}

/** Whether [a] and [b] draw a photo alike: what a recipe keeps of a look (settings of stages that are off are not in it). */
internal fun rendersAlike(a: LookSettings, b: LookSettings): Boolean =
    a.renderProfile == b.renderProfile && a.filmOn == b.filmOn && a.lookLutId == b.lookLutId &&
        (a.renderProfile != ColorRenderProfile.UserLut || a.technicalLutId == b.technicalLutId) &&
        (a.renderProfile != ColorRenderProfile.AgX || (a.agx ?: AgxLookData.Rawr) == (b.agx ?: AgxLookData.Rawr)) &&
        (!a.filmOn || a.film == b.film) && a.toControls().contentEquals(b.toControls())

/**
 * A photo's recipe has its look's settings and not its name. These values with the saved look they came from in use:
 * [savedId] from an earlier edit, else the saved look that draws the same; none of them leaves the look nameless.
 */
internal fun SettingsValues.withKnownLook(savedId: String?): SettingsValues {
    val current = look ?: return this
    if (!lookEngineEnabled) return this
    val own = if (current.renderProfile == ColorRenderProfile.AgX && current.agx == null)
        current.copy(agx = AgxLookData(agxPreset, agxValuesFor(agxPreset))) else current
    val named = lookLibrary.byId(savedId)
    val same = named?.takeIf { rendersAlike(it.look, own) }
        ?: if (named == null) lookLibrary.looks.firstOrNull { rendersAlike(it.look, own) } else null
    return copy(look = same?.look ?: own, activeLookId = (same ?: named)?.id)
}

/** These looks with the ones added or changed between [before] and [after] (an editor's own edits, not its older copy). */
internal fun LookLibrary.withEdits(before: LookLibrary, after: LookLibrary): LookLibrary = after.looks.fold(this) { all, edited ->
    when {
        before.byId(edited.id)?.look == edited.look -> all
        all.byId(edited.id) != null -> all.save(edited.id, edited.look)
        before.byId(edited.id) == null -> all.add(edited.name, edited.look, edited.id)
        else -> all  // deleted in the camera meanwhile
    }
}
