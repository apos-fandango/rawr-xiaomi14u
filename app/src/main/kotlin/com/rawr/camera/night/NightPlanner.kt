package com.rawr.camera.night

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.roundToInt

/**
 * The two tripod modes on the strip that share the Night machinery (planner, run screen, self-timer, stacker):
 * Night (the sky) and Motion (long exposure, Dec 10).
 */
enum class NightFamily { Sky, Motion }

/**
 * Plans (Dec 4, Night; Dec 10: Low light and Auto removed (the user's tests: Pro with DCG and a 30-frame burst
 * matched it with more control), Motion's SMOOTH and LIGHT TRAILS added). Tripod only.
 */
enum class NightPlan(val label: String, val family: NightFamily, /** On the button by the shutter. */ val short: String = label) {
    /** Dec 23 (user): the mode is Astro now, so its point-stars plan is STARS. */
    Astro("STARS", NightFamily.Sky),
    /**
     * Night STAR TRAILS (Dec 17): 10 s frames one after another for as long as the TIME (or until stopped), each added
     * to a running combine as it comes in (stars draw their arcs, sky and ground averaged); the build-up shows live.
     */
    StarTrails("STAR TRAILS", NightFamily.Sky, "TRAILS"),
    /** Motion: frames averaged without alignment (water, clouds, traffic smoothed; one long exposure). */
    Smooth("SMOOTH MOTION", NightFamily.Motion, "SMOOTH"),
    /** Motion: each pixel's brightest moment where something passed (car lights, trails), else the average. */
    Trails("LIGHT TRAILS", NightFamily.Motion, "TRAILS");

    companion object {
        fun of(family: NightFamily): List<NightPlan> = entries.filter { it.family == family }
    }
}

