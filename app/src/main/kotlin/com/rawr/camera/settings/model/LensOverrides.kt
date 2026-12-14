package com.rawr.camera.settings.model

import com.rawr.camera.model.TonemapControlContract
import com.rawr.camera.settings.architecture.editActiveProfileTone
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Per-lens overrides (X14U build). A lens can replace some global settings with its own value: Rawr AE, tone,
 * detail and multiframe settings. [LensProfile.overrides] stores them by key as text; everything not overridden
 * follows the global setting. The capture screen, the camera and captures see the settings with the active lens's
 * overrides applied ([withLensOverrides]); Settings pages keep editing the global values.
 *
 * The active lens is the lens the capture screen shows ([SettingsValues.lastLensId]). A lens option choice that
 * runs as another lens (50 MP -> "50MP") uses that lens's overrides; in video a lens running as its video lens
 * keeps its own overrides.
 */
sealed interface LensOverrideKind {
    /** One of [values] (stored id to label). */
    data class Choice(val values: List<Pair<String, String>>) : LensOverrideKind

    /** A number from [min] to [max] in [step]s, shown with [decimals] and [unit]. */
    data class Number(val min: Float, val max: Float, val step: Float, val decimals: Int, val unit: String = "") :
        LensOverrideKind

    data object Toggle : LensOverrideKind
}

class LensOverrideSpec(
    val key: String,
    val group: String,
    val title: String,
    val kind: LensOverrideKind,
    val read: (SettingsValues) -> String,
    val write: (SettingsValues, String) -> SettingsValues
) {
    /** [value] as the settings show it. */
    fun label(value: String): String = when (val k = kind) {
        is LensOverrideKind.Choice -> k.values.firstOrNull { it.first == value }?.second ?: value
        is LensOverrideKind.Number -> value.toFloatOrNull()?.let { formatNumber(it, k) } ?: value
        LensOverrideKind.Toggle -> if (value == "true") "On" else "Off"
    }

    fun labelOf(values: SettingsValues): String = label(read(values))
}

internal fun formatNumber(value: Float, kind: LensOverrideKind.Number): String {
    val text = if (kind.decimals == 0) value.roundToInt().toString()
    else String.format(Locale.US, "%.${kind.decimals}f", value)
    val signed = if (kind.min < 0f && value > 0f) "+$text" else text
    return if (kind.unit.isEmpty()) signed else "$signed ${kind.unit}"
}

object LensOverrides {
    const val GROUP_DETAIL = "Detail"

    private inline fun <reified E : Enum<E>> choice(label: (E) -> String, entries: List<E> = enumValues<E>().toList()) =
        LensOverrideKind.Choice(entries.map { it.name to label(it) })

    private inline fun <reified E : Enum<E>> enumOf(value: String, fallback: E): E =
        enumValues<E>().firstOrNull { it.name == value } ?: fallback

    private fun float(value: String, fallback: Float, min: Float, max: Float): Float =
        value.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(min, max) ?: fallback

    private fun num(value: Float): String = if (value == value.roundToInt().toFloat()) value.roundToInt().toString() else value.toString()

    private val sharpening = listOf("off" to "Off") + CaptureSharpeningLevel.entries.map { it.name to it.label }

