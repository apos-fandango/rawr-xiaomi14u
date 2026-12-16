package com.rawr.camera.settings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import com.rawr.camera.settings.architecture.*
import com.rawr.camera.settings.model.*

@Composable
internal fun DenoiseSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    SettingsPageContainer {
        DenoiseTargetSelector(state, dispatch)
        VideoDenoiseGroup(state, dispatch)
    }
}

@Composable
internal fun DenoiseGroup(state: SettingsUiState, dispatch: SettingsDispatch) {
    DenoiseTargetSelector(state, dispatch)
    VideoDenoiseGroup(state, dispatch)
}

@Composable
private fun DenoiseTargetSelector(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsGroup(
        description = "Photo (single shots): colour noise only, measured from each photo; brightness grain and detail kept. Merges: Multiframe → Chroma Denoise. Video: per mode in Video Encoder → Real-time profiles (wavelet, below)."
    ) {
        PhotoVideoTargetSelector(
            photoOn = v.photoDenoise is DenoiseConfig.Wavelet,
            videoOn = v.videoDenoiseEnabled,
            onPhotoChange = { dispatch.invoke(SetPhotoDenoiseEnabled(it)) },
            onVideoChange = { dispatch.invoke(SetVideoDenoiseEnabled(it)) }
        )
    }
}

@Composable
private fun VideoDenoiseGroup(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsGroup(title = "Video · Wavelet") {
        StandaloneNumericSliderRow(
            identity = "denoise_strength_video",
            label = "Strength",
            minimum = 0f,
            maximum = 8f,
            step = 0.1f,
            decimals = 1,
            value = v.videoDenoiseStrength,
            // X14U (Dec 14, user): double tap resets, as everywhere else.
            defaultValue = 1f,
            enabled = v.videoDenoiseEnabled
        ) { dispatch.invoke(SetVideoDenoiseStrength(it)) }
        SettingDivider()
        StandaloneNumericSliderRow(
            identity = "denoise_detail_video",
            label = "Detail",
            minimum = 0f,
            maximum = 1.8f,
            step = 0.05f,
            decimals = 2,
            value = v.videoDenoiseDetail,
            // X14U (Dec 14, user): double tap resets, as everywhere else.
            defaultValue = 1f,
            enabled = v.videoDenoiseEnabled
        ) { dispatch.invoke(SetVideoDenoiseDetail(it)) }
        SettingDivider()
        StandaloneNumericSliderRow(
            identity = "denoise_luma_video",
            label = "Luma",
            minimum = 0f,
            maximum = 1f,
            step = 0.05f,
            decimals = 2,
            value = v.videoDenoiseLuma,
            // X14U (Dec 14, user): double tap resets, as everywhere else.
            defaultValue = 0.25f,
            enabled = v.videoDenoiseEnabled
        ) { dispatch.invoke(SetVideoDenoiseLuma(it)) }
        SettingDivider()
        StandaloneNumericSliderRow(
            identity = "denoise_scales_video",
            label = "Scales",
            minimum = 1f,
            maximum = 7f,
            step = 1f,
            decimals = 0,
            value = v.videoDenoiseScales.toFloat(),
            // X14U (Dec 14, user): double tap resets, as everywhere else.
            defaultValue = 7f,
            enabled = v.videoDenoiseEnabled
        ) { dispatch.invoke(SetVideoDenoiseScales(it.toInt())) }
    }
}
