package com.rawr.camera.settings.architecture

import com.rawr.camera.settings.model.*

/** Edits owned by the capture settings feature. */
internal fun reduceCaptureSettings(
    state: SettingsUiState, action: SettingsApplicationAction
): SettingsUiState = when (action) {
    is SetSelfTimer -> {
        state.withValues(state.values.copy(selfTimer = action.value))
    }

    is SetLocationTagging -> {
        state.withValues(state.values.copy(locationTagging = action.enabled))
    }

    is SetOisPreference -> {
        if (state.capabilities.oisSupported) {
            state.withValues(state.values.copy(oisEnabledPreference = action.enabled)).withApplication(
                ois = SettingApplicationState(action.enabled, SettingApplicationStatus.Applied)
            )
        } else {
            state
        }
    }

    is SetAntiFlicker -> {
        state.withValues(state.values.copy(antiFlicker = action.value)).withApplication(
            antiFlicker = SettingApplicationState(action.value, SettingApplicationStatus.Applied)
        )
    }

    is SetExposureStep -> {
        state.withValues(state.values.copy(exposureStep = action.value))
    }

    is SetHighlightProtection -> {
        state.withValues(state.values.copy(highlightProtection = action.value))
    }

    is SetAutoKeyExposure -> {
        state.withValues(
            if (action.video) state.values.copy(videoAutoKeyExposure = action.value)
            else state.values.copy(autoKeyExposure = action.value)
        )
    }

    is SetLocalTone -> {
        state.withValues(
            state.values.copy(
                photoToneMapping = action.mode ?: state.values.photoToneMapping,
                localToneShadowsEv = action.shadowsEv?.let(LocalToneLimits::shadowsEv) ?: state.values.localToneShadowsEv,
                localToneTuning = action.tuning?.sanitized() ?: state.values.localToneTuning
            )
        )
    }

    is SetControlSurfaceStyle -> {
        state.withValues(state.values.copy(controlSurfaceStyle = action.style))
    }

    is SetLensProfiles -> {
        // Dec 20: "device default" (null) on an X14U is its bundled lens list, saved as the list: the lens options,
        // aperture and run-as rows only work on a saved one.
        state.withValues(state.values.copy(lensProfiles = action.lenses
            ?: com.rawr.camera.integration.DeviceLensDefaults.bundledLenses))
    }

    is SetCaptureControlLayout -> {
        state.withValues(state.values.copy(captureControlLayout = action.layout))
    }

    is SetGridMode -> {
        state.withValues(state.values.copy(gridMode = action.value))
    }

    is SetZoomUpscale -> {
        state.withValues(state.values.copy(zoomUpscale = action.value))
    }

    is SetVideoHorizonLock -> {
        state.withValues(state.values.copy(videoHorizonLock = action.value))
    }

    is SetHorizonLockRange -> {
        state.withValues(state.values.copy(horizonLockRange = action.value))
    }

    is SetHorizonSmoothing -> {
        state.withValues(state.values.copy(horizonSmoothing = action.value))
    }

    is SetVideoProfileFeature -> state.withValues(
        state.values.copy(
            videoProfiles = com.rawr.camera.video.VideoProfiles.decode(state.values.videoProfiles)
                .with(action.mode, action.feature, action.on).encode()
        )
    )
    is ResetVideoProfiles -> state.withValues(state.values.copy(videoProfiles = ""))
    is SetVideoStabilize -> {
        state.withValues(state.values.copy(videoStabilize = action.value))
    }

    is SetVideoShutterAngle -> {
        state.withValues(state.values.copy(videoShutterAngle = action.value))
    }

    is SetPanoMerge -> {
        state.withValues(state.values.copy(panoMerge = action.value))
    }

    is SetPanoFillEdges -> {
        state.withValues(state.values.copy(panoFillEdges = action.value))
    }
    is SetPanoKeepFrames -> {
        state.withValues(state.values.copy(panoKeepFrames = action.value))
    }

    is SetPanoProjection -> {
        state.withValues(state.values.copy(panoProjection = action.value))
    }

    is SetLensButtons -> {
        state.withValues(state.values.copy(lensButtons = action.value))
    }

    is SetVideoAudioMeter -> {
        state.withValues(state.values.copy(videoAudioMeter = action.value))
    }

    is SetGripUsb -> state.withValues(state.values.copy(gripUsb = action.value))

    is SetGripDial -> state.withValues(state.values.copy(gripDial = action.value))

    is SetGripDialReverse -> state.withValues(state.values.copy(gripDialReverse = action.value))

    is SetZoomMergeAlgorithm -> {
        state.withValues(state.values.copy(zoomMergeAlgorithm = action.value))
    }

    is SetFocusLoupe -> {
        state.withValues(state.values.copy(focusLoupe = action.value))
    }

    is SetViewfinderDivisor -> {
        state.withValues(state.values.copy(viewfinderDivisor = action.divisor.coerceIn(1, 4)))
    }
    is SetShowDcpQuickSelect -> {
        state.withValues(state.values.copy(showDcpQuickSelect = action.enabled))
    }
    else -> error("Unsupported capture settings action: $action")
}
