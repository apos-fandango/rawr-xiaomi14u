package com.rawr.camera.settings.model

import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.WhiteBalanceMode
import com.rawr.camera.model.renderExposureTenthsOf
import org.json.JSONArray
import org.json.JSONObject

/**
 * X14U presets (Nov 17): named sets of the current settings, like the stock camera's parameter presets. P0 is the
 * baseline every reset goes back to; P1, P2… follow in strip order (numbers go by position). A preset holds only
 * the groups chosen when it was saved; applying it leaves the rest as they are.
 */
enum class PresetGroup(val id: String, val label: String) {
    /** Exposure mode with its S / ISO / EV values, and the Rawr AE options. */
    Exposure("exposure", "Exposure"),
    WhiteBalance("wb", "White balance"),
    /** Lens, zoom (or the video crop) and aperture. */
    Lens("lens", "Lens and zoom"),
    /** Profile, tone (or AgX), highlights and tone mapping, and the LUTs' strengths. */
    Look("look", "Look"),
    Film("film", "Film recipe"),
    /**
     * HDR+ (multiframe) and its tuning (merge, frames, reference, Rexturation), denoise. X14U (Nov 29): demosaic,
     * sharpening, defringe and false colour are the lens's (one owner per setting); UltraHDR is an output setting.
     */
    Processing("processing", "Merge and processing");

    companion object {
        fun fromId(id: String): PresetGroup? = entries.firstOrNull { it.id == id }
        /** Settings-only groups (no camera state): what P0 compares for its "changed" mark. */
        val settingsGroups = setOf(Look, Film, Processing)
    }
}

/** Exposure as the camera screen holds it: mode and the requested S / ISO / EV candidates. */
data class PresetExposure(
    val mode: String,
    val shutterId: String,
    val isoId: String,
    val evId: String,
    /** As shown when saved ("M · 1/15 · ISO 800"). */
    val label: String = "",
    /** Dec 26: full manual's EV (render exposure, 0.1 EV steps); null where the EV cell is the camera's or the meter. */
    val renderEvTenths: Int? = null
)

data class PresetWhiteBalance(
    val mode: String,
    val kelvin: Int,
    val tint: Int,
    /** X14U (Dec 25): the shift on top of auto white balance (0 in profiles saved before it). */
    val shiftMg: Int = 0,
    val shiftAb: Int = 0
)

/** Lens, its total zoom (photo, chain units; 0 = the lens's own), video crop, and the aperture choice's label. */
data class PresetLens(val lensId: String, val zoom: Float, val videoCrop: Float, val aperture: String?)

/** The camera-screen part of a preset (not in SettingsValues). */
data class PresetCamera(
    val exposure: PresetExposure? = null,
    val whiteBalance: PresetWhiteBalance? = null,
    val lens: PresetLens? = null
)

