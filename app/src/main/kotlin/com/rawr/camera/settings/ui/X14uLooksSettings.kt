package com.rawr.camera.settings.ui

import androidx.compose.runtime.Composable
import com.rawr.camera.settings.architecture.SelectLook
import com.rawr.camera.settings.architecture.SetLook
import com.rawr.camera.settings.architecture.SetLookEngineEnabled
import com.rawr.camera.settings.architecture.RevertLook
import com.rawr.camera.settings.architecture.SaveActiveLook
import com.rawr.camera.settings.architecture.SetLookEnabled
import com.rawr.camera.settings.model.numbers
import com.rawr.camera.settings.model.SettingsUiState
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.settings.model.isLookModified

/**
 * X14U Rextone (Dec 21, see "Rawr X14U - rextone plan"): Ed's look engine (#230) without his own Rextone screens.
 * Step 2: the engine switch, the look in use, its Local tone and Dehaze. Step 3: the looks shown on the capture
 * screen (the film recipes are film looks there). The look editor comes in step 4. Off, the app renders as before.
 */
@Composable
internal fun X14uLooksSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsPageContainer {
        SettingsGroup {
            SettingsSwitchRow(
                title = "Rextone engine (experimental)",
                checked = v.lookEngineEnabled,
                supportingText = if (v.lookEngineEnabled)
                    "Photos, video and the viewfinder render through the look below. The Look button's LOOK tab and the look pill choose it"
                else "Off: rendering as before. On: your film recipes become film looks, and today's settings a look of your own, so the picture doesn't change",
                testTag = SettingsTestTags.row("Looks", "engine")
            ) { dispatch.invoke(SetLookEngineEnabled(it)) }
        }
        if (v.lookEngineEnabled) {
            val looks = v.lookLibrary.enabled
            val active = v.lookLibrary.resolve(v.activeLookId)
            val look = v.effectiveLook()
            SettingsGroup {
                DropdownChoiceRow(
                    title = "Look",
                    selected = active.id,
                    values = looks.map { it.id },
                    label = { id -> looks.firstOrNull { it.id == id }?.name ?: id },
                    supportingText = if (v.isLookModified()) "Changed since saved" else null,
                    testTag = SettingsTestTags.row("Looks", "look")
                ) { dispatch.invoke(SelectLook(it)) }
                SettingDivider()
                SettingsSwitchRow(
                    title = "Local tone",
                    checked = look.localToneOn,
                    supportingText = "Brings shadows and highlights in where the scene's range is wider than the picture's",
                    testTag = SettingsTestTags.row("Looks", "local_tone")
                ) { dispatch.invoke(SetLook(look.copy(localToneOn = it))) }
                SettingDivider()
                SettingsSwitchRow(
                    title = "Dehaze",
                    checked = look.dehazeOn,
                    supportingText = "Takes haze out of distant parts of the picture",
                    testTag = SettingsTestTags.row("Looks", "dehaze")
                ) { dispatch.invoke(SetLook(look.copy(dehazeOn = it))) }
                if (v.isLookModified()) {
                    SettingDivider()
                    SettingsRow(
                        title = "Save changes to this look",
                        enabled = !active.builtIn,
                        supportingText = if (active.builtIn) "A built-in look can't be changed" else null,
                        testTag = SettingsTestTags.row("Looks", "save"),
                        onClick = { dispatch.invoke(SaveActiveLook) }
                    )
                    SettingDivider()
                    SettingsRow(
                        title = "Revert to the saved look",
                        testTag = SettingsTestTags.row("Looks", "revert"),
                        onClick = { dispatch.invoke(RevertLook) }
                    )
                }
            }
            // X14U step 3: which looks the capture screen lists (hidden ones stay here; the last shown one can't go).
            val numbers = v.lookLibrary.numbers()
            SettingsGroup(title = "Shown on the capture screen") {
                v.lookLibrary.looks.forEachIndexed { i, saved ->
                    if (i > 0) SettingDivider()
                    SettingsSwitchRow(
                        title = "${numbers[saved.id].orEmpty()}  ${saved.name}",
                        checked = saved.enabled,
                        enabled = !saved.enabled || v.lookLibrary.enabled.size > 1,
                        supportingText = if (saved.look.filmOn) "Film look" else null,
                        testTag = SettingsTestTags.row("Looks", "shown_${saved.id}")
                    ) { dispatch.invoke(SetLookEnabled(saved.id, it)) }
                }
            }
        }
    }
}
