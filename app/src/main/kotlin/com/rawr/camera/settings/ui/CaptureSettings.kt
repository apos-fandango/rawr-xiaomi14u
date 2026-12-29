package com.rawr.camera.settings.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.rawr.camera.settings.architecture.*
import com.rawr.camera.settings.model.*

@Composable
internal fun CaptureSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val context = LocalContext.current
    fun locationPermitted() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    var locationGranted by remember(context) { mutableStateOf(locationPermitted()) }
    LifecycleResumeEffect(context) {
        locationGranted = locationPermitted()
        onPauseOrDispose { }
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        locationGranted = granted.values.any { it }
        if (locationGranted) dispatch.invoke(SetLocationTagging(true))
    }
    val lenses = state.values.effectiveLensProfiles(LocalLensHardware.current.deviceDefaults)
    val enabledLenses = lenses.filter { it.enabled }
    SettingsPageContainer {
        SettingsGroup {
            SettingsRow(
                title = "Lens",
                value = enabledLenses.joinToString(" · ") { it.name }.ifEmpty { null },
                testTag = SettingsTestTags.row("Capture", "lens"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.Lens)) }
            )
            SettingDivider()
            ToggleSubmenuRow(
                title = "Multiframe",
                checked = state.values.experimentalMultiframeEnabled,
                value =
                    if (state.values.experimentalMultiframeEnabled) {
                        "${state.values.multiframeTuning.mergeAlgorithm.label} · ${state.values.multiframeTuning.maxFrames} frames"
                    } else {
                        "Off"
                    },
                testTag = SettingsTestTags.row("Capture", "multiframe"),
                onOpen = { dispatch.invoke(OpenSection(SettingsSection.Multiframe)) },
                onCheckedChange = { dispatch.invoke(SetExperimentalMultiframeEnabled(it)) }
            )
            SettingDivider()
            SettingsRow(
                title = "Auto Exposure",
                value = if (state.values.rawrAe.enabled) "Rawr" else "Device",
                testTag = SettingsTestTags.row("Capture", "exposure"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.Exposure)) }
            )
            SettingDivider()
            SettingsSwitchRow(
                title = "OIS",
                checked = state.values.oisEnabledPreference,
                enabled = state.capabilities.oisSupported
            ) { dispatch.invoke(SetOisPreference(it)) }
            SettingDivider()
            // X14U: faces steer focus / exposure unless a point is tapped (FaceSettings).
            val faces by com.rawr.camera.settings.model.FaceSettings.values.collectAsState()
            // Dec 28 (user: his Olympus works with continuous AF off).
            SettingsSwitchRow(
                title = "Continuous AF",
                checked = faces.continuous,
                supportingText = if (faces.continuous) "Focus follows the picture by itself"
                    else "Focuses on a tap or half press, then stays; Video always follows",
                testTag = SettingsTestTags.row("Capture", "continuous_af")
            ) { com.rawr.camera.settings.model.FaceSettings.update(faces.copy(continuous = it)) }
            SettingDivider()
            if (android.os.Build.DEVICE == "aurora") {
                SettingsSwitchRow(
                    title = "Far Check",
                    checked = faces.farCheck,
                    supportingText = "1x and 2x: a far tap or half press tries ∞ once and keeps the sharper",
                    testTag = SettingsTestTags.row("Capture", "far_check")
                ) { com.rawr.camera.settings.model.FaceSettings.update(faces.copy(farCheck = it)) }
                SettingDivider()
            }
            // Upstream #239 (Ed): off asks the camera for no face statistics (no face boxes, no face / eye steering).
            SettingsSwitchRow(
                title = "Face Detection",
                checked = state.values.faceDetectionEnabled,
                supportingText = if (state.values.faceDetectionEnabled) "Face boxes; focus and exposure can follow faces"
                    else "Off: no face boxes; continuous AF and exposure see the whole frame",
                testTag = SettingsTestTags.row("Capture", "face_detection")
            ) { dispatch.invoke(SetFaceDetectionEnabled(it)) }
            SettingDivider()
            SettingsSwitchRow(
                title = "Focus on Faces",
                checked = faces.focus,
                enabled = state.values.faceDetectionEnabled,
                supportingText = if (faces.continuous) "Continuous AF follows the main face (its eye when seen); a tap takes over"
                    else "With Continuous AF off, only in Video"
            ) { com.rawr.camera.settings.model.FaceSettings.update(faces.copy(focus = it)) }
            SettingDivider()
            SettingsSwitchRow(
                title = "Expose for Faces",
                checked = faces.exposure,
                enabled = state.values.faceDetectionEnabled,
                supportingText = "Brightness set for the face; a tapped exposure point takes over"
            ) { com.rawr.camera.settings.model.FaceSettings.update(faces.copy(exposure = it)) }
            SettingDivider()
            // X14U (Nov 29): how long a tap's focus holds in continuous AF ("Until next tap" only with faces off).
            DropdownChoiceRow(
                title = "Tap focus holds for",
                selected = faces.effectiveTapHoldMs,
                values = com.rawr.camera.settings.model.FaceSettings.TAP_HOLDS.filter { it != 0 || !faces.focus },
                label = { if (it == 0) "Until next tap" else "${it / 1000} s" },
                supportingText = if (!faces.continuous) "The half press leaves a tap's focus alone this long"
                    else if (faces.effectiveTapHoldMs == 0) "Until another tap, or a focus mode or lens change"
                    else if (faces.focus) "Then AF goes back to the face" else "Then AF goes back to the whole frame"
            ) { com.rawr.camera.settings.model.FaceSettings.update(faces.copy(tapHoldMs = it)) }
            SettingDivider()
            // X14U (Dec 2): aperture, exposure mode and WB per mode survive a restart.
            com.rawr.camera.settings.model.StartupSettings.init(androidx.compose.ui.platform.LocalContext.current)
            val startup by com.rawr.camera.settings.model.StartupSettings.values.collectAsState()
            SettingsSwitchRow(
                title = "Remember last settings",
                checked = startup.remember,
                supportingText = if (startup.remember)
                    "After a restart, each mode comes back with the aperture, exposure mode and white balance you left"
                else "After a restart, every mode starts at f/2, Photo on A",
                testTag = SettingsTestTags.row("Capture", "remember_last")
            ) { com.rawr.camera.settings.model.StartupSettings.update(startup.copy(remember = it)) }
            SettingDivider()
            // X14U (Dec 2): which camera the 1x's f/2 runs on.
            com.rawr.camera.settings.model.ApertureSettings.init(androidx.compose.ui.platform.LocalContext.current)
            val aperture by com.rawr.camera.settings.model.ApertureSettings.values.collectAsState()
            SettingsSwitchRow(
                title = "f/2 on its own camera",
                checked = aperture.f2OwnCamera,
                supportingText = if (aperture.f2OwnCamera)
                    "The 1x's f/2 runs on camera 2, as before. Moving to or from f/2 restarts the camera"
                else "The 1x's f/2 runs on the same camera as the other stops, so every stop changes without a restart",
                testTag = SettingsTestTags.row("Capture", "f2_own_camera")
            ) { com.rawr.camera.settings.model.ApertureSettings.update(aperture.copy(f2OwnCamera = it)) }
            SettingDivider()
            SettingsSwitchRow(
                title = "Location Tagging",
                checked = state.values.locationTagging && locationGranted,
                testTag = SettingsTestTags.row("Capture", "location_tagging")
            ) { enabled ->
                locationGranted = locationPermitted()
                if (!enabled || locationGranted) {
                    dispatch.invoke(SetLocationTagging(enabled))
                } else {
                    locationPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                }
            }
        }
    }
}

