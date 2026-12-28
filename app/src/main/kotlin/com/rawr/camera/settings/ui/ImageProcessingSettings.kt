package com.rawr.camera.settings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.rawr.camera.settings.architecture.*
import com.rawr.camera.settings.model.*

@Composable
internal fun HighlightReconstructionSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("Highlight Reconstruction")) {
        HighlightReconstructionGroup(state, dispatch)
    }
}

@Composable
internal fun HighlightReconstructionGroup(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsGroup(description = "Rebuilds clipped colour so blown areas stay detailed or white, not magenta. Photo and Video each use their own method. Video: per mode in Video Encoder → Real-time profiles.") {
        PhotoVideoTargetSelector(
            photoOn = v.photoHighlightEnabled,
            videoOn = v.videoHighlightEnabled,
            onPhotoChange = { dispatch.invoke(SetPhotoHighlightEnabled(it)) },
            onVideoChange = { dispatch.invoke(SetVideoHighlightEnabled(it)) }
        )
    }
    SettingsGroup(title = "Photo") {
        HighlightMethodOptions(
            selectedMethod = v.photoHighlightMethod,
            selectionEnabled = v.photoHighlightEnabled,
            strengthEnabled = v.photoHighlightEnabled,
            threshold = v.photoHighlightThreshold,
            compression = v.photoHighlightCompression,
            compressionDefault = 45f,
            thresholdIdentity = "highlight_threshold_photo",
            onMethod = { dispatch.invoke(SetPhotoHighlightMethod(it)) },
            onThreshold = { dispatch.invoke(SetPhotoHighlightThreshold(it)) },
            onCompression = { dispatch.invoke(SetPhotoHighlightCompression(it)) }
        )
        SettingDivider()
        // X14U (Dec 28, user: a lit patch in a dark room came out white).
        SettingsSwitchRow(
            title = "Keep bright areas",
            checked = v.keepBrightAreas && v.lookEngineEnabled,
            value = if (v.lookEngineEnabled) "In dark scenes" else "Needs Rextone looks",
            supportingText = "Photos in the dark are brightened after the sensor, which can turn a lit spot white while the " +
                "RAW still holds it. On brings such spots back down with their detail and leaves the rest as bright. For " +
                "Photo mode and its viewfinder. Lamps, and what the sensor itself clipped, stay white.",
            enabled = v.lookEngineEnabled,
            testTag = SettingsTestTags.row("Highlight Reconstruction", "keep_bright_areas")
        ) { dispatch.invoke(SetKeepBrightAreas(it)) }
    }
    SettingsGroup(title = "Video") {
        HighlightMethodOptions(
            selectedMethod = v.videoHighlightMethod,
            selectionEnabled = v.videoHighlightEnabled,
            strengthEnabled = v.videoHighlightEnabled,
            threshold = v.videoHighlightThreshold,
            compression = v.videoHighlightCompression,
            compressionDefault = 100f,
            thresholdIdentity = "highlight_threshold_video",
            onMethod = { dispatch.invoke(SetVideoHighlightMethod(it)) },
            onThreshold = { dispatch.invoke(SetVideoHighlightThreshold(it)) },
            onCompression = { dispatch.invoke(SetVideoHighlightCompression(it)) }
        )
    }
}

@Composable
private fun HighlightMethodOptions(
    selectedMethod: Int,
    selectionEnabled: Boolean,
    strengthEnabled: Boolean,
    threshold: Float,
    compression: Float,
    compressionDefault: Float,
    thresholdIdentity: String,
    onMethod: (Int) -> Unit,
    onThreshold: (Float) -> Unit,
    onCompression: (Float) -> Unit
) {
    SettingsSelectionRow(
        title = "Color propagation",
        supportingText = "Fills clipped areas with colour from their edges. Fast.",
        selected = selectedMethod == 0,
        enabled = selectionEnabled,
        onClick = { onMethod(0) }
    )
    SettingDivider()
    SettingsSelectionRow(
        title = "Inpaint Opposed (Coloropp)",
        supportingText = "Rebuilds each clipped channel from the others nearby. Most natural; slower.",
        selected = selectedMethod == 1,
        enabled = selectionEnabled,
        onClick = { onMethod(1) }
    )
    if (selectedMethod == 1) {
        SettingDivider()
        StandaloneNumericSliderRow(
            identity = "${thresholdIdentity}",
            label = "Highlight threshold",
            supportingText = "Higher rebuilds more near-clipped pixels; too high greys bright colours.",
            minimum = 0.5f, maximum = 2f, step = 0.05f, decimals = 2,
            value = threshold, defaultValue = 1f, enabled = strengthEnabled
        ) { onThreshold(it) }
        SettingDivider()
        StandaloneNumericSliderRow(
            identity = "${thresholdIdentity}_compression",
            label = "Highlight compression",
            supportingText = "How softly highlights roll off to white. Higher: more highlight detail, flatter brights.",
            minimum = 0f, maximum = 300f, step = 1f, decimals = 0,
            value = compression, defaultValue = compressionDefault, enabled = strengthEnabled
        ) { onCompression(it) }
    }
}