data class CapturePreset(
    val id: String,
    val name: String,
    val groups: Set<PresetGroup>,
    /** The settings when saved, as backup-style preference JSON (see PresetSettingsCodec). */
    val settings: String,
    val camera: PresetCamera = PresetCamera(),
    /** X14U (Nov 29): LUT strengths by LUT id when saved (Look group); kept outside SettingsValues. */
    val lutStrengths: Map<String, Float> = emptyMap()
) {
    val isBaseline: Boolean get() = id == BASELINE_ID

    companion object {
        const val BASELINE_ID = "p0"
        const val MAX_NAME = 16
        const val MAX_PRESETS = 20

        fun encodeList(list: List<CapturePreset>): String = JSONArray().apply {
            list.forEach { p ->
                put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("groups", JSONArray(p.groups.map { it.id }))
                    put("settings", p.settings)
                    p.camera.exposure?.let { e ->
                        put("exposure", JSONObject().put("mode", e.mode).put("s", e.shutterId).put("iso", e.isoId).put("ev", e.evId)
                            .put("label", e.label).apply { e.renderEvTenths?.let { put("rev", it) } })
                    }
                    p.camera.whiteBalance?.let { w ->
                        put("wb", JSONObject().put("mode", w.mode).put("k", w.kelvin).put("tint", w.tint)
                            .put("mg", w.shiftMg).put("ab", w.shiftAb))
                    }
                    if (p.lutStrengths.isNotEmpty()) put("lut", JSONObject().apply {
                        p.lutStrengths.forEach { (k, v) -> put(k, v.toDouble()) }
                    })
                    p.camera.lens?.let { l ->
                        put("lens", JSONObject().put("id", l.lensId).put("zoom", l.zoom.toDouble())
                            .put("crop", l.videoCrop.toDouble()).apply { l.aperture?.let { put("f", it) } })
                    }
                })
            }
        }.toString()

        fun decodeList(raw: String?): List<CapturePreset> {
            if (raw.isNullOrBlank()) return emptyList()
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            return (0 until array.length()).mapNotNull { i ->
                runCatching {
                    val o = array.getJSONObject(i)
                    val groups = o.optJSONArray("groups")?.let { g ->
                        (0 until g.length()).mapNotNull { PresetGroup.fromId(g.getString(it)) }.toSet()
                    }.orEmpty()
                    CapturePreset(
                        id = o.getString("id"),
                        name = o.optString("name").take(MAX_NAME),
                        groups = groups,
                        settings = o.optString("settings", "{}"),
                        camera = PresetCamera(
                            exposure = o.optJSONObject("exposure")?.let { e ->
                                PresetExposure(e.getString("mode"), e.getString("s"), e.getString("iso"), e.getString("ev"),
                                    e.optString("label"),
                                    if (e.has("rev")) e.getInt("rev").coerceIn(-50, 50) else null)
                            },
                            whiteBalance = o.optJSONObject("wb")?.let { w ->
                                PresetWhiteBalance(w.getString("mode"), w.getInt("k"), w.getInt("tint"),
                                    w.optInt("mg", 0).coerceIn(-50, 50), w.optInt("ab", 0).coerceIn(-50, 50))
                            },
                            lens = o.optJSONObject("lens")?.let { l ->
                                PresetLens(l.getString("id"), l.optDouble("zoom", 0.0).toFloat(),
                                    l.optDouble("crop", 1.0).toFloat(), l.optString("f").takeIf { it.isNotEmpty() })
                            }
                        ),
                        lutStrengths = o.optJSONObject("lut")?.let { m ->
                            m.keys().asSequence().associateWith { m.getDouble(it).toFloat().coerceIn(0f, 1f) }
                        }.orEmpty()
                    )
                }.getOrNull()
            }.distinctBy { it.id }
        }
    }
}

/** P0 first (made from [fallback] when missing), then the others in order. */
fun List<CapturePreset>.withBaseline(fallback: () -> CapturePreset): List<CapturePreset> {
    val baseline = firstOrNull { it.isBaseline } ?: fallback()
    return listOf(baseline) + filterNot { it.isBaseline }
}

/** "P0", "P1"… by position. */
fun List<CapturePreset>.label(id: String): String = "P${indexOfFirst { it.id == id }.coerceAtLeast(0)}"

/**
 * The settings of [groups] taken from [snap] (a preset's saved settings, decoded) into these settings. A LUT, saved
 * AgX look or film preset deleted since the preset was saved is left as it is now.
 */