@Composable
internal fun OisSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    SettingsPageContainer {
        SettingsGroup {
            SettingsSwitchRow(
                title = "OIS",
                checked = state.values.oisEnabledPreference
            ) { dispatch.invoke(SetOisPreference(it)) }
        }
    }
}

@Composable
internal fun ExposureSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    // Optimistic until probed so a supporting camera never flashes disabled.
    val hardware = LocalLensHardware.current
    val prioritySupported by produceState(true, hardware) { value = hardware.aePrioritySupported() }
    val boostLimited = state.values.maxPostGainId != "gain.100"
    val mainsRegion = com.rawr.camera.integration.MainsRegion.current(LocalContext.current)
    SettingsPageContainer {
        val ae = state.values.rawrAe
        val setAe: (RawrAeSettings) -> Unit = { dispatch.invoke(SetRawrAeSettings(it)) }
        SettingsGroup(
            title = "Auto Exposure",
            description =
                if (ae.enabled) {
                    "Rawr picks shutter and ISO in Auto, shutter priority and ISO priority, for photo and video."
                } else {
                    "Auto uses the camera's own exposure."
                }
        ) {
            SegmentedOptionRow(
                options = listOf("Device AE", "Rawr AE"),
                selected = if (ae.enabled) 1 else 0,
                onSelect = { setAe(ae.copy(enabled = it == 1)) }
            )
            if (ae.enabled) {
                RawrAeChoice(
                    "Metering", RawrMetering.entries, ae.metering, { it.label },
                    "Long-press the viewfinder to focus, lock and meter there. Matrix also leans toward the focus area",
                    {
                        when (it) {
                            RawrMetering.Matrix ->
                                "Whole frame, centre counts more. Darkens a little to save highlights; lets windows and very bright skies clip"
                            RawrMetering.CenterWeighted ->
                                "Average weighted to the centre. Bright areas pull it darker; no highlight protection"
                            RawrMetering.Average ->
                                "Whole-frame average. Bright areas pull it darker; no highlight protection"
                            RawrMetering.Highlight -> "Keeps the brightest areas just below white; the rest may go dark"
                            RawrMetering.Spot -> "Meters a small spot where you tap to focus (in A). Drag the AE circle to meter elsewhere"
                        }
                    }
                ) { setAe(ae.copy(metering = it)) }
                RawrAeChoice(
                    "Night Look", RawrNightLook.entries, ae.nightLook, { it.label }, null,
                    {
                        when (it) {
                            RawrNightLook.Natural -> "Dim scenes stay dark, like they look"
                            RawrNightLook.Bright -> "Dim scenes only slightly darker than day"
                            RawrNightLook.Off -> "Every scene at day brightness"
                        }
                    }
                ) { setAe(ae.copy(nightLook = it)) }
                val lens = state.values.lastLensId
                RawrAeChoice(
                    if (lens.isNullOrBlank()) "Slowest Shutter" else "Slowest Shutter (${lens.trim()})",
                    RawrMaxShutter.entries,
                    ae.maxShutterFor(lens),
                    { it.labelOn(lens) },
                    "Kept per lens: this is the lens chosen on the capture screen. In dim light the shutter never goes " +
                        "slower than this; ISO makes up the rest. Auto: 1/15 s on the ultra-wide, 1/30 s up to 4x, 1/60 s " +
                        "longer; video keeps the frame time"
                ) { setAe(ae.withMaxShutter(lens, it)) }
                RawrAeChoice(
                    "Shutter / ISO Balance", RawrBalance.entries, ae.balance, { it.label },
                    "Shifts the shutter by whole stops and ISO makes up the difference, so brightness stays the same. " +
                        "No effect in bright light",
                    {
                        when (it) {
                            RawrBalance.LowIso -> "Shutter 1 stop slower, half the ISO: cleaner, more blur"
                            RawrBalance.Balanced -> "Shutter and ISO as the light needs"
                            RawrBalance.Faster -> "Shutter 1 stop faster, double the ISO"
                            RawrBalance.Fastest -> "Shutter 2 stops faster, four times the ISO"
                            RawrBalance.Motion -> "Balanced while the scene is still, up to 2 stops faster when something moves"
                        }
                    }
                ) { setAe(ae.copy(balance = it)) }
                RawrAeChoice(
                    "Digital Gain",
                    RawrDigitalGain.entries,
                    ae.digitalGain,
                    { it.label },
                    "Brightening past the sensor's highest real ISO, applied after RAW; DNGs carry it as BaselineExposure. " +
                        "Maximum has no limit and gets noisy in the dark. The ISO ruler goes on by this much (Maximum: +4 EV), " +
                        "that part in the accent colour"
                ) { setAe(ae.copy(digitalGain = it)) }
                RawrAeChoice("Adaptation Speed", RawrAeSpeed.entries, ae.speed, { it.label },
                    "How fast exposure follows the light. Slower: smoother video") {
                    setAe(ae.copy(speed = it))
                }
            }
            if (!ae.enabled) {
                // The camera's own AE ceiling; rawr AE uses Longest Shutter instead.
                SettingDivider()
                SelectorDropdownRow(state, ChoiceSelectorKind.AutoMinFps, dispatch)
            }
            SettingDivider()
            DropdownChoiceRow(
                title = "Anti-flicker",
                selected = state.values.antiFlicker,
                values = AntiFlicker.entries,
                // With rawr AE, Auto uses the mains frequency of where the phone is (its own detection is off).
                label = { value ->
                    val hz = if (value == AntiFlicker.Auto && ae.enabled) mainsHzForRegion(mainsRegion) else null
                    if (hz != null) "${value.label} ($hz Hz)" else value.label
                },
                supportingText = "Keeps shutter speeds in step with mains lighting so it doesn't band. " +
                    "Applies to both auto exposures; no effect in Manual. With rawr AE, Auto assumes the mains " +
                    "frequency of the country the phone is in; pick 50 or 60 Hz if that is wrong."
            ) { dispatch.invoke(SetAntiFlicker(it)) }
        }
        // Device AE only: rawr AE has its own Digital Gain and runs S/I itself.
        if (!ae.enabled) {
            SettingsGroup(
                title = "Brightness Boost",
                description = "Digital gain the camera adds in low light, applied evenly to the whole image."
            ) {
                SelectorDropdownRow(state, ChoiceSelectorKind.MaxPostGain, dispatch)
                if (boostLimited) {
                    SettingDivider()
                    DropdownChoiceRow(
                        title = "Above the Limit",
                        selected = state.values.highlightProtection,
                        values = HighlightProtection.entries,
                        label = { it.label },
                        optionText = { it.kneeSummary }
                    ) { dispatch.invoke(SetHighlightProtection(it)) }
                }
            }
            SettingsGroup(
                description =
                    if (prioritySupported) {
                        "Locking shutter or ISO enters full Manual instead of shutter/ISO priority, " +
                            "even when the camera supports priority modes."
                    } else {
                        "This camera has no shutter/ISO priority; locking shutter or ISO always enters full Manual."
                    }
            ) {
                SettingsSwitchRow(
                    title = "Full Manual Instead of Priority",
                    checked = state.values.aePriorityDisabled || !prioritySupported,
                    enabled = prioritySupported
                ) { dispatch.invoke(SetAePriorityDisabled(it)) }
            }
        }
    }
}