/** What a Night / Motion shot will take: [frames] equal frames of [frameShutterS] at [iso]. */
data class NightShot(
    val plan: NightPlan,
    val frameShutterS: Double,
    val iso: Int,
    val frames: Int,
    /** Motion: too bright for frames longer than the viewfinder's (dusk, night or an ND filter needed). */
    val tooBright: Boolean = false,
) {
    /**
     * The time the frames cover. Short frames (Dec 12, daylight Smooth motion) come from the viewfinder's stream, one
     * every 1/30 s at least, so they cover more than their shutters add up to.
     */
    val totalS: Double get() = maxOf(frameShutterS, NightPlanner.VIEWFINDER_FRAME_S) * frames

    /**
     * Dec 12: daylight Smooth motion's short viewfinder frames are taken in the hand; the stacker lines each up with the
     * middle one before averaging (a tripod run's frames are averaged as they are).
     */
    val handheld: Boolean get() = plan == NightPlan.Smooth && !tooBright && frameShutterS <= NightPlanner.VIEWFINDER_MAX_S + 1e-9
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
 * - **Motion SMOOTH / LIGHT TRAILS (Dec 10):** the scene's exposure (metered, EV in) spread over the longest frame
 *   the lowest ISO allows, frames back to back to fill the LENGTH. Frames must be longer than the viewfinder's 1/5 s
 *   (those go through the burst taken after the press; shorter ones would come from the viewfinder's ring, all from
 *   the last moment): a scene too bright for 1/4 s at ISO 50 is [NightShot.tooBright] (dusk, night or an ND filter).
 *   SMOOTH keeps at least 4 frames in the length, LIGHT TRAILS at least 3; frames up to 4 s.
 */
object NightPlanner {
    /** Frame shutters offered (seconds). */
    val SHUTTERS = listOf(0.25, 0.5, 1.0, 2.0, 3.0, 4.0, 6.0, 8.0, 10.0, 13.0, 15.0, 20.0, 25.0, 30.0)
    /** ISO steps (1/3 stop). */
    val ISOS = listOf(50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200)
    /** TIME choices (seconds); 0 = Auto. */
    val TIMES = listOf(0, 30, 60, 120, 240, 360)
    /** Motion LENGTH choices (seconds), per plan (Dec 10 mockup). */
    val SMOOTH_LENGTHS = listOf(1, 2, 5, 10, 30)
    val TRAILS_LENGTHS = listOf(5, 10, 20, 30, 60)
    const val SMOOTH_DEFAULT_S = 5
    const val TRAILS_DEFAULT_S = 20
    /** Motion frame shutters (seconds): longer than the viewfinder's 1/5 s, up to 4 s. */
    val MOTION_SHUTTERS = listOf(0.25, 1.0 / 3.0, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.0, 4.0)
    const val MOTION_ISO_MIN = 50
    const val MOTION_ISO_MAX = 3200  // a short Smooth in the dark needs it (1 s = four 1/4 s frames)

    /**
     * STAR TRAILS TIME (Dec 17): 10 / 20 / 30 min / 1 h, or 0 = until stopped (■ or the 45 °C stop). The user's 20 min
     * test on a cold night (Dec 17): the phone cooled from 13 to 11 °C, so heat doesn't cut these short in winter.
     */
    val STAR_TRAILS_TIMES = listOf(600, 1200, 1800, 3600, 0)
    const val STAR_TRAILS_DEFAULT_S = 1200
    /** STAR TRAILS frames: 10 s (stars move ~2 px a frame on the 1x: round dots in a continuous line). */
    const val STAR_TRAILS_FRAME_S = 10.0
    /** ISO 800 with DCG (the user's moonlit test: sky at 1.5% of clip); the probe lowers it for a bright sky. */
    const val STAR_TRAILS_ISO = 800
    const val STAR_TRAILS_ISO_MIN = 50
    /**
     * STAR TRAILS' ISO comes down until the sky is at 1.5% of clip (Dec 26, from Paulo Gonçalves' Rawr 17U: under a full
     * moon 4.1% was very light from the first frame, 1.3% right). The frame gets shorter only past the probe's target.
     */
    const val STAR_TRAILS_ISO_TARGET = 0.015
    /**
     * The 3x in the sky (Dec 18, user): 75 mm f/1.8 on a 1/2.51" IMX858, no DCG. Its lens opening (~12.4 mm / 1.8 =
     * 6.9 mm) takes in more of each star than the 1x's (8.7 / 1.63 = 5.3 mm), but each binned 1.4 µm pixel gets ~2.7
     * stops less sky, without DCG's headroom: STAR TRAILS goes a stop up (1600). Astro keeps its 8 s ISO 3200 (NPF on
     * the 3x: ~8.5 s). Stars cross the frame ~3.3x faster (10 s frames: ~6.5 px a frame).
     */
    const val STAR_TRAILS_TELE_ISO = 1600

    /** The sky plans' lenses (Dec 18): the 1x and the 3x (a lens named 2.5x … 4x). */
    fun isSkyTele(lensId: String?): Boolean =
        lensId != null && (com.rawr.camera.settings.model.ZoomChain.factorOf(lensId)?.let { it in 2.5f..4f } == true)

    /** The TIME / LENGTH choices for a plan (seconds; Night's 0 = Auto). */
    fun times(plan: NightPlan): List<Int> = when (plan) {
        NightPlan.Astro -> TIMES
        NightPlan.StarTrails -> STAR_TRAILS_TIMES
        NightPlan.Smooth -> SMOOTH_LENGTHS
        NightPlan.Trails -> TRAILS_LENGTHS
    }
    fun defaultTime(plan: NightPlan): Int = when (plan) {
        NightPlan.Astro -> 0
        NightPlan.StarTrails -> STAR_TRAILS_DEFAULT_S
        NightPlan.Smooth -> SMOOTH_DEFAULT_S
        NightPlan.Trails -> TRAILS_DEFAULT_S
    }
    const val ASTRO_AUTO_TIME_S = 240
    const val MIN_FRAMES = 4
    /** Native burst limit (capture journal). */
    const val MAX_FRAMES = 30

    /** The viewfinder's frame time (30 fps): short frames come one per this at the fastest. */
    const val VIEWFINDER_FRAME_S = 1.0 / 30.0

    /** Short frames are the viewfinder's own (NativeCaptureScreenController.NIGHT_VIEWFINDER_MAX_S). */
    const val VIEWFINDER_MAX_S = 0.2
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
    /** Dec 10: Astro refuses a scene whose key would sit over half of clip even at its shortest frame. */
    const val ASTRO_TOO_BRIGHT = 0.5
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
        /** The lens the run takes (sky plans: the 1x or the 3x). */
        lensId: String? = null,
    ): NightShot {
        val exposure = meteredShutterS * meteredIso  // shutter x ISO the scene needs
        return when (asked) {
            NightPlan.Astro -> {
                val shutter = SHUTTERS.last { it <= ASTRO_FRAME_S }
                val iso = ASTRO_ISO
                val time = if (timeS > 0) timeS else ASTRO_AUTO_TIME_S
                NightShot(asked, shutter, iso, (time / shutter).roundToInt().coerceIn(MIN_FRAMES, MAX_FRAMES))
            }
            // frames = 0: until stopped (the run counts them).
            NightPlan.StarTrails -> NightShot(asked, STAR_TRAILS_FRAME_S,
                if (isSkyTele(lensId)) STAR_TRAILS_TELE_ISO else STAR_TRAILS_ISO,
                if (timeS > 0) (timeS / STAR_TRAILS_FRAME_S).roundToInt() else 0)
            NightPlan.Smooth, NightPlan.Trails -> {
                val length = (if (timeS > 0) timeS else defaultTime(asked)).toDouble()
                val minFrames = if (asked == NightPlan.Smooth) 4 else 3
                val longest = exposure / MOTION_ISO_MIN  // the frame at the lowest ISO
                if (longest < MOTION_SHUTTERS.first()) {
                    // Dec 12 (user): daylight Smooth motion stacks short frames from the viewfinder's stream, as stock
                    // does, at the scene's own exposure (ISO 50, the shutter as long as the light allows up to 1/5 s).
                    // At 30 fps and 30 frames that covers about a second whatever the LENGTH; tiny gaps between frames
                    // can step very fast motion. Light trails need the dark: still too bright.
                    if (asked == NightPlan.Trails) return NightShot(asked, MOTION_SHUTTERS.first(), MOTION_ISO_MIN, 0, tooBright = true)
                    val shutter = minOf(longest, VIEWFINDER_MAX_S)
                    val iso = nearestIso(exposure / shutter, MOTION_ISO_MIN, MOTION_ISO_MAX)
                    val frames = (length / maxOf(shutter, VIEWFINDER_FRAME_S)).roundToInt().coerceIn(minFrames, MAX_FRAMES)
                    return NightShot(asked, shutter, iso, frames)
                }
                val cap = minOf(longest, length / minFrames, MOTION_SHUTTERS.last())
                val shutter = MOTION_SHUTTERS.lastOrNull { it <= cap + 1e-9 } ?: MOTION_SHUTTERS.first()
                val iso = nearestIso(exposure / shutter, MOTION_ISO_MIN, MOTION_ISO_MAX)
                NightShot(asked, shutter, iso, (length / shutter).roundToInt().coerceIn(2, MAX_FRAMES))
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
        if (shot.plan == NightPlan.StarTrails) return trailsForProbe(shot, probeShutterS, probeIso, probeKeyRelEv, target)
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
        val level = predicted * (shutter * iso) / (shot.frameShutterS * shot.iso)
        // Dec 10: even the shortest Astro frame lands the scene's key over ASTRO_TOO_BRIGHT of clip (a lit room: the
        // wall test clipped 12 M of 12.6 M pixels at 0.25 s ISO 800): no run, "Too bright" like Motion.
        val out = NightShot(NightPlan.Astro, shutter, iso, frames, tooBright = level > ASTRO_TOO_BRIGHT)
        return out to level
    }

    /**
     * STAR TRAILS after the probe (Dec 17): the frame stays 10 s (the trail's look); a bright sky (moon, twilight,
     * glow) brings the ISO down, to [STAR_TRAILS_ISO_MIN], then the frame. Too bright when even that is over half of clip.
     */
    fun trailsForProbe(
        shot: NightShot,
        probeShutterS: Double,
        probeIso: Double,
        probeKeyRelEv: Double,
        target: Double = ASTRO_SKY_TARGET,
    ): Pair<NightShot, Double> {
        if (probeShutterS <= 0.0 || probeIso <= 0.0 || !probeKeyRelEv.isFinite()) return shot to Double.NaN
        val predicted = Math.pow(2.0, probeKeyRelEv) * shot.frameShutterS * shot.iso / (probeShutterS * probeIso)
        val isoTarget = minOf(target, STAR_TRAILS_ISO_TARGET)
        if (predicted <= isoTarget) return shot to predicted
        val want = shot.frameShutterS * shot.iso * target / predicted
        val iso = ISOS.filter { it in STAR_TRAILS_ISO_MIN..shot.iso }
            .lastOrNull { want * (isoTarget / target) / it >= shot.frameShutterS } ?: STAR_TRAILS_ISO_MIN
        val shutter = if (want / iso >= shot.frameShutterS) shot.frameShutterS
            else SHUTTERS.lastOrNull { it <= want / iso } ?: SHUTTERS.first()
        // The same TIME: the frame count follows the frame.
        val time = shot.frames * shot.frameShutterS
        val frames = if (shot.frames > 0) (time / shutter).roundToInt().coerceAtLeast(1) else 0
        val level = predicted * (shutter * iso) / (shot.frameShutterS * shot.iso)
        return NightShot(NightPlan.StarTrails, shutter, iso, frames, tooBright = level > ASTRO_TOO_BRIGHT) to level
    }

    private fun nearestIso(want: Double, min: Int, max: Int): Int =
        ISOS.filter { it in min..max }.minBy { abs(ln(it / want.coerceAtLeast(1.0))) }

    /** "15\"", "1/4", "2\"" as on the readout row. */
    fun shutterLabel(s: Double): String = when {
        s >= 1.0 -> "${if (s % 1.0 == 0.0) s.toInt().toString() else s.toString()}\""
        // Dec 10 (Motion's 0.6 / 0.8 s): a fraction only when it is one ("1/3"), else tenths ("0.6\"").
        kotlin.math.abs(1.0 / s - (1.0 / s).roundToInt()) < 0.05 -> "1/${(1.0 / s).roundToInt()}"
        else -> "${"%.1f".format(java.util.Locale.ROOT, s)}\""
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
    fun shotLabel(shot: NightShot): String =
        if (shot.frames <= 0) "∞ × ${shutterLabel(shot.frameShutterS)}" else "${shot.frames} × ${shutterLabel(shot.frameShutterS)}"

    /** "4:00" */
    fun durationLabel(s: Double): String {
        if (s < 10.0) return "%.1f s".format(java.util.Locale.ROOT, s)
        val t = s.roundToInt()
        return "${t / 60}:${(t % 60).toString().padStart(2, '0')}"
    }
}