fun SettingsValues.withPresetGroups(snap: SettingsValues, groups: Set<PresetGroup>): SettingsValues {
    var v = this
    fun lut(id: String?, current: String?) = if (id == null || v.userLutProfiles.any { it.id == id }) id else current
    fun agxLook(id: String?, current: String?) = if (id == null || v.agxLooks.any { it.id == id }) id else current
    if (PresetGroup.Exposure in groups) v = v.copy(rawrAe = snap.rawrAe)
    if (PresetGroup.Look in groups) {
        val photoLut = lut(snap.selectedUserLutProfileId, v.selectedUserLutProfileId)
        val videoLut = lut(snap.videoUserLutProfileId, v.videoUserLutProfileId)
        v = v.copy(
            colorRenderProfile = if (snap.colorRenderProfile == ColorRenderProfile.UserLut && photoLut == null)
                v.colorRenderProfile else snap.colorRenderProfile,
            selectedUserLutProfileId = photoLut,
            agxPreset = snap.agxPreset,
            selectedAgxLookId = agxLook(snap.selectedAgxLookId, v.selectedAgxLookId),
            // With Rextone, render exposure is full manual's EV: it belongs to the Exposure group (renderEvTenths).
            rawrBaseTone = if (v.lookEngineEnabled) snap.rawrBaseTone.copy(renderExposure = v.rawrBaseTone.renderExposure)
                else snap.rawrBaseTone,
            srgbTone = snap.srgbTone,
            rec709Tone = snap.rec709Tone,
            agxTone = if (v.lookEngineEnabled) snap.agxTone.copy(renderExposure = v.agxTone.renderExposure)
                else snap.agxTone,
            agxValues = snap.agxValues,
            imageTone = snap.imageTone,
            photoHighlightEnabled = snap.photoHighlightEnabled,
            photoHighlightMethod = snap.photoHighlightMethod,
            photoHighlightThreshold = snap.photoHighlightThreshold,
            photoHighlightCompression = snap.photoHighlightCompression,
            highlightProtection = snap.highlightProtection,
            photoToneMapping = snap.photoToneMapping,
            localToneShadowsEv = snap.localToneShadowsEv,
            localToneTuning = snap.localToneTuning,
            autoKeyExposure = snap.autoKeyExposure,
            videoColorRenderProfile = if (snap.videoColorRenderProfile == ColorRenderProfile.UserLut && videoLut == null)
                v.videoColorRenderProfile else snap.videoColorRenderProfile,
            videoUserLutProfileId = videoLut,
            videoAgxPreset = snap.videoAgxPreset,
            videoAgxLookId = agxLook(snap.videoAgxLookId, v.videoAgxLookId),
            videoLogEnabled = snap.videoLogEnabled,
            videoLogProfile = snap.videoLogProfile,
            videoAutoKeyExposure = snap.videoAutoKeyExposure,
            videoHighlightEnabled = snap.videoHighlightEnabled,
            videoHighlightMethod = snap.videoHighlightMethod,
            videoHighlightThreshold = snap.videoHighlightThreshold,
            videoHighlightCompression = snap.videoHighlightCompression
        )
        // X14U Rextone step 3 (Dec 21): with the look engine on, the Look group is the look in use (a tone or film
        // look, with any unsaved changes). A look deleted since the preset was saved leaves the current one.
        if (v.lookEngineEnabled && snap.lookEngineEnabled) {
            val saved = snap.activeLookId?.let { v.lookLibrary.byId(it) }
            if (saved != null) v = v.copy(activeLookId = saved.id, look = snap.look ?: saved.look)
        }
    }
    // Rextone: film is part of the look, so a Look group already brought it; a Film group alone sets the look's film.
    if (PresetGroup.Film in groups && v.lookEngineEnabled && snap.lookEngineEnabled && PresetGroup.Look !in groups) {
        val f = snap.effectiveLook()
        v = v.copy(look = v.effectiveLook().copy(filmOn = f.filmOn, film = f.film, filmPresetId = f.filmPresetId))
    }
    if (PresetGroup.Film in groups) {
        val known = snap.selectedFilmPresetId == null || v.filmPresets.any { it.id == snap.selectedFilmPresetId } ||
            FilmFactoryPresets.all.any { it.id == snap.selectedFilmPresetId }
        v = v.copy(
            filmSimEnabled = snap.filmSimEnabled,
            filmSimLook = snap.filmSimLook,
            selectedFilmPresetId = if (known) snap.selectedFilmPresetId else v.selectedFilmPresetId
        )
    }
    if (PresetGroup.Processing in groups) v = v.copy(
        experimentalMultiframeEnabled = snap.experimentalMultiframeEnabled,
        multiframeBaseFrameMode = snap.multiframeBaseFrameMode,
        multiframeChromaDenoise = snap.multiframeChromaDenoise,
        multiframeRextureNativeRgb = snap.multiframeRextureNativeRgb,
        multiframeRextureDetailRestore = snap.multiframeRextureDetailRestore,
        multiframeTuning = snap.multiframeTuning,
        zoomMergeAlgorithm = snap.zoomMergeAlgorithm,
        photoDenoise = snap.photoDenoise,
        dualAutoContrast = snap.dualAutoContrast,
        dualContrastPercent = snap.dualContrastPercent
    )
    return v
}

