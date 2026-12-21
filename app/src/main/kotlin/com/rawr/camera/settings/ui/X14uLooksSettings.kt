package com.rawr.camera.settings.ui

import androidx.compose.runtime.Composable
import com.rawr.camera.settings.architecture.SelectLook
import com.rawr.camera.settings.architecture.SetLook
import com.rawr.camera.settings.architecture.SetLookEngineEnabled
import com.rawr.camera.settings.architecture.RevertLook
import com.rawr.camera.settings.architecture.SaveActiveLook
import com.rawr.camera.settings.architecture.SetLookEnabled
import com.rawr.camera.settings.architecture.SetLooksEnabled
import com.rawr.camera.settings.architecture.SortLooks
import com.rawr.camera.settings.model.LookGroup
import com.rawr.camera.settings.model.LookSort
import com.rawr.camera.settings.model.group
import com.rawr.camera.settings.model.numbers
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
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
            // Dec 22 (user: the list gets too long): grouped (plain stocks folded at first), "n of m" and Show all /
            // Hide all per group, a search across them, and one-time sorts of the shared order.
            LooksShownList(v, dispatch)
        }
    }
}

@Composable
private fun LooksShownList(v: com.rawr.camera.settings.model.SettingsValues, dispatch: SettingsDispatch) {
    val numbers = v.lookLibrary.numbers()
    var query by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var open by androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf(LookGroup.entries.filter { it != LookGroup.PlainStock }.map { it.name })
    }
    SettingsGroup(
        title = "Shown on the capture screen",
        description = "The LOOK tab's All grid lists the shown looks in this order (tone looks, then film looks); long " +
            "press a tile there to move it. A sort below rearranges the order once."
    ) {
        androidx.compose.material3.OutlinedTextField(
            value = query,
            onValueChange = { query = it.replace("\n", "") },
            placeholder = { androidx.compose.material3.Text("Search looks") },
            singleLine = true,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag(SettingsTestTags.row("Looks", "search"))
        )
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.material3.Text("Sort once", style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f))
            LookSort.entries.forEach { sort ->
                CompactPill("By ${sort.label.lowercase()}", selected = false) { dispatch.invoke(SortLooks(sort)) }
            }
        }
    }
    val q = query.trim().lowercase()
    LookGroup.entries.forEach { group ->
        val all = v.lookLibrary.looks.filter { it.group() == group }
        if (all.isEmpty()) return@forEach
        val matching = if (q.isEmpty()) all else all.filter {
            it.name.lowercase().contains(q) || numbers[it.id].orEmpty().lowercase() == q
        }
        if (matching.isEmpty()) return@forEach
        val shown = all.count { it.enabled }
        val expanded = q.isNotEmpty() || group.name in open
        SettingsGroup {
            SettingsRow(
                title = group.label,
                value = "$shown of ${all.size}",
                testTag = SettingsTestTags.row("Looks", "group_${group.name}"),
                onClick = { open = if (group.name in open) open - group.name else open + group.name },
                trailing = {
                    // Show all / Hide all (the last shown look stays, as with its own switch).
                    CompactPill(if (shown == all.size) "Hide all" else "Show all", selected = false) {
                        dispatch.invoke(SetLooksEnabled(all.map { it.id }, shown != all.size))
                    }
                }
            )
            if (expanded) matching.forEach { saved ->
                SettingDivider()
                SettingsSwitchRow(
                    title = "${numbers[saved.id].orEmpty()}  ${saved.name}",
                    checked = saved.enabled,
                    enabled = !saved.enabled || v.lookLibrary.enabled.size > 1,
                    testTag = SettingsTestTags.row("Looks", "shown_${saved.id}")
                ) { dispatch.invoke(SetLookEnabled(saved.id, it)) }
            }
        }
    }
}
