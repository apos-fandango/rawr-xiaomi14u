package com.rawr.camera.video

import com.rawr.camera.settings.model.DENOISE_ON_MIN_STRENGTH
import com.rawr.camera.settings.model.SettingsValues
import org.json.JSONObject

/** Value passed through the UI/native boundary. Video can later persist its own copy. */
data class VideoImageSettings(
    val lensShadingEnabled: Boolean,
    val highlightEnabled: Boolean,
    val highlightMethod: Int,
    val highlightThreshold: Float,
    val highlightCompression: Float,
    val fccSteps: Int,
    val defringeStrength: Float,
    val waveletDenoiseStrength: Float,
    val waveletDenoiseDetail: Float,
    val waveletDenoiseLuma: Float,
    val waveletDenoiseScales: Int,
    /** Undistort with the lens profile calibration (lenses that have one). */
    val distortionEnabled: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("lensShadingEnabled", lensShadingEnabled)
        .put("highlightEnabled", highlightEnabled)
        .put("highlightMethod", highlightMethod)
        .put("highlightThreshold", highlightThreshold)
        .put("highlightCompression", highlightCompression)
        .put("fccSteps", fccSteps)
        .put("defringeStrength", defringeStrength)
        .put("waveletDenoiseStrength", waveletDenoiseStrength)
        .put("waveletDenoiseDetail", waveletDenoiseDetail)
        .put("waveletDenoiseLuma", waveletDenoiseLuma)
        .put("waveletDenoiseScales", waveletDenoiseScales)
        .put("distortionEnabled", distortionEnabled)
}

/** The real-time profile (Settings → Video Encoder → Real-time profiles) for the current video size and frame rate. */
fun SettingsValues.videoProfileMode(): VideoProfileMode =
    VideoProfileMode.of(VideoCrop.fromId(videoResolutionId).size, com.rawr.camera.settings.model.videoFpsOrDefault(videoFps))

/** Whether [feature] runs in the current video mode (its main Video switch is checked separately). */
fun SettingsValues.videoProfileAllows(feature: VideoProfileFeature): Boolean =
    VideoProfiles.decode(videoProfiles).allows(videoProfileMode(), feature)

/** [zoom]: the digital focal length, which decides whether film is recorded ([videoFilmOff]). */
fun SettingsValues.toVideoImageSettings(zoom: Float = 1f): VideoImageSettings {
    val profile = VideoProfiles.decode(videoProfiles)
    val mode = videoProfileMode()
    // X14U (Jan 1): film at 4K and Open Gate records in one pass, without these features.
    val onePass = filmTakesOnePass(zoom)
    fun on(feature: VideoProfileFeature) = !onePass && profile.allows(mode, feature)
    return VideoImageSettings(
        videoLensShadingEnabled,
        videoHighlightEnabled && on(VideoProfileFeature.Highlight),
        videoHighlightMethod,
        videoHighlightThreshold,
        videoHighlightCompression,
        // Video FCC is a single step when enabled.
        if (videoFccEnabled && on(VideoProfileFeature.Fcc)) 1 else 0,
        if (videoDefringeEnabled && on(VideoProfileFeature.Defringe)) videoDefringeStrength else 0f,
        // #218: the switch alone decides (native runs the chroma denoise above zero; the stored strength is for the legacy path).
        if (videoDenoiseEnabled && on(VideoProfileFeature.Denoise)) videoDenoiseStrength.coerceAtLeast(DENOISE_ON_MIN_STRENGTH) else 0f,
        videoDenoiseDetail,
        videoDenoiseLuma,
        videoDenoiseScales,
        videoDistortionCorrectionEnabled && on(VideoProfileFeature.LensCorrection)
    )
}

/**
 * What the viewfinder and an idle recorder are given (Paulo Gonçalves, utalpt/rawr xiaomi-17u, 35ee48b6). The viewfinder
 * takes its highlight method, threshold and compression from here, and in Photo it was given Video's: Photo's own values
 * changed the photo and not the picture on screen. In Video, Video's; a take always gets [toVideoImageSettings].
 */
fun SettingsValues.toViewfinderImageSettings(zoom: Float = 1f): VideoImageSettings = toVideoImageSettings(zoom).let {
    if (isVideo) it else it.copy(
        highlightEnabled = photoHighlightEnabled,
        highlightMethod = photoHighlightMethod,
        highlightThreshold = photoHighlightThreshold,
        highlightCompression = photoHighlightCompression
    )
}