/**
 * Full manual's EV in a preset saved before it was kept with the exposure (Dec 26): with Rextone on, the one in its
 * saved settings ([snap]). Without Rextone it stays part of the Look group, as before.
 */
fun PresetCamera.withRenderEvFrom(snap: SettingsValues?, lookEngineEnabled: Boolean): PresetCamera {
    val e = exposure ?: return this
    if (!lookEngineEnabled || snap == null || e.renderEvTenths != null || e.mode != ExposureMode.Manual.name) return this
    return copy(exposure = e.copy(renderEvTenths = renderExposureTenthsOf(snap.activeProfileTone().renderExposure)))
}

/** P0's camera part where it holds none of its own (Dec 26, user): A, EV 0 and auto white balance. */
val BASELINE_EXPOSURE = PresetExposure(ExposureMode.Auto.name, "", "", "")
val BASELINE_WHITE_BALANCE = PresetWhiteBalance(WhiteBalanceMode.Auto.name, WhiteBalanceMode.TEMP_DEFAULT_K, 0)

fun PresetCamera.withBaselineDefaults(): PresetCamera =
    copy(exposure = exposure ?: BASELINE_EXPOSURE, whiteBalance = whiteBalance ?: BASELINE_WHITE_BALANCE)

/**
 * Dec 27 (user: "is the film recipe tile redundant?"): with Rextone on, a look brings its film, so Look stands for both
 * wherever a preset's parts are listed ([held]: the preset's groups; null when saving a new one). Film shows by itself
 * only in a preset that holds film without a look: there it still gives the look in use its film.
 */
fun presetGroupsShown(lookEngine: Boolean, held: Set<PresetGroup>? = null): List<PresetGroup> =
    PresetGroup.entries.filter {
        it != PresetGroup.Film || !lookEngine || (held != null && PresetGroup.Film in held && PresetGroup.Look !in held)
    }

/** The groups a new preset holds for the parts chosen: with Rextone on, film goes with the look. */
fun Set<PresetGroup>.withFilmOfLook(lookEngine: Boolean): Set<PresetGroup> = when {
    !lookEngine -> this
    PresetGroup.Look in this -> this + PresetGroup.Film
    else -> this - PresetGroup.Film
}

/** Leaves [group] out; with Rextone on, the look takes its film along. */
fun Set<PresetGroup>.leavingOut(group: PresetGroup, lookEngine: Boolean): Set<PresetGroup> =
    if (lookEngine && group == PresetGroup.Look) this - PresetGroup.Look - PresetGroup.Film else this - group

/** One line per group for the preset's details. */
fun SettingsValues.presetSummary(group: PresetGroup): String = when (group) {
    PresetGroup.Exposure -> if (rawrAe.enabled) "Rawr AE" else "Device AE"
    PresetGroup.WhiteBalance -> ""
    PresetGroup.Lens -> ""
    PresetGroup.Look -> if (lookEngineEnabled) lookLibrary.resolve(activeLookId).let { saved ->
            (lookLibrary.numbers()[saved.id]?.let { "$it " } ?: "") + saved.name
        } else activeProfileLabel()
    PresetGroup.Film -> if (!filmSimEnabled) "Off"
        else (filmPresets.firstOrNull { it.id == selectedFilmPresetId }?.name
            ?: FilmFactoryPresets.all.firstOrNull { it.id == selectedFilmPresetId }?.name ?: "On")
    PresetGroup.Processing -> buildList {
        if (experimentalMultiframeEnabled) {
            add("HDR+ on")
            add("${multiframeTuning.maxFrames} frames")
            if (multiframeTuning.mergeAlgorithm == MultiframeMergeAlgorithm.Rexture)
                add(if (multiframeRextureDetailRestore) "Rexturation" else "no Rexturation")
        } else add("HDR+ off")
        if (photoDenoise !is DenoiseConfig.Off) add("denoise")
    }.joinToString(" · ")
}