    /**
     * X14U (Nov 29): a lens owns only what depends on its optics and sensor (Detail: sharpening, demosaic, defringe,
     * false colour). Exposure options, tone, denoise and the merge are a preset's (one owner per setting, no
     * overrides of the live values). Stored keys of retired specs are dropped when the lens list is read.
     */
    val all: List<LensOverrideSpec> = listOf(
        // Detail
        LensOverrideSpec("detail.sharpening", GROUP_DETAIL, "Capture Sharpening", LensOverrideKind.Choice(sharpening),
            read = { if (!it.photoCaptureSharpeningEnabled) "off" else it.photoCaptureSharpeningLevel.name },
            write = { s, v ->
                if (v == "off") s.copy(photoCaptureSharpeningEnabled = false)
                else s.copy(photoCaptureSharpeningEnabled = true,
                    photoCaptureSharpeningLevel = enumOf(v, s.photoCaptureSharpeningLevel))
            }),
        LensOverrideSpec("detail.demosaic", GROUP_DETAIL, "Demosaic", choice<DemosaicAlgorithm>({ it.label }),
            read = { it.demosaicAlgorithm.name },
            write = { s, v -> s.copy(demosaicAlgorithm = enumOf(v, s.demosaicAlgorithm)) }),
        LensOverrideSpec("detail.defringe", GROUP_DETAIL, "Defringe", LensOverrideKind.Toggle,
            read = { it.photoDefringeEnabled.toString() },
            write = { s, v -> s.copy(photoDefringeEnabled = v == "true") }),
        LensOverrideSpec("detail.defringeStrength", GROUP_DETAIL, "Defringe Strength",
            LensOverrideKind.Number(0f, 2f, 0.1f, 1),
            read = { num(it.photoDefringeStrength) },
            write = { s, v -> s.copy(photoDefringeStrength = float(v, s.photoDefringeStrength, 0f, 2f)) }),
        LensOverrideSpec("detail.fccSteps", GROUP_DETAIL, "False Colour Correction Steps",
            LensOverrideKind.Number(1f, 8f, 1f, 0),
            read = { it.photoFccSteps.toString() },
            write = { s, v -> s.copy(photoFccSteps = float(v, s.photoFccSteps.toFloat(), 1f, 8f).roundToInt()) })
    )

    private val byKey = all.associateBy { it.key }

    fun spec(key: String): LensOverrideSpec? = byKey[key]

    val groups: List<String> = listOf(GROUP_DETAIL)

    /** [values] with [overrides] applied; unknown keys are ignored. */
    fun apply(values: SettingsValues, overrides: Map<String, String>): SettingsValues =
        overrides.entries.fold(values) { acc, (key, value) -> byKey[key]?.write?.invoke(acc, value) ?: acc }
}

private fun sameName(a: String?, b: String?): Boolean =
    a != null && b != null && a.trim().equals(b.trim(), ignoreCase = true)

/**
 * The lens whose overrides apply now: the capture screen's lens, or the lens one of its chosen option choices runs
 * as (photo mode). In video a lens running as its video lens keeps its own overrides.
 */
fun SettingsValues.overrideLens(runAs: Boolean = true): LensProfile? {
    val lenses = lensProfiles ?: return null
    val lens = lenses.firstOrNull { sameName(it.name, lastLensId) } ?: return null
    if (isVideo || !runAs) return lens
    val runAs = lens.runAsTarget() ?: return lens
    return lenses.firstOrNull { sameName(it.name, runAs) } ?: lens
}

/** The lens a chosen option choice of this lens runs as ("50MP"), or null. */
fun LensProfile.runAsTarget(): String? {
    val picks = options.effectivePicks()
    return options.indices.asSequence()
        .mapNotNull { row -> options[row].choices.getOrNull(picks[row])?.runAs?.trim()?.takeIf { it.isNotEmpty() } }
        .firstOrNull()
}

/**
 * The lens the chosen run-as choice runs this lens as, with this lens's picks carried to the rows they share (as the
 * camera runs it): the 1x's Aperture pick picks the 50MP lens's Aperture row, whose non-f/2 choices patch it into a
 * companion-viewfinder lens. Null when no chosen choice runs as another lens.
 */
fun LensProfile.runAsResolved(lenses: List<LensProfile>): LensProfile? {
    val name = runAsTarget() ?: return null
    val target = lenses.firstOrNull { it.name.trim().equals(name, ignoreCase = true) } ?: return null
    return runCatching {
        com.rawr.camera.settings.preferences.LensOptionsCodec.resolve(
            com.rawr.camera.settings.preferences.LensOptionsCodec.videoTarget(this, target, video = false))
    }.getOrNull() ?: target
}

