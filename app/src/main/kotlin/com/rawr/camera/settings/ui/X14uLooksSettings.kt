package com.rawr.camera.settings.ui

import androidx.compose.runtime.Composable
import com.rawr.camera.settings.architecture.SelectLook
import com.rawr.camera.settings.architecture.SetLook
import com.rawr.camera.settings.architecture.SetLookEngineEnabled
import com.rawr.camera.settings.architecture.RevertLook
import com.rawr.camera.settings.architecture.SaveActiveLook
import com.rawr.camera.settings.model.SettingsUiState
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.settings.model.isLookModified

/**
 * X14U Rextone, step 2 (Dec 21, see "Rawr X14U - rextone plan"): Ed's look engine (#230) is in, his own Rextone
 * screens are not (our capture screen and look editor come in steps 3 and 4). Until then this page is the way in:
 * the engine switch, the look in use, and the look's Local tone and Dehaze. Off, the app renders exactly as before.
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
                    "Photos and the viewfinder render through the look below. Video keeps its own rendering for now"
                else "Off: rendering as before. On: today's settings become a look of your own, so the picture doesn't change",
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
        }
    }
}
