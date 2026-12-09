package com.rawr.camera.night

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.roundToInt

/** X14U Night mode plans (Dec 4): Auto picks Low light or Astro from the scene. */
/** Dec 4 (user): tripod only; handheld night stays in Photo / Pro with merge (more frames, DCG). */
enum class NightPlan(val label: String) { Auto("AUTO"), LowLight("LOW LIGHT"), Astro("ASTRO") }

/** What a Night shot will take: [frames] equal frames of [frameShutterS] at [iso]. */
data class NightShot(
    /** Auto resolved to Low light or Astro. */
    val plan: NightPlan,
    val frameShutterS: Double,
    val iso: Int,
    val frames: Int,
) {
    val totalS: Double get() = frameShutterS * frames
}

/**
 * The Night planner (pure, so it can be tested). The scene comes in as the viewfinder's own exposure: the shutter and
 * ISO the camera's AE settled on ([meteredShutterS] x [meteredIso], with its EV bias already in). A Night frame keeps
 * that exposure (shutter x ISO), spread over a longer shutter at a lower ISO.
 *
 * - **Astro:** 8 s frames (Dec 9; were 15 s by the NPF rule t = (35 N + 30 p) / f = 17.6 s for the 1x, but NPF is a
 *   lenient "looks fine on screen" bound: measured on the user's 4 min stack, 15 s frames trailed ~3 px and stars came
 *   out 5 px wide; twice the frames for the same time keep the noise), at ISO 3200 (Dec 6, from the X14U darks): with
 *   DCG on the camera takes it as ISO 800 analog in 14 bits (the rest is digital gain after the RAW), which has the
 *   same noise for the same light as ISO 3200 in 10 bits and 2 stops more room for bright stars. The stack sets the
 *   brightness from the measured sky, so the meter (which can't see a starry sky) and the Night look don't change
 *   Astro. Frames fill the time (Auto = 4 min).
 * - **Low light:** the shortest frame that reaches base-ish ISO (100-800), at most 8 s; 8 frames on Auto.
 * - **Auto:** Astro when the scene is darker than about EV100 -1 (moonless or moonlit landscapes), else Low light.
 */
object NightPlanner {
    /** Frame shutters offered (seconds). */
    val SHUTTERS = listOf(0.25, 0.5, 1.0, 2.0, 3.0, 4.0, 6.0, 8.0, 10.0, 13.0, 15.0, 20.0, 25.0, 30.0)
    /** ISO steps (1/3 stop). */
    val ISOS = listOf(50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200)
    /** TIME choices (seconds); 0 = Auto. */
    val TIMES = listOf(0, 30, 60, 120, 240, 360)
    const val ASTRO_AUTO_TIME_S = 240
    const val LOW_LIGHT_AUTO_FRAMES = 8
    const val MIN_FRAMES = 4
    /** Native burst limit (capture journal). */
    const val MAX_FRAMES = 30
    const val LOW_LIGHT_MAX_FRAME_S = 8.0
    /** Darker than this (EV at ISO 100) is a sky for stars. */
    const val ASTRO_BELOW_EV100 = -1.0
    /** Astro's fixed ISO (see the class comment). */
    const val ASTRO_ISO = 3200
    /** Astro's frame shutter (Dec 9, see the class comment). */
    const val ASTRO_FRAME_S = 8.0
    /**
     * Astro probe (Dec 9): the brightest the frame's scene median (luma, share of the clip) may get; a brighter sky
     * (twilight, moonlight, city glow) lowers the ISO, then the shutter. The user's twilight stack (Dec 9 18:00) had its
     * median at 12% in 15 s frames, the clear-night ones 2-3%. adb: debug.rawr.astro_target (percent).
     */
    const val ASTRO_SKY_TARGET = 0.05
    /** Astro's lowest ISO when the probe lowers it (DCG's analog base). */
    const val ASTRO_ISO_MIN = 800

    /** NPF rule (seconds) for a lens: aperture N, pixel pitch in µm, real focal length in mm. */
    fun npfSeconds(fNumber: Double, pitchUm: Double, focalMm: Double): Double = (35.0 * fNumber + 30.0 * pitchUm) / focalMm

    /** The 1x (LYT-900, 12 MP binned): 17.6 s. */
    val ASTRO_NPF_S = npfSeconds(1.63, 3.2, 8.7)

    /** Scene brightness as EV at ISO 100. */
    fun ev100(fNumber: Double, shutterS: Double, iso: Int): Double =
        log2(fNumber * fNumber / shutterS) - log2(iso / 100.0)