@Composable
internal fun JpegSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val tone = state.values.imageTone
    SettingsPageContainer {
        SettingsGroup {
            NumericSliderRow(ImageToneSpecs.jpegQuality, tone.jpegQuality) {
                dispatch.invoke(SetNumericValue(ImageToneNumericParameter.JpegQuality, it))
            }
            SettingDivider()
            SelectorDropdownRow(state, ChoiceSelectorKind.JpegChromaSubsampling, dispatch)
            SettingDivider()
            SelectorDropdownRow(state, ChoiceSelectorKind.OutputColorSpace, dispatch, title = "Color Space")
            SettingDivider()
            SettingsSwitchRow(
                title = "Ultra HDR",
                checked = state.values.ultraHdrEnabled,
                onCheckedChange = { dispatch.invoke(SetUltraHdrEnabled(it)) }
            )
            SettingDivider()
            SettingsSwitchRow(
                title = "Upscale digital zoom",
                checked = state.values.zoomUpscale,
                supportingText = if (state.values.zoomUpscale) "Zoomed JPEGs are resized back to full size (Lanczos, linear light). Adds no detail."
                else "Zoomed JPEGs keep the crop's own pixels (smaller files)",
                onCheckedChange = { dispatch.invoke(SetZoomUpscale(it)) }
            )
            SettingDivider()
            SettingsSwitchRow(
                title = "Merge panoramas on the phone",
                checked = state.values.panoMerge,
                supportingText = if (state.values.panoMerge) "When a Pano set ends, its JPEG frames are stitched into one " +
                    "panorama (saved next to them, frames kept). Needs JPEG or DNG + JPEG."
                else "Pano frames are kept for merging elsewhere (Lightroom Photo Merge)",
                onCheckedChange = { dispatch.invoke(com.rawr.camera.settings.architecture.SetPanoMerge(it)) }
            )
            if (state.values.panoMerge) {
                SettingDivider()
                SettingsSwitchRow(
                    title = "Keep the pano frames",
                    checked = state.values.panoKeepFrames,
                    supportingText = if (state.values.panoKeepFrames) "The frames stay next to the panorama"
                    else "The frames are deleted once the panorama is saved (kept if the merge fails)",
                    onCheckedChange = { dispatch.invoke(com.rawr.camera.settings.architecture.SetPanoKeepFrames(it)) }
                )
                SettingDivider()
                SettingsSwitchRow(
                    title = "Fill the pano's edges",
                    checked = state.values.panoFillEdges,
                    supportingText = if (state.values.panoFillEdges) "A wider crop: the small gaps at the edges are " +
                        "filled with the picture mirrored (a few % of it)"
                    else "Cropped to the largest rectangle that is all picture",
                    onCheckedChange = { dispatch.invoke(com.rawr.camera.settings.architecture.SetPanoFillEdges(it)) }
                )
                SettingDivider()
                DropdownChoiceRow(
                    title = "Pano projection",
                    selected = state.values.panoProjection,
                    values = com.rawr.camera.settings.model.PanoProjection.entries,
                    label = { it.label },
                    supportingText = state.values.panoProjection.note,
                    optionText = { it.note },
                    onSelect = { dispatch.invoke(com.rawr.camera.settings.architecture.SetPanoProjection(it)) }
                )
            }
        }
    }
}

@Composable
private fun <T> RawrAeChoice(
    title: String,
    values: List<T>,
    selected: T,
    label: (T) -> String,
    summary: String?,
    optionText: ((T) -> String?)? = null,
    onSelected: (T) -> Unit
) {
    SettingDivider()
    DropdownChoiceRow(
        title = title,
        selected = selected,
        values = values,
        label = label,
        supportingText = summary,
        optionText = optionText,
        onSelect = onSelected
    )
}