/**
 * The chosen option runs this lens as another one all the time while chosen (Photo / Pro), not only for the shot:
 * X14U 3x 50 MP "Camera preview" (a camera-processed companion viewfinder; a "Rawr view" one,
 * [LensSession.companionPerShot], runs only for the shot), or a [LensSession.runWhileChosen] lens (Dec 15: 50 MP with
 * Rawr's own RAW viewfinder and live AF in one session).
 */
fun LensProfile.runsAsCompanion(lenses: List<LensProfile>): Boolean =
    runAsResolved(lenses)?.session?.let { (it.companionViewfinder && !it.companionPerShot) || it.runWhileChosen } == true

/** X14U "Rawr view" 50 MP: the shot switches to a companion-viewfinder lens (AF at the shot, frames held off screen). */
fun LensProfile.runsAsCompanionForShot(lenses: List<LensProfile>): Boolean =
    runAsResolved(lenses)?.session?.let { it.companionViewfinder && it.companionPerShot && !it.runWhileChosen } == true

/** True when the lens holds overrides for this lens row's pill dot (its own or its run-as lens's). */
fun LensProfile.hasOverrides(): Boolean = overrides.isNotEmpty()

/**
 * Settings with the active lens's overrides applied (what the camera and captures use). [runAs] false: the lens's own
 * overrides even while a choice runs the shot as another lens (X14U Pano and Burst shoot 12 MP frames).
 */
fun SettingsValues.withLensOverrides(runAs: Boolean = true): SettingsValues {
    val overrides = overrideLens(runAs)?.overrides.orEmpty()
    return if (overrides.isEmpty()) this else LensOverrides.apply(this, overrides)
}

/** [lensName]'s overrides replaced by [overrides] ([deviceDefaults] when the user list isn't customised yet). */
fun SettingsValues.withLensOverrideMap(
    lensName: String,
    overrides: Map<String, String>,
    deviceDefaults: List<LensProfile> = emptyList()
): SettingsValues {
    val lenses = lensProfiles ?: deviceDefaults
    if (lenses.none { sameName(it.name, lensName) }) return this
    return copy(lensProfiles = lenses.map { if (sameName(it.name, lensName)) it.copy(overrides = overrides) else it })
}

/**
 * Applies a capture-screen [edit] to the settings the user sees (the active lens's overrides applied): a setting the
 * lens overrides is written to the override, the rest to the global value. Keys in [perLens] that the edit changes
 * always become an override of the active lens (the HDR+ button remembers its state per lens). The edit must not
 * switch the capture mode or colour profile (tone overrides follow the active profile).
 */
fun SettingsValues.editThroughLens(
    perLens: Set<String> = emptySet(),
    deviceDefaults: List<LensProfile> = emptyList(),
    edit: (SettingsValues) -> SettingsValues
): SettingsValues {
    val lens = overrideLens() ?: (lensProfiles ?: deviceDefaults).firstOrNull { sameName(it.name, lastLensId) }
        ?: return edit(this)
    val overrides = lens.overrides
    val effective = if (overrides.isEmpty()) this else LensOverrides.apply(this, overrides)
    val edited = edit(effective)
    var base = edited
    val next = overrides.toMutableMap()
    LensOverrides.all.forEach { spec ->
        val key = spec.key
        val now = spec.read(edited)
        val changed = now != spec.read(effective)
        if (key in overrides || (key in perLens && changed)) {
            if (changed) next[key] = now
            base = spec.write(base, spec.read(this))
        }
    }
    return if (next == overrides) base else base.withLensOverrideMap(lens.name, next, deviceDefaults)
}

/** X14U (Nov 29): the lenses that set their own Detail settings, e.g. "1x: Demosaic RCD · 50MP: Sharpening Sharpest". */
fun lensDetailSummary(values: SettingsValues): String =
    values.lensProfiles.orEmpty().filter { it.overrides.isNotEmpty() }.joinToString(" · ") { lens ->
        lens.name + ": " + lens.overrides.entries.mapNotNull { (k, v) ->
            LensOverrides.spec(k)?.let { "${it.title.removePrefix("Capture ")} ${it.label(v)}" }
        }.joinToString(", ")
    }