    fun plan(
        asked: NightPlan,
        timeS: Int,
        fNumber: Double,
        meteredShutterS: Double,
        meteredIso: Int,
    ): NightShot {
        val exposure = meteredShutterS * meteredIso  // shutter x ISO the scene needs
        val plan = when (asked) {
            NightPlan.Auto -> if (ev100(fNumber, meteredShutterS, meteredIso) < ASTRO_BELOW_EV100) NightPlan.Astro
                else NightPlan.LowLight
            else -> asked
        }
        return when (plan) {
            NightPlan.Astro -> {
                val shutter = SHUTTERS.last { it <= ASTRO_FRAME_S }
                val iso = ASTRO_ISO
                val time = if (timeS > 0) timeS else ASTRO_AUTO_TIME_S
                NightShot(plan, shutter, iso, (time / shutter).roundToInt().coerceIn(MIN_FRAMES, MAX_FRAMES))
            }
            else -> {
                // The shortest frame that gets to ISO 100 or below, else the longest allowed with the ISO it needs.
                val shutter = SHUTTERS.firstOrNull { it <= LOW_LIGHT_MAX_FRAME_S && exposure / it <= 100.0 }
                    ?: LOW_LIGHT_MAX_FRAME_S
                val iso = nearestIso(exposure / shutter, 50, 800)
                val frames = if (timeS > 0) (timeS / shutter).roundToInt() else LOW_LIGHT_AUTO_FRAMES
                NightShot(NightPlan.LowLight, shutter, iso, frames.coerceIn(MIN_FRAMES, MAX_FRAMES))
            }
        }
    }

    /**
     * Astro after the probe (Dec 9): [probeKeyRelEv] is a viewfinder frame's scene median (log2 luma relative to its
     * clip) at [probeShutterS] x [probeIso]. Its brightness at the planned frame is predicted from the exposure ratio;
     * over [target], the ISO comes down first (to [ASTRO_ISO_MIN]), then the shutter, and the frames fill the time again.
     * Unchanged when the sky is dark enough. Returns the shot and the predicted median at its frame.
     */
    fun astroForProbe(
        shot: NightShot,
        timeS: Int,
        probeShutterS: Double,
        probeIso: Double,
        probeKeyRelEv: Double,
        target: Double = ASTRO_SKY_TARGET,
    ): Pair<NightShot, Double> {
        if (shot.plan != NightPlan.Astro || probeShutterS <= 0.0 || probeIso <= 0.0 || !probeKeyRelEv.isFinite()) return shot to Double.NaN
        val ratio = shot.frameShutterS * shot.iso / (probeShutterS * probeIso)
        val predicted = Math.pow(2.0, probeKeyRelEv) * ratio
        if (predicted <= target) return shot to predicted
        val want = shot.frameShutterS * shot.iso * target / predicted  // shutter x ISO for the target
        val iso = ISOS.filter { it in ASTRO_ISO_MIN..shot.iso }.lastOrNull { want / it >= shot.frameShutterS } ?: ASTRO_ISO_MIN
        val shutter = if (want / iso >= shot.frameShutterS) shot.frameShutterS
            else SHUTTERS.lastOrNull { it <= want / iso } ?: SHUTTERS.first()
        val time = if (timeS > 0) timeS else ASTRO_AUTO_TIME_S
        val frames = (time / shutter).roundToInt().coerceIn(MIN_FRAMES, MAX_FRAMES)
        val out = NightShot(NightPlan.Astro, shutter, iso, frames)
        return out to predicted * (shutter * iso) / (shot.frameShutterS * shot.iso)
    }

    private fun nearestIso(want: Double, min: Int, max: Int): Int =
        ISOS.filter { it in min..max }.minBy { abs(ln(it / want.coerceAtLeast(1.0))) }

    /** "15\"", "1/4", "2\"" as on the readout row. */
    fun shutterLabel(s: Double): String = when {
        s >= 1.0 -> "${if (s % 1.0 == 0.0) s.toInt().toString() else s.toString()}\""
        else -> "1/${(1.0 / s).roundToInt()}"
    }

    /**
     * The viewfinder readout back to seconds ("1/30", "1/33k", "0.8s", "15s"; ExposureFormat), for the plan shown
     * before the press. Null when it isn't a shutter speed (an angle, a blank).
     */
    fun parseShutterLabel(label: String?): Double? {
        val t = label?.trim()?.lowercase() ?: return null
        return when {
            t.startsWith("1/") -> t.removePrefix("1/").let { d ->
                if (d.endsWith("k")) d.dropLast(1).toDoubleOrNull()?.let { 1.0 / (it * 1000.0) }
                else d.toDoubleOrNull()?.let { 1.0 / it }
            }
            t.endsWith("s") -> t.dropLast(1).toDoubleOrNull()
            else -> null
        }?.takeIf { it > 0.0 && it.isFinite() }
    }

    /** "16 × 15\"" as on the plan plate. */
    fun shotLabel(shot: NightShot): String = "${shot.frames} × ${shutterLabel(shot.frameShutterS)}"

    /** "4:00" */
    fun durationLabel(s: Double): String {
        if (s < 10.0) return "%.1f s".format(java.util.Locale.ROOT, s)
        val t = s.roundToInt()
        return "${t / 60}:${(t % 60).toString().padStart(2, '0')}"
    }
}
