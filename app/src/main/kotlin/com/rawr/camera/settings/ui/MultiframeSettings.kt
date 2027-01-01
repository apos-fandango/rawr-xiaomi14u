package com.rawr.camera.settings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import com.rawr.camera.settings.architecture.*
import com.rawr.camera.settings.model.*

@Composable
internal fun MultiframeSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val enabled = state.values.experimentalMultiframeEnabled
    val tuning = state.values.multiframeTuning
    val spec = { parameter: MultiframeNumericParameter -> MultiframeSpecs.forParameter(parameter) }
    val rexture = tuning.mergeAlgorithm == MultiframeMergeAlgorithm.Rexture
    SettingsPageContainer {
        SettingsGroup(
            description = "Merges several frames into each photo (HDR+ / Rexture). Off: one frame per photo."
        ) {
            SettingsSwitchRow(
                title = "Multiframe",
                checked = enabled
            ) { dispatch.invoke(SetExperimentalMultiframeEnabled(it)) }
        }
        SettingsGroup(
            title = "Merge Algorithm",
            description = "Both merge the burst onto its sharpest frame. HDR+ Quality: cleaner, moving subjects stay sharp. Rexture: more detail on still scenes; above ~56 MP, DNG only."
        ) {
            MultiframeMergeAlgorithm.selectable.forEachIndexed { index, candidate ->
                if (index > 0) SettingDivider()
                SettingsSelectionRow(
                    title = candidate.label,
                    selected = tuning.mergeAlgorithm == candidate,
                    enabled = enabled
                ) { dispatch.invoke(SetMultiframeMergeAlgorithm(candidate)) }
            }
        }
        SettingsGroup(
            title = "Merge When Zoomed",
            description = "The merge for digitally zoomed shots (e.g. 70 mm on the 3.2x)."
        ) {
            val options = listOf<MultiframeMergeAlgorithm?>(null) + MultiframeMergeAlgorithm.selectable
            options.forEachIndexed { index, candidate ->
                if (index > 0) SettingDivider()
                SettingsSelectionRow(
                    title = candidate?.label ?: "Same as normal",
                    selected = state.values.zoomMergeAlgorithm == candidate,
                    enabled = enabled
                ) { dispatch.invoke(SetZoomMergeAlgorithm(candidate)) }
            }
        }
        SettingsGroup(
            title = "Output",
            description = "Double-tap any parameter label to restore its default."
        ) {
            SettingsSwitchRow(
                title = "Chroma Denoise",
                checked = state.values.multiframeChromaDenoise,
                supportingText =
                    "JPEG only. Removes leftover colour noise from the merged image (colour only, brightness grain and detail untouched), with the noise level measured from the merged image. Separate from Image > Denoise, which applies to single frames.",
                enabled = enabled
            ) { dispatch.invoke(SetMultiframeChromaDenoise(it)) }
            SettingDivider()
            if (rexture) {
                SettingsSwitchRow(
                    title = "Rexture Native RGB",
                    checked = state.values.multiframeRextureNativeRgb,
                    supportingText = "JPEG only. Uses Rexture's own merged colour instead of the Demosaic setting: no dots in dark, warm light. Off keeps slightly more of the finest detail in dim light. DNG unchanged.",
                    enabled = enabled
                ) { dispatch.invoke(SetMultiframeRextureNativeRgb(it)) }
                SettingDivider()
                SettingsSwitchRow(
                    title = "Rexturation",
                    checked = state.values.multiframeRextureDetailRestore,
                    supportingText = "Recovers fine detail the merge softens. Slightly more grain.",
                    enabled = enabled,
                    testTag = SettingsTestTags.row("Multiframe", "rexturation")
                ) { dispatch.invoke(SetMultiframeRextureDetailRestore(it)) }
                SettingDivider()
                DropdownChoiceRow(
                    title = "Rexturation Grain",
                    selected = state.values.multiframeRextureGrain,
                    values = MultiframeRextureGrain.entries,
                    label = { it.label },
                    enabled = enabled && state.values.multiframeRextureDetailRestore,
                    optionText = {
                        when (it) {
                            MultiframeRextureGrain.Even -> "Keeps a fine, even grain; faint texture is a little softer"
                            MultiframeRextureGrain.Full -> "Rexturation at full strength, as before the grain change: more texture and more grain"
                        }
                    },
                    testTag = SettingsTestTags.row("Multiframe", "rexturation_grain")
                ) { dispatch.invoke(SetMultiframeRextureGrain(it)) }
                SettingDivider()
                DropdownChoiceRow(
                    title = "Rexolution",
                    selected = state.values.multiframeRexolution,
                    values = MultiframeRexolution.entries,
                    label = { it.label },
                    enabled = enabled,
                    optionText = {
                        when (it) {
                            MultiframeRexolution.Off -> "Merges as usual"
                            MultiframeRexolution.Zoomed -> "28 mm, 35 mm and other zooms: real detail instead of an enlarged crop"
                            MultiframeRexolution.All -> "Zoomed photos, and 24 MP photos without zoom. Files are much larger"
                        }
                    },
                    testTag = SettingsTestTags.row("Multiframe", "rexolution")
                ) { dispatch.invoke(SetMultiframeRexolution(it)) }
                SettingDivider()
                SettingsSwitchRow(
                    title = "Long Frames",
                    checked = state.values.multiframeRextureLongFrame,
                    supportingText = "Experimental. Takes up to two longer exposures after the shutter for cleaner shadows on lenses that merge viewfinder frames. Maximum Frames includes the long frames.",
                    enabled = enabled && tuning.maxFrames >= 3,
                    testTag = SettingsTestTags.row("Multiframe", "long_frame")
                ) { dispatch.invoke(SetMultiframeRextureLongFrame(it)) }
                SettingDivider()
                DropdownChoiceRow(
                    title = "CPU Alignment",
                    selected = state.values.multiframeCpuAlign,
                    values = MultiframeCpuAlign.entries,
                    label = { it.label },
                    enabled = enabled,
                    optionText = {
                        when (it) {
                            MultiframeCpuAlign.Auto -> "Only on phones whose graphics chip is slow at alignment (learned from your shots)"
                            MultiframeCpuAlign.On -> "Always; can cost a few percent on a fast phone"
                            MultiframeCpuAlign.Off -> "The graphics chip aligns every frame"
                        }
                    },
                    testTag = SettingsTestTags.row("Multiframe", "cpu_align")
                ) { dispatch.invoke(SetMultiframeCpuAlign(it)) }
            }
            SettingDivider()
            MultiframeSlider(spec(MultiframeNumericParameter.MaxFrames), tuning, enabled, dispatch)
        }
    }
}

@Composable
private fun MultiframeSlider(
    spec: MultiframeNumericSpec,
    tuning: MultiframeTuning,
    enabled: Boolean,
    dispatch: SettingsDispatch
) {
    StandaloneNumericSliderRow(
        identity = "mf_${spec.parameter.name}",
        label = spec.label,
        supportingText = spec.supportingText,
        minimum = spec.minimum,
        maximum = spec.maximum,
        step = spec.step,
        decimals = spec.decimals,
        value = tuning.value(spec.parameter).coerceIn(spec.minimum, spec.maximum),
        enabled = enabled,
        defaultValue = spec.defaultValue,
        unit = spec.unit,
        valueFormatter = null
    ) { dispatch.invoke(SetMultiframeNumericValue(spec.parameter, it)) }
}
