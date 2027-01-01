package com.rawr.camera.video

import com.rawr.camera.integration.DeviceLensDefaults
import com.rawr.camera.settings.model.FilmSimLook
import com.rawr.camera.settings.model.LensMirror
import com.rawr.camera.settings.model.SettingsValues
import com.rawr.camera.settings.model.VideoStabilize
import com.rawr.camera.settings.model.effectiveLensProfiles
import com.rawr.camera.settings.model.videoFpsOrDefault

/**
 * X14U (Jan 1, 2027): film in video, after Paulo Gonçalves (utalpt/rawr xiaomi-17u, 36a35cb6, 35352d0c, bb57d258).
 * Why the film stays out of a recording; the viewfinder leaves it out too, so the picture is what the file gets.
 */
enum class VideoFilmOff(val label: String) {
    /** LOG keeps its own flat picture. */
    Log("LOG"),
    /** A 60 fps frame has half the time. */
    Fps("60 FPS"),
    /** 4K and Open Gate film in one pass over the sensor's pixels, which can't resample, turn or mirror them. */
    Zoom("ZOOM"),
    Stabilised("STAB"),
    Level("LEVEL"),
    Mirror("MIRROR");

    /** The viewfinder's badge, on one line. */
    val badge: String get() = "FILM OFF · $label"
}

/** Null when film can be recorded with these settings; [zoom] is the digital focal length ([VideoCrop.digitalZoom]). */
fun SettingsValues.videoFilmOff(zoom: Float = 1f): VideoFilmOff? {
    if (videoLogEnabled) return VideoFilmOff.Log
    if (videoFpsOrDefault(videoFps) > 30) return VideoFilmOff.Fps
    if (VideoCrop.fromId(videoResolutionId).size == VideoCropSize.HD) return null
    if (zoom > 1.001f) return VideoFilmOff.Zoom
    if (videoProfileAllows(VideoProfileFeature.Stabilise)) {
        if (videoStabilize != VideoStabilize.Off) return VideoFilmOff.Stabilised
        if (videoHorizonLock || videoHorizonFollow) return VideoFilmOff.Level
    }
    val lens = lastLensId?.trim() ?: return null
    return VideoFilmOff.Mirror.takeIf {
        effectiveLensProfiles(DeviceLensDefaults.lenses)
            .any { it.name.trim().equals(lens, ignoreCase = true) && it.image.mirror != LensMirror.None }
    }
}

/** Film on in the current mode's picture: always in Photo, in Video where it is recorded. */
fun SettingsValues.filmShows(zoom: Float = 1f): Boolean = filmOn() && (!isVideo || videoFilmOff(zoom) == null)

/** Film recorded at 4K or Open Gate: the one pass leaves no room for the features of the full path. */
internal fun SettingsValues.filmTakesOnePass(zoom: Float): Boolean =
    isVideo && filmShows(zoom) && VideoCrop.fromId(videoResolutionId).size != VideoCropSize.HD

/** The film as video has it (native videoFilmLook): no halation, print diffusion or scanner; the grain moves. */
fun FilmSimLook.forVideo(): FilmSimLook =
    copy(halationEnabled = false, printDiffusionEnabled = false, scannerEnabled = false, grainAnimate = true)
