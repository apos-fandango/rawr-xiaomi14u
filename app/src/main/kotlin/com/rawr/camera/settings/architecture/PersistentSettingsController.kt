package com.rawr.camera.settings.architecture

import com.rawr.camera.settings.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Production settings state controller.
 *
 * Persistent preferences live in [SettingsValues]. Runtime observations and the values that are
 * currently applicable to the active capability context live in [SettingsRuntimeState]. Actions
 * owned locally are acknowledged immediately, while device-backed actions may report pending or
 * applied state asynchronously without changing the UI contract.
 */
class PersistentSettingsController(
    initialState: SettingsUiState = SettingsCatalog.initialState(),
    private val defaults: SettingsValues = SettingsCatalog.initialState().values,
    private val onValuesChanged: (SettingsValues) -> Unit = {},
    private val valuesEditor: SettingsEditor? = null,
    /** X14U: the values to keep after an action (action, before, after); the renderer's editor keeps look and profile alike. */
    private val settle: (SettingsAction, SettingsValues, SettingsValues) -> SettingsValues = { _, _, after -> after }
) : SettingsController {
    private val mutableState = MutableStateFlow(initialState)
    override val state: StateFlow<SettingsUiState> = mutableState.asStateFlow()

    override fun dispatch(action: SettingsAction) {
        val before = mutableState.value
        fun reduce(state: SettingsUiState): SettingsUiState = when (action) {
            is SettingsPresentationAction -> SettingsReducer.reduce(state, action)
            is SettingsApplicationAction -> applyApplicationAction(state, action).let {
                val settled = settle(action, state.values, it.values)
                if (settled == it.values) it else it.withValues(settled)
            }
        }
        val editor = valuesEditor
        val after = if (editor != null && action is SettingsApplicationAction &&
            action !is RestorePersistentSettings && action !is ApplySettingsCapabilities
        ) {
            var result = before
            editor.update { current ->
                result = reduce(before.withValues(current))
                result.values
            }
            result
        } else reduce(before)
        mutableState.value = after
        if (editor == null && action !is RestorePersistentSettings && after.values != before.values) {
            onValuesChanged(after.values)
        }
    }

    private fun applyApplicationAction(state: SettingsUiState, action: SettingsApplicationAction): SettingsUiState =
        when (action) {
            is SetColorRenderProfile, is SelectUserLutProfile, is ImportLutStage,
            is RenameUserLutProfile, is RemoveUserLutStage, is MoveUserLutStage,
            is DeleteUserLutProfile, is SetUserLutInputGamut, is SetUserLutInputTransfer,
            is SetUserLutOutputGamut, is SetUserLutOutputTransfer, is SetUserLutAfterAction -> reduceRenderProfileSettings(state, action)

            is SetAgxPreset -> state.withValues(state.values.withRenderProfile(
                com.rawr.camera.model.RenderProfileSelection.Agx(action.preset)))
            is SetAgxValue -> state.withValues(state.values.withAgxValue(action.parameter, action.value))
            is ResetAgxValue -> state.withValues(state.values.withAgxDefault(action.parameter))
            is SaveAgxLook, is ApplyAgxLook, is RenameAgxLook, is DeleteAgxLook,
            is UpdateAgxLook, is ImportAgxLook -> reduceAgxLooks(state, action)
            is SelectLook, is SaveLookAsNew, is SaveActiveLook, is RevertLook, is AddLookToLibrary, is ImportLookWithLuts, is DuplicateLook,
            is SortLooks, is SetLooksEnabled,
            is RenameLook, is DeleteLook, is MoveLook, is SetLookEnabled, is SetRextoneReferences -> reduceLookLibrary(state, action)

            is SetFilmSimEnabled, is SetFilmSimNumericValue,
            is SetFilmSimDiscreteValue, is SetFilmSimFlag, is SelectFilmPreset,
            is SaveFilmPreset, is RenameFilmPreset, is DeleteFilmPreset,
            is RevertFilmPreset, is UpdateFilmPreset, is ImportFilmPreset, is MoveFilmPreset -> reduceFilmSettings(state, action)

            is SetMultiframeChromaDenoise, is SetMultiframeRextureNativeRgb, is SetMultiframeRextureDetailRestore, is SetMultiframeRextureGrain,
            is SetMultiframeRexolution, is SetMultiframeRextureLongFrame, is SetMultiframeCpuAlign, is SetMultiframeBaseFrameMode, is SetMultiframeNumericValue,
            is SetMultiframeMergeAlgorithm -> reduceMultiframeSettings(state, action)

            is SetPhotoDenoiseEnabled, is SetPhotoDenoiseStrength, is SetPhotoDenoiseDetail,
            is SetPhotoDenoiseLuma, is SetPhotoDenoiseScales,
            is SetVideoDenoiseEnabled, is SetVideoDenoiseStrength, is SetVideoDenoiseDetail,
            is SetVideoDenoiseLuma, is SetVideoDenoiseScales -> reduceDenoiseSettings(state, action)

            is SetDemosaicAlgorithm, is SetDualAutoContrast, is SetDualContrastPercent,
            is SetPhotoFccSteps,
            is SetVideoFccEnabled, is SetVideoEncoder,
            is SetPhotoDefringeEnabled, is SetPhotoDefringeStrength, is SetPhotoDefringeEdgeThreshold,
            is SetPhotoDefringeLumaFloor, is SetVideoDefringeEnabled, is SetVideoDefringeStrength,
            is SetPhotoCaptureSharpeningEnabled, is SetPhotoCaptureSharpeningLevel, is SetPhotoCaptureSharpeningFineDetail,
            is SetPhotoLensShadingEnabled,
            is SetVideoLensShadingEnabled, is SetDistortionCorrectionEnabled, is SetVideoDistortionCorrectionEnabled,
            is SetPhotoHighlightEnabled,
            is SetPhotoHighlightMethod, is SetPhotoHighlightThreshold, is SetPhotoHighlightCompression,
            is SetVideoHighlightEnabled, is SetVideoHighlightMethod, is SetVideoHighlightThreshold,
            is SetVideoHighlightCompression -> reduceImageProcessingSettings(state, action)

            is SetNumericValue, is ConfirmReset -> reduceToneSettings(state, action, defaults)

            is RestorePersistentSettings, is ApplySettingsCapabilities, is ReportOisApplication,
            is ReportAntiFlickerApplication,
            is ReportImageToneApplication -> reduceRuntimeSettings(state, action, defaults)

            is SetSaveLocationTree, is SetPipelineDiagnosticsEnabled, is SetPowerReadoutEnabled, is SetExperimentalZeroCopyEnabled,
            is SetSaveBaseDng, is SetHotPixelCleanup, is SetHotPixelStrength, is SetKeepBrightAreas, is SetExperimentalMultiframeEnabled, is SetUltraHdrEnabled, is SetAePriorityDisabled, is SetFaceDetectionEnabled,
            is SetRawrAeSettings,
            is SetPersistentEngineEnabled, is SetLookEngineEnabled, is SetLook, is SetEditorLook, is SetCustomGpuDriverEnabled, is SetCustomGpuDriverInstalled,
            is SetPersistZslRingEnabled, is SetPersistZslRingOnShutterEnabled -> reduceAppSettings(state, action)

            is SetChoice -> reduceChoiceSettings(state, action)

            is SetSelfTimer, is SetLocationTagging, is SetOisPreference,
            is SetAntiFlicker, is SetExposureStep,
            is SetHighlightProtection, is SetAutoKeyExposure, is SetLocalTone, is SetControlSurfaceStyle, is SetCaptureControlLayout,
            is SetGridMode, is SetShowDcpQuickSelect, is SetFocusLoupe, is SetZoomUpscale, is SetZoomMergeAlgorithm, is SetVideoHorizonLock, is SetHorizonLockRange, is SetHorizonSmoothing, is SetVideoStabilize, is SetVideoProfileFeature, is ResetVideoProfiles, is SetVideoShutterAngle, is SetPanoMerge, is SetPanoKeepFrames, is SetPanoFillEdges, is SetPanoProjection, is SetLensButtons, is SetVideoAudioMeter, is SetGripUsb, is SetGripDial, is SetGripDialReverse, is SetViewfinderDivisor, is SetLensProfiles -> reduceCaptureSettings(state, action)

        }
}
