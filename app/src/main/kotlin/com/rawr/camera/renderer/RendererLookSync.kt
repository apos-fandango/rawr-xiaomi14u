package com.rawr.camera.renderer

import com.rawr.camera.settings.architecture.SetColorRenderProfile
import com.rawr.camera.settings.architecture.SettingsAction
import com.rawr.camera.settings.model.AgxLookData
import com.rawr.camera.settings.model.ColorRenderProfile
import com.rawr.camera.settings.model.LookTonemap
import com.rawr.camera.settings.model.SettingsValues

/*
 * X14U (Jan 2, 2027; user: "the profile text does not update with a selection"). The recipe the editor renders from holds the
 * profile fields (profile, LUT, AgX values); with looks on, the texts and sliders read the look. A choice changed one of
 * the two and not the other, so the text stayed, or the picture did.
 */

/** The profile's name, as rendered. */
internal fun SettingsValues.editorProfileLabel(): String {
    val lut = userLutProfiles.firstOrNull { it.id == selectedUserLutProfileId }?.takeIf { colorRenderProfile == ColorRenderProfile.UserLut }
    val mapper = if (lookEngineEnabled) effectiveLook().tonemap else LookTonemap.Ntrl
    return when {
        lut != null -> lut.name.ifBlank { colorRenderProfile.label }
        // Sigmoid, filmic rgb and the curves run on top of the RAWR profile.
        colorRenderProfile == ColorRenderProfile.RawrBase && mapper.shaderKind != 0 -> mapper.label
        else -> colorRenderProfile.label
    }
}

/** [after] an editor action, with the look and the profile fields saying the same: the one the action changed leads. */
internal fun lookAndProfileAlike(action: SettingsAction, before: SettingsValues, after: SettingsValues): SettingsValues {
    if (!after.lookEngineEnabled) return after
    if (before.look != after.look) {
        // The editor shows photos, whatever mode the camera is in.
        val fields = after.copy(captureModeId = "photo").lookResolved().copy(captureModeId = after.captureModeId)
        // A look knows no sRGB profile: one chosen here stays until another is.
        val keepsSRgb = after.colorRenderProfile == ColorRenderProfile.SRgb && after.effectiveLook().tonemap == LookTonemap.Ntrl
        return if (keepsSRgb) fields.copy(colorRenderProfile = ColorRenderProfile.SRgb) else fields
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