private fun dynamicRangeSummary(v: SettingsValues): String {
    val photo = when (v.photoDynamicRange()) {
        DynamicRangeMethod.Local -> "Local +${"%.1f".format(java.util.Locale.US, v.localToneShadowsEv)} EV"
        DynamicRangeMethod.Global -> "Global ${v.autoKeyExposure.label}"
        DynamicRangeMethod.Off -> "Off"
    }
    val video = if (v.videoDynamicRange() == DynamicRangeMethod.Off) "Off" else "Global ${v.videoAutoKeyExposure.label}"
    return "Photo $photo · Video $video"
}

/** Image > Rendering > Dynamic Range: fitting the scene's range before Tone Mapping. */
@Composable
internal fun DynamicRangeSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("DynamicRange")) {
        SettingsGroup(
            title = "Photo",
            description = "Lifts shadows to fit high-contrast scenes; highlights stay. JPEG and viewfinder only."
        ) {
            val method = v.photoDynamicRange()
            CompactChoiceRow(visibleDynamicRangeMethods, method, { it.label }) {
                when (it) {
                    DynamicRangeMethod.Off -> {
                        dispatch.invoke(SetLocalTone(mode = PhotoToneMapping.Adaptive))
                        dispatch.invoke(SetAutoKeyExposure(AutoKeyExposure.Off))
                    }
                    DynamicRangeMethod.Global -> {
                        dispatch.invoke(SetLocalTone(mode = PhotoToneMapping.Adaptive))
                        if (v.autoKeyExposure == AutoKeyExposure.Off) dispatch.invoke(SetAutoKeyExposure(AutoKeyExposure.Medium))
                    }
                    DynamicRangeMethod.Local -> dispatch.invoke(SetLocalTone(mode = PhotoToneMapping.Local))
                }
            }
            ChoiceSummary(method.summary)
            when (method) {
                DynamicRangeMethod.Local -> if (LOCAL_TONE_CONTROLS_VISIBLE) {
                    SettingDivider()
                    StandaloneNumericSliderRow(
                        identity = "local_tone_shadows",
                        label = "Strength",
                        supportingText = "How much shadows may be lifted. Lowered automatically in noisy frames.",
                        minimum = LocalToneLimits.MIN_SHADOWS_EV,
                        maximum = LocalToneLimits.MAX_SHADOWS_EV,
                        step = .1f,
                        decimals = 1,
                        unit = "EV",
                        value = v.localToneShadowsEv,
                        defaultValue = LocalToneLimits.DEFAULT_SHADOWS_EV
                    ) { dispatch.invoke(SetLocalTone(shadowsEv = it)) }
                    val tuning = v.localToneTuning
                    SettingDivider()
                    StandaloneNumericSliderRow(
                        identity = "local_tone_highlights", label = "Highlight protection",
                        supportingText = "Uses a darker exposure for bright areas. Higher: stronger highlight reduction.",
                        minimum = LocalToneLimits.MIN_HIGHLIGHTS_EV, maximum = LocalToneLimits.MAX_HIGHLIGHTS_EV, step = .1f, decimals = 1, unit = "EV",
                        value = tuning.highlightsEv, defaultValue = LocalToneLimits.DEFAULT_HIGHLIGHTS_EV
                    ) { dispatch.invoke(SetLocalTone(tuning = tuning.copy(highlightsEv = it))) }
                    SettingDivider()
                    StandaloneNumericSliderRow(
                        identity = "local_tone_selectivity", label = "Exposure selectivity",
                        supportingText = "Higher: stronger separation of shadows and highlights. Lower: gentler blending.",
                        minimum = 3f, maximum = 5f, step = .1f, decimals = 1,
                        value = tuning.sigma, defaultValue = 5f
                    ) { dispatch.invoke(SetLocalTone(tuning = tuning.copy(sigma = it))) }
                    SettingDivider()
                    StandaloneNumericSliderRow(
                        identity = "local_tone_scale", label = "Blend scale",
                        supportingText = "Higher: blends brightness across larger areas and changes local contrast.",
                        minimum = 1f, maximum = 3f, step = 1f, decimals = 0,
                        value = (tuning.coarsestMip - 5).toFloat(), defaultValue = 1f
                    ) { dispatch.invoke(SetLocalTone(tuning = tuning.copy(coarsestMip = it.toInt() + 5))) }
                    SettingDivider()
                    StandaloneNumericSliderRow(
                        identity = "local_tone_shadow_detail", label = "Shadow detail",
                        supportingText = "Detail and grain kept in dark, flat areas that Local would otherwise smooth. Higher: more detail, and more shadow noise.",
                        minimum = 0f, maximum = 1f, step = .05f, decimals = 2,
                        value = tuning.shadowDetail, defaultValue = LocalToneLimits.DEFAULT_SHADOW_DETAIL
                    ) { dispatch.invoke(SetLocalTone(tuning = tuning.copy(shadowDetail = it))) }
                    SettingDivider()
                    SettingsSwitchRow(title = "Local contrast boost", checked = tuning.boostLocalContrast,
                        supportingText = "Restores mid-tone contrast that shadow / highlight balancing flattens. Can look crunchy.") {
                        dispatch.invoke(SetLocalTone(tuning = tuning.copy(boostLocalContrast = it)))
                    }
                    ChoiceSummary("Wide ranges (up to 5 EV of lift, 4 EV of highlight reduction). Strong combinations exaggerate edges and noise; leave contrast boost off for a softer look.")
                    androidx.compose.material3.TextButton(onClick = {
                        dispatch.invoke(SetLocalTone(shadowsEv = LocalToneLimits.DEFAULT_SHADOWS_EV, tuning = LocalToneTuning()))
                    }) { Text("Reset local tone") }
                }
                DynamicRangeMethod.Global -> {
                    SettingDivider()
                    ChoiceLabel("Strength")
                    CompactChoiceRow(globalDynamicRangeStrengths, v.autoKeyExposure, { it.label }) {
                        dispatch.invoke(SetAutoKeyExposure(it))
                    }
                    ChoiceSummary(v.autoKeyExposure.summary)
                }
                DynamicRangeMethod.Off -> Unit
            }
        }
        SettingsGroup(
            title = "Video",
            description = "Video uses the global curve. Not applied to LOG."
        ) {
            val method = v.videoDynamicRange()
            CompactChoiceRow(listOf(DynamicRangeMethod.Off, DynamicRangeMethod.Global), method, { it.label }) {
                dispatch.invoke(
                    SetAutoKeyExposure(
                        if (it == DynamicRangeMethod.Off) AutoKeyExposure.Off
                        else v.videoAutoKeyExposure.takeIf { s -> s != AutoKeyExposure.Off } ?: AutoKeyExposure.Medium,
                        video = true
                    )
                )
            }
            ChoiceSummary(method.summary)
            if (method == DynamicRangeMethod.Global) {
                SettingDivider()
                ChoiceLabel("Strength")
                CompactChoiceRow(globalDynamicRangeStrengths, v.videoAutoKeyExposure, { it.label }) {
                    dispatch.invoke(SetAutoKeyExposure(it, video = true))
                }
                ChoiceSummary(v.videoAutoKeyExposure.summary)
            }
        }
    }
}

