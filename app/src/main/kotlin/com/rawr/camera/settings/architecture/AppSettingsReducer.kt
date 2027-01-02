package com.rawr.camera.settings.architecture

import com.rawr.camera.settings.model.*

/** Edits owned by the app settings feature. */
internal fun reduceAppSettings(
    state: SettingsUiState, action: SettingsApplicationAction
): SettingsUiState = when (action) {
    is SetSaveLocationTree -> {
        state.withValues(state.values.copy(saveLocationId = "storage.tree:${action.treeUri}"))
    }

    is SetPipelineDiagnosticsEnabled -> {
        state.withValues(state.values.copy(pipelineDiagnosticsEnabled = action.enabled))
    }

    is SetPowerReadoutEnabled -> {
        state.withValues(state.values.copy(powerReadoutEnabled = action.enabled))
    }

    is SetExperimentalZeroCopyEnabled -> {
        state.withValues(state.values.copy(experimentalZeroCopyEnabled = action.enabled))
    }

    is SetSaveBaseDng -> state.withValues(state.values.copy(saveBaseDng = action.enabled))
    is SetHotPixelCleanup -> state.withValues(state.values.copy(hotPixelCleanup = action.enabled))
    is SetKeepBrightAreas -> state.withValues(state.values.copy(keepBrightAreas = action.enabled))
    is SetHotPixelStrength -> state.withValues(state.values.copy(hotPixelStrength = action.strength))

    is SetExperimentalMultiframeEnabled -> {
        state.withValues(state.values.copy(experimentalMultiframeEnabled = action.enabled))
    }

    is SetUltraHdrEnabled -> {
        state.withValues(state.values.copy(ultraHdrEnabled = action.enabled))
    }

    is SetAePriorityDisabled -> {
        state.withValues(state.values.copy(aePriorityDisabled = action.disabled))
    }

    is SetFaceDetectionEnabled -> {
        state.withValues(state.values.copy(faceDetectionEnabled = action.enabled))
    }

    is SetRawrAeSettings -> {
        state.withValues(state.values.copy(rawrAe = action.value))
    }

    is SetPersistentEngineEnabled -> {
        state.withValues(state.values.copy(persistentEngineEnabled = action.enabled))
    }

    is SetLookEngineEnabled -> {
        state.withValues(state.values.copy(lookEngineEnabled = action.enabled).withLookLibraryReady())
    }

    is SetLook -> {
        state.withValues(state.values.copy(look = action.look))
    }
    is SetEditorLook -> state.withValues(
        state.values.copy(look = action.look, activeLookId = action.activeLookId, lookLibrary = action.library))

    is SetCustomGpuDriverEnabled -> {
        state.withValues(
            state.values.copy(
                customGpuDriverEnabled =
                    action.enabled && state.values.customGpuDriverName != null
            )
        )
    }

    is SetCustomGpuDriverInstalled -> {
        state.withValues(state.values.copy(customGpuDriverName = action.displayName))
    }

    is SetPersistZslRingEnabled -> {
        state.withValues(state.values.copy(persistZslRingEnabled = action.enabled))
    }

    is SetPersistZslRingOnShutterEnabled -> {
        state.withValues(state.values.copy(persistZslRingOnShutterEnabled = action.enabled))
    }

    else -> error("Unsupported app settings action: $action")
}
