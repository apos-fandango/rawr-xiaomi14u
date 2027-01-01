package com.rawr.camera.integration

import com.rawr.camera.architecture.CaptureScreenController
import com.rawr.camera.architecture.SetControlSurfaceStyle
import com.rawr.camera.architecture.SyncToneControls
import com.rawr.camera.model.CaptureMode
import com.rawr.camera.settings.model.*
import com.rawr.camera.video.filmShows
import com.rawr.camera.video.forVideo
import com.rawr.camera.video.toVideoImageSettings
import com.rawr.camera.video.toViewfinderImageSettings
import com.rawr.camera.video.VideoProfileFeature
import com.rawr.camera.video.videoProfileAllows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch

/** Projects settings onto native preview and reports initial submission to its start gate. */
internal class CaptureSettingsSync(
    private val scope: CoroutineScope,
    private val values: Flow<SettingsValues>,
    private val latestSettings: () -> SettingsValues,
    private val previewCoordinator: RawPreviewCoordinator,
    private val controller: CaptureScreenController,
    /** The region the phone is in, for the mains frequency guess (re-read whenever the setting is applied). */
    private val mainsRegion: () -> String = { java.util.Locale.getDefault().country }
) {
    private val bindings = mutableListOf<suspend () -> Unit>()
    private var firstApplies = 0
    private var started = false

    fun start() {
        check(!started)
        started = true
        // Diagnostics always record (bounded in native), so a bundle exported
        // after a problem already holds the evidence: no switch to remember.
        previewCoordinator.setPersistentDiagnosticsEnabled(true)
        previewCoordinator.setInternalTraceCaptureEnabled(true)
        syncSetting({ it.controlSurfaceStyle }) { controller.dispatch(SetControlSurfaceStyle(it)) }
        // Dec 13: OIS off while a timed burst run or a bracket set goes (TripodHold).
        syncSetting({ it.oisEnabledPreference }) {
            previewCoordinator.setOisEnabled(it && !com.rawr.camera.burst.TripodHold.active.value)
        }
        scope.launch {
            // Changes only: the starting value is the preference's own sync above.
            com.rawr.camera.burst.TripodHold.active.drop(1).collect { active ->
                val ois = !active && latestSettings().oisEnabledPreference
                android.util.Log.i("RawrTimed", "TIMED_OIS run=$active ois=$ois")
                previewCoordinator.setOisEnabled(ois)
            }
        }
        // Dec 13 (user): one JPEG quality / chroma subsampling / UltraHDR choice for every JPEG Rawr writes (burst viewer, Pano too).
        syncSetting({ Triple(it.imageTone.jpegQuality.toInt(), it.ultraHdrEnabled, it.imageTone.jpegChromaSubsamplingId) }) { (q, u, c) ->
            com.rawr.camera.burst.OutputPrefs.set(q, u, c)
        }
        // Per-lens overrides change settings, not the lens the camera runs (no restart when one changes).
        // Dec 20: no saved lens list = the device default; on an X14U that's the bundled lens list (DeviceLensDefaults),
        // which the native built-in profiles don't have (it ran the generic 1x), so it is sent like a saved list.
        syncSetting({ (it.lensProfiles ?: DeviceLensDefaults.bundledLenses)?.map { lens -> lens.copy(overrides = emptyMap()) } }) {
            previewCoordinator.setLensProfiles(it)
        }
        // Start on the last used lens. Startup only: later values come from
        // the user's own switches, and replaying one could undo a newer switch.
        // Native falls back to the first lens if this one left the profile.
        syncStream(values.map { it.lastLensId }.take(1)) { id -> id?.let(previewCoordinator::selectLens) }
        syncSetting({ it.antiFlicker to it.rawrAe.enabled }) { (flicker, rawrAeOn) ->
            previewCoordinator.setAntibandingMode(
                com.rawr.camera.settings.model.antibandingModeFor(flicker, rawrAeOn, mainsRegion())
            )
        }
        syncSetting({ it.highlightProtection }) {
            previewCoordinator.setPostGainKneeWidthEv(com.rawr.camera.settings.model.postGainKneeWidthEvFor(it))
        }
        syncSetting({ if (it.isVideo) it.videoAutoKeyExposure else it.autoKeyExposure }) {
            previewCoordinator.setAutoKeyMode(it.nativeId)
        }
        // Photo local tone mapping; video always takes the adaptive curve.
        syncSetting({
            (if (!it.isVideo && it.photoToneMapping == PhotoToneMapping.Local) it.localToneShadowsEv else 0f) to it.localToneTuning
        }) { (shadows, tuning) -> previewCoordinator.setLocalTone(shadows, tuning) }
        // The next photo's merged frame count: the viewfinder's noise limit
        // on the local tone lift matches the still's.
        syncSetting({
            if (!it.isVideo && it.experimentalMultiframeEnabled)
                it.multiframeTuning.maxFrames.coerceIn(1, 30)
            else 1
        }) { previewCoordinator.setExpectedMergeFrames(it) }
        syncSetting({ it.maxPostGainId }) {
            previewCoordinator.setMaxAePostGain(com.rawr.camera.settings.model.maxPostGainForId(it))
        }
        syncSetting({ it.aePriorityDisabled }) { previewCoordinator.setAePriorityDisabled(it) }
        syncSetting({ it.faceDetectionEnabled }) { previewCoordinator.setFaceDetectionEnabled(it) }
        // Dec 15: Slowest Shutter per lens (the chosen lens; its run-as lenses use its value).
        syncSetting({ Triple(it.rawrAe, it.lastLensId, it.isVideo) }) { (ae, lens, video) ->
            previewCoordinator.setRawrAutoExposure(ae, ae.maxShutterNsFor(lens, video))
        }
        // X14U (Dec 25): BALANCE > Motion watches the viewfinder for movement (photo only).
        syncSetting({ it.rawrAe.enabled && !it.isVideo && it.rawrAe.balance == com.rawr.camera.settings.model.RawrBalance.Motion }) {
            previewCoordinator.setSceneMotion(it)
        }
        syncSetting({ it.autoMinFpsId }) {
            previewCoordinator.setAutoMinFps(com.rawr.camera.settings.model.autoMinFpsForId(it))
        }
        syncSetting({ it.persistZslRingEnabled }) { previewCoordinator.setPersistZslRingEnabled(it) }
        syncSetting({ it.photoLensShadingEnabled }) { previewCoordinator.setLensShadingCorrectionEnabled(it) }
        // The viewfinder frames what the current mode saves.
        syncZoomed({ it, zoom ->
            if (it.isVideo) it.toVideoImageSettings(zoom).distortionEnabled else it.distortionCorrectionEnabled
        }) {
            previewCoordinator.setDistortionCorrectionEnabled(it)
        }
        // Idle video uses RawPreview until recording supplies the monitor
        // image. Match its recovery switch to the recorder, including when
        // entering/leaving Video; photo recovery can alter LOG highlights.
        syncZoomed({ it, zoom ->
            if (it.isVideo) it.toVideoImageSettings(zoom).highlightEnabled else it.photoHighlightEnabled
        }) {
            previewCoordinator.setHighlightReconstructionEnabled(it)
        }
        syncSetting({ it.videoProfileAllows(VideoProfileFeature.Dcp) }) { previewCoordinator.setVideoProfileDcp(it) }
        syncZoomed({ it, zoom -> it.toViewfinderImageSettings(zoom) }) {
            previewCoordinator.setVideoImageSettings(it)
            // FCC and defringe are part of the prewarmed pipeline.
            prewarmVideo()
        }
        syncSetting({ it.effectiveVideoBitDepth() }) { prewarmVideo() }
        syncSetting({ it.experimentalZeroCopyEnabled }) { previewCoordinator.setExperimentalZeroCopy(it) }
        // X14U: the multiframe frame ring is off in Video: it held 33 RAW frames (0.6 GB, 0.8 GB with DCG, user's 4K30
        // take, Dec 23) and copied every frame for a burst video never takes. `adb shell setprop debug.rawr.video_mf_off
        // 0` keeps it (the old behaviour); read on each settings change, so switch modes after setting it.
        syncSetting({ it.experimentalMultiframeEnabled && !(it.isVideo && DebugProps.int("debug.rawr.video_mf_off", 1) != 0) }) {
            previewCoordinator.setExperimentalMultiframeEnabled(it)
        }
        // X14U (Dec 27): Settings → RAW → Hot pixel cleanup, process-wide (single photos, merges, DNGs).
        syncSetting({ if (it.hotPixelCleanup) it.hotPixelStrength.level else 0 }) { previewCoordinator.setHotPixelLevel(it) }
        // X14U (Dec 28): Keep bright areas, Photo only (Pano, Burst, Astro and Long exp. come here with it off).
        syncSetting({ it.keepBrightAreas && !it.isVideo }) { previewCoordinator.setKeepBrightAreas(it) }
        syncSetting({ it.persistentEngineEnabled }) { previewCoordinator.setPersistentEngineEnabled(it) }
        // The look first, so enabling the engine builds it with the current look (native keeps it while off).
        syncSetting({ it.effectiveLookForMode().let { l -> l.toControls().toList() to l.lookLutId.orEmpty() } }) { (controls, id) ->
            previewCoordinator.setLook(controls.toFloatArray(), id)
        }
        syncSetting({ it.lookEngineEnabled }) { previewCoordinator.setLookEngineEnabled(it) }
        // Keyed on profile identity + LUT structure (tone normalized out):
        // native profile switches rebuild the tonemap engine, so tone-only
        // edits must not retrigger them (tone flows via setTonemapParameters).
        syncSetting({ it.renderProfileSyncKey() }) { (profile, id, _) ->
            previewCoordinator.setColorRenderProfile(profile, id)
        }
        // X14U (Jan 1): film in video too, where it is recorded (videoFilmOff says where not).
        syncZoomed({ it, zoom -> it.filmShows(zoom) }) { previewCoordinator.setFilmSim(it) }
        syncSetting({ it.viewfinderDivisor }) { previewCoordinator.setViewfinderDivisor(it) }
        syncSetting({ if (it.isVideo) it.filmValues().forVideo() else it.filmValues() }) { look ->
            previewCoordinator.setFilmSimLook(look.toFloatArray(), look.toIntArray())
        }
        syncSetting({ it.peakingSensitivityId }) { id ->
            val sensitivity =
                when (id) {
                    "peaking.low" -> 0.25f
                    "peaking.high" -> 0.75f
                    else -> 0.50f
                }
            previewCoordinator.setFocusPeakingSensitivity(sensitivity)
        }
        syncStream(LiveTonemapState.values.filterNotNull()) { applyTonemapState(it) }
        syncStream(LiveTonemapState.agx.filterNotNull()) { previewCoordinator.setAgxParameters(it) }
        // X14U: the selected imported LUT's own strength (1 for every other profile), per frame: no engine rebuild.
        syncStream(
            kotlinx.coroutines.flow.combine(values.map { it.activeUserLutId() }.distinctUntilChanged(),
                LutStrengthSettings.strengths) { id, _ -> LutStrengthSettings.strengthFor(id) }
                .distinctUntilChanged()
        ) { previewCoordinator.setLutStrength(it) }
        firstApplies = bindings.size
        bindings.forEach { collect -> scope.launch { collect() } }
    }

    private fun <T> syncSetting(select: (SettingsValues) -> T, apply: suspend (T) -> Unit) {
        syncStream(values.map(select).distinctUntilChanged(), apply)
    }

    /** A setting that also depends on Video's digital focal length, which is the capture screen's. */
    private fun <T> syncZoomed(select: (SettingsValues, Float) -> T, apply: suspend (T) -> Unit) {
        syncStream(
            kotlinx.coroutines.flow.combine(
                values, controller.state.map { it.videoCrop.digitalZoom }.distinctUntilChanged(), select
            ).distinctUntilChanged(),
            apply
        )
    }

    private fun <T> syncStream(source: Flow<T>, apply: suspend (T) -> Unit) {
        bindings += {
            var first = true
            source.collect { value ->
                apply(value)
                if (first) {
                    first = false
                    firstApplies--
                    if (firstApplies == 0) previewCoordinator.setInitialConfigReady()
                }
            }
        }
    }

    /**
     * Arms/clears the native idle-preview crop to the exact record window.
     * 16:9 outputs crop the open-gate preview to the centered record rect;
     * Open Gate and Photo show the full frame (clear). Output sizes are
     * sensor-landscape, matching the recorder's frame sizes.
     */
    fun updatePreviewCrop(mode: CaptureMode, crop: com.rawr.camera.video.VideoCrop) {
        // X14U video crop: the native side takes the sensor window, the viewfinder frames it.
        val (source, output) = crop.sizes(rawSize().first, rawSize().second)
        previewCoordinator.setVideoCropSource(source.width, source.height)
        when {
            mode != CaptureMode.Video -> previewCoordinator.clearVideoPreviewCrop()
            crop.isOpenGate && crop.factor == 1f -> previewCoordinator.clearVideoPreviewCrop()
            else -> previewCoordinator.setVideoPreviewCropOut(output.width, output.height)
        }
        prewarmVideo(mode, crop)
    }

    /** The active camera's RAW size (remembered for the crop panel), or the last one known. */
    private fun rawSize(): Pair<Int, Int> {
        runCatching {
            val camera = org.json.JSONObject(previewCoordinator.cameraControlSnapshot())
            val w = camera.optInt("rawWidth")
            val h = camera.optInt("rawHeight")
            if (w > 0 && h > 0) {
                com.rawr.camera.video.VideoCrop.lastRawWidth = w
                com.rawr.camera.video.VideoCrop.lastRawHeight = h
            }
        }
        return com.rawr.camera.video.VideoCrop.lastRawWidth to com.rawr.camera.video.VideoCrop.lastRawHeight
    }

    /** Builds (Video) or frees (Photo) the recording pipeline so recording starts at once. */
    fun prewarmVideo(
        mode: CaptureMode = controller.state.value.captureMode,
        crop: com.rawr.camera.video.VideoCrop = controller.state.value.videoCrop
    ) {
        if (mode != CaptureMode.Video) {
            previewCoordinator.releaseVideoProcessing()
            return
        }
        val output = crop.sizes(rawSize().first, rawSize().second).second
        val (width, height) = output.width to output.height
        previewCoordinator.prewarmVideo(width, height, latestSettings().effectiveVideoBitDepth())
    }

    private fun applyTonemapState(tone: com.rawr.camera.model.ImageToneState) {
        runCatching {
            previewCoordinator.setTonemapParameters(tone)
        }.onFailure {
            // A native hiccup must never cancel the LiveTonemapState collector,
            // or settings -> capture tone sync would die for the rest of the session.
        }
        controller.dispatch(SyncToneControls.fromImageTone(tone))
    }

}