@Composable
private fun ChoiceLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
    )
}

@Composable
private fun ChoiceSummary(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
    )
}

private fun highlightMethodLabel(method: Int): String =
    if (method == 1) "Inpaint Opposed" else "Color propagation"

@Composable
internal fun ImageSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("Image")) {
        SettingsGroup(title = "Rendering") {
            // X14U Rextone step 2: the look engine's way in until our capture screen and editor carry it.
            SettingsRow(
                "Rextone looks",
                if (v.lookEngineEnabled) v.lookLibrary.resolve(v.activeLookId).name else "Off",
                testTag = SettingsTestTags.row("Image", "rextone"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.Looks)) }
            )
            SettingDivider()
            SettingsRow(
                "Dynamic Range",
                dynamicRangeSummary(v),
                testTag = SettingsTestTags.row("Image", "dynamic_range"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.DynamicRange)) }
            )
            SettingDivider()
            SettingsRow(
                "Tone & Color",
                "Tone mapping, look and tone controls",
                testTag = SettingsTestTags.row("Image", "tone_color"),
                onClick = {
                    dispatch.invoke(OpenSection(SettingsSection.ImageTone))
                }
            )
            SettingDivider()
            ToggleSubmenuRow(
                title = "Film Simulation",
                checked = v.filmSimEnabled,
                value = if (v.filmSimEnabled) com.rawr.camera.settings.model.FilmStocks.films.getOrElse(v.filmSimLook.film) { "" } else "Off",
                testTag = SettingsTestTags.row("Image", "film_simulation"),
                onOpen = { dispatch.invoke(OpenSection(SettingsSection.FilmSim)) },
                onCheckedChange = { dispatch.invoke(SetFilmSimEnabled(it)) }
            )
        }
        // Dec 27 (user, after a mod Adam Muhammad posted): one long Enhancement list before. What touches the RAW itself
        // is under Settings → RAW.
        SettingsGroup(title = "Detail") {
            // X14U (Nov 29): demosaic, sharpening, defringe and false colour are lens settings where a lens sets its
            // own (Lens settings → Overrides); these rows are the value for every other lens.
            val perLens = com.rawr.camera.settings.model.lensDetailSummary(v)
            if (perLens.isNotEmpty()) {
                SettingsRow(
                    title = "Set per lens",
                    supportingText = perLens + ". The rows below apply to the other lenses.",
                    testTag = SettingsTestTags.row("Image", "per_lens")
                )
                SettingDivider()
            }
            SettingsRow(
                "Demosaic",
                if (v.videoFccEnabled) {
                    "Photo FCC ${v.photoFccSteps} · Video FCC on"
                } else {
                    "Photo FCC ${v.photoFccSteps} · Video FCC off"
                },
                testTag = SettingsTestTags.row("Image", "demosaic"),
                onClick = {
                    dispatch.invoke(OpenSection(SettingsSection.Demosaic))
                }
            )
            SettingDivider()
            SettingsRow(
                title = "Denoise",
                value = photoVideoSummary(v.photoDenoise is DenoiseConfig.Wavelet, v.videoDenoiseEnabled),
                testTag = SettingsTestTags.row("Image", "denoise"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.Denoise)) }
            )
            SettingDivider()
            CaptureSharpeningRows(state, dispatch)
            SettingDivider()
            SettingsRow(
                title = "Defringe",
                value = photoVideoSummary(v.photoDefringeEnabled, v.videoDefringeEnabled),
                testTag = SettingsTestTags.row("Image", "defringe"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.Defringe)) }
            )
        }
        SettingsGroup(title = "Optics") {
            SettingsRow(
                title = "Lens shading",
                value = photoVideoSummary(v.photoLensShadingEnabled, v.videoLensShadingEnabled),
                testTag = SettingsTestTags.row("Image", "lens_shading"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.LensShading)) }
            )
            SettingDivider()
            SettingsRow(
                title = "Distortion correction",
                value = photoVideoSummary(v.distortionCorrectionEnabled, v.videoDistortionCorrectionEnabled),
                testTag = SettingsTestTags.row("Image", "distortion"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.Distortion)) }
            )
        }
        SettingsGroup(title = "Highlights") {
            SettingsRow(
                title = "Highlight reconstruction",
                value = photoVideoSummary(v.photoHighlightEnabled, v.videoHighlightEnabled),
                testTag = SettingsTestTags.row("Image", "highlight_reconstruction"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.HighlightReconstruction)) }
            )
        }
    }
}

