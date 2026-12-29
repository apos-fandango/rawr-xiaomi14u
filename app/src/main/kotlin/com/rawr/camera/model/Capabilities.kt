package com.rawr.camera.model

data class LensCapability(val id: String, val displayName: String) {
    init {
        require(id.isNotBlank()) { "Lens id must not be blank" }
        require(displayName.isNotBlank()) { "Lens display name must not be blank" }
    }
}

/**
 * One backend-stable exposure choice exposed to the capture screen.
 *
 * [id] is deliberately opaque to Compose. A real application/backend adapter may map it
 * to calibrated sensitivity, shutter, or compensation coordinates without exposing those
 * implementation details to the UI.
 */
data class ExposureCandidate(val id: String, val displayLabel: String) {
    init {
        require(id.isNotBlank()) { "Exposure candidate id must not be blank" }
        require(displayLabel.isNotBlank()) { "Exposure candidate label must not be blank" }
    }
}

data class DiscreteExposureCapability(
    val candidates: List<ExposureCandidate>,
    val fullStopAnchorIds: Set<String>,
    val initialCandidateId: String,
    val magneticSnapAnchorIds: Set<String> = emptySet(),
    /** X14U (Dec 15): choices past the sensor's range (ISO with digital gain), drawn in the accent colour. */
    val accentIds: Set<String> = emptySet()
) {
    init {
        require(candidates.isNotEmpty()) { "Exposure capability must contain at least one candidate" }
        val ids = candidates.map(ExposureCandidate::id)
        require(ids.distinct().size == ids.size) { "Exposure candidate ids must be unique" }
        require(initialCandidateId in ids) { "initialCandidateId must reference a candidate" }
        require(fullStopAnchorIds.all(ids::contains)) { "Full-stop anchors must reference candidate ids" }
        require(magneticSnapAnchorIds.all(ids::contains)) { "Magnetic snap anchors must reference candidate ids" }
    }

    fun indexOf(candidateId: String): Int = candidates.indexOfFirst { it.id == candidateId }

    fun candidate(candidateId: String): ExposureCandidate? = candidates.firstOrNull { it.id == candidateId }

    val initialCandidate: ExposureCandidate
        get() = requireNotNull(candidate(initialCandidateId))
}

data class ManualFocusCapability(
    val supported: Boolean,
    val minNormalized: Float = 0f,
    val maxNormalized: Float = 1f,
    val distanceReadoutTrustworthy: Boolean = false,
    /** Camera2 LENS_INFO_MINIMUM_FOCUS_DISTANCE in diopters; 0 when unknown/fixed-focus. */
    val minimumFocusDistance: Float = 0f,
    /** Camera2 LENS_INFO_HYPERFOCAL_DISTANCE in diopters; 0 when unreported. */
    val hyperfocalDistance: Float = 0f,
    /**
     * Where the lens's own scale has infinity, in diopters: 0 for a true scale. On the X14U's 1x the scale is off, and
     * 0 D lies well past infinity (see [mainLensInfinityDiopters]).
     */
    val infinityDiopters: Float = 0f
) {
    /** [infinityDiopters] on the native MF scale: the end of the focus ruler. */
    val infinityNormalized: Float
        get() = if (infinityDiopters > 0f && infinityDiopters < minimumFocusDistance) 1f - infinityDiopters / minimumFocusDistance else 1f

    /**
     * True dioptres for a value of the lens's scale. The shift fades close by (user, Dec 29, 1x: subjects at 2 m, 1 m and
     * 30 cm read 0.88, 0.67 and 0.28 m = 0.64, 0.49 and 0.24 D too many; infinity 0.41 to 0.57): whole up to 1.5 D of
     * the scale, gone at 5.5 D.
     */
    fun trueDiopters(diopters: Float): Float {
        val left = ((SHIFT_GONE_D - diopters) / (SHIFT_GONE_D - SHIFT_WHOLE_D)).coerceIn(0f, 1f)
        val d = diopters - infinityDiopters * left
        // The lens answers a request for infinity with a reading up to 0.02 D off; past some 28 m it's all the same.
        return if (infinityDiopters > 0f && d < NEAR_INFINITY_D) 0f else d.coerceAtLeast(0f)
    }

    init {
        require(minNormalized in 0f..1f && maxNormalized in 0f..1f) {
            "Manual-focus normalized range must stay inside [0, 1]"
        }
        require(minNormalized <= maxNormalized) { "Manual-focus range must be ordered" }
    }
}

data class CameraCapabilities(
    val lenses: List<LensCapability>,
    val supportedExposureModes: Set<ExposureMode> = ExposureMode.entries.toSet(),
    val shutter: DiscreteExposureCapability,
    val iso: DiscreteExposureCapability,
    val ev: DiscreteExposureCapability,
    val manualFocus: ManualFocusCapability,
    val tapAfSupported: Boolean,
    val fpsChoices: List<Int>,
    val stabilizationOptions: List<String>,
    /** Advertised HAL AWB presets (never contains ManualTempTint). Always contains Auto. */
    val supportedWhiteBalanceModes: Set<WhiteBalanceMode> = setOf(WhiteBalanceMode.Auto),
    /** True when the HAL advertises COLOR_CORRECTION TRANSFORM_MATRIX. */
    val manualWhiteBalanceSupported: Boolean = false,
    /** The lens saves DNG only (200 MP): the output format is shown and captured as DNG. */
    val dngOnly: Boolean = false,
    /** X14U: the lens's RAW stream can run at 60 fps, so video offers 1080p60. */
    val videoSixtyFps: Boolean = false,
    /** The lens's camera session never delivered a frame and recovery gave up. */
    val lensUnavailable: Boolean = false,
    /** Why the last lens profile was refused (the previous one stays in force); empty when none. */
    val profileError: String = ""
) {
    init {
        require(lenses.isNotEmpty()) { "A usable camera capability snapshot must contain at least one lens" }
        require(supportedExposureModes.isNotEmpty()) { "At least one exposure mode must be supported" }
        require(lenses.map(LensCapability::id).distinct().size == lenses.size) { "Lens ids must be unique" }
        require(fpsChoices.all { it > 0 }) { "FPS choices must be positive" }
        require(fpsChoices.distinct().size == fpsChoices.size) { "FPS choices must be unique" }
        require(stabilizationOptions.none(String::isBlank)) { "Stabilization option labels must not be blank" }
    }
}

/**
 * X14U Focus check (Dec 29, the user's four runs): the 1x lens is sharpest on far subjects at 0.41 to 0.57 D of its own
 * scale, on both of its cameras (0 with the 0.5x, 2 alone); at 0 D a far subject keeps 8 to 72 % of its detail, at 0.5 D
 * 86 % or more. The lens is the same at 2x and saved zooms; the 0.5x (camera 0 too) is sharp at 0 D.
 */
internal fun mainLensInfinityDiopters(device: String, cameraId: String, lensId: String): Float {
    if (device != "aurora" || (cameraId != "0" && cameraId != "2")) return 0f
    val zoom = lensId.trim().removeSuffix("x").toFloatOrNull()
    return if (zoom != null && zoom < .95f) 0f else MAIN_LENS_INFINITY_D
}

internal const val MAIN_LENS_INFINITY_D = .5f
private const val SHIFT_WHOLE_D = 1.5f
private const val SHIFT_GONE_D = 5.5f
private const val NEAR_INFINITY_D = .035f