@Composable
internal fun DemosaicSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    SettingsPageContainer {
        DemosaicGroup(state, dispatch)
    }
}

@Composable
internal fun DemosaicGroup(state: SettingsUiState, dispatch: SettingsDispatch) {
    SettingsGroup(
        title = "Demosaic · Photo",
        description = "Turns the sensor's red / green / blue mosaic into full-colour pixels. Photos only."
    ) {
        SettingsSelectionRow(
            title = "AMaZE",
            supportingText = "Most detail, slowest. Can leave maze patterns in noisy skies and walls.",
            selected = state.values.demosaicAlgorithm == DemosaicAlgorithm.Amaze,
            onClick = { dispatch.invoke(SetDemosaicAlgorithm(DemosaicAlgorithm.Amaze)) }
        )
        SettingDivider()
        SettingsSelectionRow(
            title = "AMaZE + VNG4",
            supportingText = "AMaZE on detail, VNG4 on flat areas: no maze patterns.",
            selected = state.values.demosaicAlgorithm == DemosaicAlgorithm.DualAmazeVng4,
            onClick = { dispatch.invoke(SetDemosaicAlgorithm(DemosaicAlgorithm.DualAmazeVng4)) }
        )
        SettingDivider()
        SettingsSelectionRow(
            title = "RCD",
            supportingText = "Nearly AMaZE's detail, faster, cleaner on stars and lights. Good default.",
            selected = state.values.demosaicAlgorithm == DemosaicAlgorithm.Rcd,
            onClick = { dispatch.invoke(SetDemosaicAlgorithm(DemosaicAlgorithm.Rcd)) }
        )
        SettingDivider()
        SettingsSelectionRow(
            title = "VNG4",
            supportingText = "Softer, fewest artefacts. For noisy low-light shots.",
            selected = state.values.demosaicAlgorithm == DemosaicAlgorithm.Vng4,
            onClick = { dispatch.invoke(SetDemosaicAlgorithm(DemosaicAlgorithm.Vng4)) }
        )
        SettingDivider()
        SettingsSelectionRow(
            title = "RCD + VNG4",
            supportingText = "RCD on detail, VNG4 on flat areas: smoother noisy skies.",
            selected = state.values.demosaicAlgorithm == DemosaicAlgorithm.DualRcdVng4,
            onClick = { dispatch.invoke(SetDemosaicAlgorithm(DemosaicAlgorithm.DualRcdVng4)) }
        )
        if (state.values.demosaicAlgorithm == DemosaicAlgorithm.DualRcdVng4 ||
            state.values.demosaicAlgorithm == DemosaicAlgorithm.DualAmazeVng4
        ) {
            SettingDivider()
            SettingsSwitchRow(
                title = "Auto threshold",
                checked = state.values.dualAutoContrast,
                supportingText = "Sets per photo where flat areas (VNG4) end. Off: set it below; higher = more VNG4."
            ) { dispatch.invoke(SetDualAutoContrast(it)) }
            SettingDivider()
            StandaloneNumericSliderRow(
                identity = "dual_contrast_threshold",
                label = "Contrast threshold",
                minimum = 0f,
                maximum = 100f,
                step = 1f,
                decimals = 0,
                value = state.values.dualContrastPercent,
                defaultValue = 20f, // X14U (Dec 14): double tap resets
            enabled = !state.values.dualAutoContrast
            ) { dispatch.invoke(SetDualContrastPercent(it)) }
        }
        SettingDivider()
        StandaloneNumericSliderRow(
            identity = "fcc_steps_photo",
            label = "False color correction steps",
            supportingText = "Removes coloured specks and moiré on fine detail. More steps: cleaner, but fine colour may grey. Not the False colour overlay.",
            minimum = 1f,
            maximum = 8f,
            step = 1f,
            decimals = 0,
            defaultValue = 2f, // X14U (Dec 14): double tap resets
            value = state.values.photoFccSteps.toFloat()
        ) { dispatch.invoke(SetPhotoFccSteps(it.toInt())) }
    }
    SettingsGroup(
        title = "False color correction · Video",
        description = "One correction step in video: fewer coloured specks on fine detail. Video: per mode in Video Encoder → Real-time profiles."
    ) {
        SettingsSwitchRow(
            title = "Video false color correction",
            checked = state.values.videoFccEnabled
        ) { dispatch.invoke(SetVideoFccEnabled(it)) }
    }
}

@Composable
internal fun DefringeSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    SettingsPageContainer {
        DefringeGroup(state, dispatch)
    }
}

@Composable
internal fun LensShadingSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("LensShading")) {
        SettingsGroup(
            description = "Camera2 gain map. Preview and stills follow Photo; recordings follow Video."
        ) {
            PhotoVideoTargetSelector(
                photoOn = v.photoLensShadingEnabled,
                videoOn = v.videoLensShadingEnabled,
                onPhotoChange = { dispatch.invoke(SetPhotoLensShadingEnabled(it)) },
                onVideoChange = { dispatch.invoke(SetVideoLensShadingEnabled(it)) }
            )
        }
    }
}

@Composable
internal fun DistortionSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("Distortion")) {
        SettingsGroup(
            description = "Straightens lens distortion where calibrated. Photo: viewfinder, stills and DNG. Video: recordings, per mode in Video Encoder → Real-time profiles."
        ) {
            PhotoVideoTargetSelector(
                photoOn = v.distortionCorrectionEnabled,
                videoOn = v.videoDistortionCorrectionEnabled,
                onPhotoChange = { dispatch.invoke(SetDistortionCorrectionEnabled(it)) },
                onVideoChange = { dispatch.invoke(SetVideoDistortionCorrectionEnabled(it)) }
            )
        }
    }
}

@Composable
internal fun DefringeGroup(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsGroup(
        description = "Removes purple and blue fringes along bright edges. Strength: how much. Video: per mode in Video Encoder → Real-time profiles."
    ) {
        PhotoVideoTargetSelector(
            photoOn = v.photoDefringeEnabled,
            videoOn = v.videoDefringeEnabled,
            onPhotoChange = { dispatch.invoke(SetPhotoDefringeEnabled(it)) },
            onVideoChange = { dispatch.invoke(SetVideoDefringeEnabled(it)) }
        )
    }
    SettingsGroup(title = "Photo") {
        StandaloneNumericSliderRow(
            identity = "defringe_strength_photo",
            label = "Strength",
            minimum = 0f, maximum = 1f, step = 0.01f, decimals = 2,
            value = v.photoDefringeStrength,
            defaultValue = 1f, // X14U (Dec 14): double tap resets
            enabled = v.photoDefringeEnabled
        ) { dispatch.invoke(SetPhotoDefringeStrength(it)) }
    }
    SettingsGroup(title = "Video") {
        StandaloneNumericSliderRow(
            identity = "defringe_strength_video",
            label = "Strength",
            minimum = 0f, maximum = 1f, step = 0.01f, decimals = 2,
            value = v.videoDefringeStrength,
            defaultValue = 1f, // X14U (Dec 14): double tap resets
            enabled = v.videoDefringeEnabled
        ) { dispatch.invoke(SetVideoDefringeStrength(it)) }
    }
}

/**
 * RawTherapee capture sharpening for photos (JPEG and Renderer; the DNG is
 * never sharpened). Off by default; switching it on starts at Low.
 */
@Composable
internal fun CaptureSharpeningRows(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsSwitchRow(
        title = "Capture sharpening",
        checked = v.photoCaptureSharpeningEnabled,
        value = "Photo only",
        supportingText = "Restores detail lost to the lens and demosaic.",
        testTag = SettingsTestTags.row("Image", "capture_sharpening")
    ) { dispatch.invoke(SetPhotoCaptureSharpeningEnabled(it)) }
    if (v.photoCaptureSharpeningEnabled) {
        CompactChoiceRow(CaptureSharpeningLevel.entries, v.photoCaptureSharpeningLevel, { it.label }) {
            dispatch.invoke(SetPhotoCaptureSharpeningLevel(it))
        }
    }
}

/**
 * Renderer-only Develop screen: demosaic, highlight reconstruction,
 * defringe and geometry in one scroll. Unlike [SettingsSection.Image] it
 * carries no Tone/Film/JPEG drill rows — those live on their own tabs.
 * Staged Tier B/C edits apply via the editor Apply bar, not per tap.
 */
@Composable
internal fun DevelopSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("Develop")) {
        DemosaicGroup(state, dispatch)
        SettingsGroup(title = "Highlight reconstruction") {
            SettingsSwitchRow(
                title = "Highlight reconstruction",
                checked = state.values.photoHighlightEnabled
            ) { dispatch.invoke(SetPhotoHighlightEnabled(it)) }
        }
        HighlightReconstructionGroup(state, dispatch)
        SettingsGroup(title = "Defringe") {
            DefringeGroup(state, dispatch)
        }
        SettingsGroup(title = "Sharpening") {
            CaptureSharpeningRows(state, dispatch)
        }
        SettingsGroup(title = "Geometry") {
            SettingsSwitchRow(
                title = "Lens shading correction",
                checked = state.values.photoLensShadingEnabled
            ) { dispatch.invoke(SetPhotoLensShadingEnabled(it)) }
            SettingDivider()
            SettingsSwitchRow(
                title = "Distortion correction",
                checked = state.values.distortionCorrectionEnabled
            ) { dispatch.invoke(SetDistortionCorrectionEnabled(it)) }
        }
    }
}
