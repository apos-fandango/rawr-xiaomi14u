package com.rawr.camera.burst

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * X14U exposure bracketing in Burst (Dec 13; idea from Oleg Seknin: expo bracketing burst with lower and upper
 * limits). On, the Burst shutter takes one set per tap. ISO stays at the metered value and the shutter changes, so
 * every frame has the same noise. Kept across launches.
 *
 * Dec 13 (user, after the first test: "in my camera you select frames and EV steps between frames"): the set is
 * [Values.frames] photos [Values.stepThirds] apart, centred on the meter. Sliding the whole set along the ruler
 * ([Values.low]) is an extra; left alone it changes nothing. (The first build set a lower and an upper limit
 * and the step followed from them.)
 *
 * All EV values are in thirds of a stop. The set stays within ±[MAX_THIRDS] (±4 EV).
 */
object BracketSettings {
    /**
     * Dec 13 (Oleg Seknin, after the end preview): a set can be trimmed or extended on either side from the ruler, so
     * it is [frames] photos [stepThirds] apart from [low] (thirds from the meter); [low] null = centred on the meter
     * (follows Frames / Step). Frames 2..[MAX_FRAMES]; the chips (3 · 5 · 7 · 9) re-centre the set where it is.
     */
    data class Values(
        val enabled: Boolean = false,
        val frames: Int = 5,
        val stepThirds: Int = 3,
        val low: Int? = null,
        /** Dec 13 (user: handheld sets with OIS on came out fine): Tripod = OIS off and a settle; Handheld = OIS as set. */
        val tripod: Boolean = true
    ) {
        val spanThirds: Int get() = stepThirds * (frames - 1)
        val lowThirds: Int get() = low ?: -(spanThirds / 2)
        val highThirds: Int get() = lowThirds + spanThirds
        /** Twice the set's middle (it can fall on a sixth); 0 = centred on the meter. */
        val midTwiceThirds: Int get() = 2 * lowThirds + spanThirds
        val centred: Boolean get() = low == null || low == -(spanThirds / 2)

        /** Each frame's offset from the meter in EV, darkest first. */
        fun evs(): List<Double> = List(frames) { (lowThirds + it * stepThirds) / 3.0 }

        /** The set moved by [thirds], kept on the ruler. */
        fun slid(thirds: Int): Values = copy(low = (lowThirds + thirds).coerceIn(-MAX_THIRDS, MAX_THIRDS - spanThirds))

        /** [frames] / [step] around the set's present middle (centred stays centred). */
        fun regrouped(frames: Int, step: Int): Values {
            val span = step * (frames - 1)
            if (low == null || centred) return copy(frames = frames, stepThirds = step, low = null)
            return copy(frames = frames, stepThirds = step, low = Math.floorDiv(midTwiceThirds - span, 2))
        }
    }

    val FRAMES = listOf(3, 5, 7, 9)
    const val MIN_FRAMES = 2
    const val MAX_FRAMES = 9
    /** ⅓, ⅔, 1, 1⅓, 2, 3 EV. */
    val STEPS = listOf(1, 2, 3, 4, 6, 9)
    const val MAX_THIRDS = 12

    /** Whether [frames] at [stepThirds] fits on the ruler (−4..+4 EV). */
    fun fits(frames: Int, stepThirds: Int): Boolean = stepThirds * (frames - 1) <= 2 * MAX_THIRDS

    private var prefs: SharedPreferences? = null
    private val flow = MutableStateFlow(Values())
    val values: StateFlow<Values> = flow.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_bracket", Context.MODE_PRIVATE)
        prefs = p
        val frames = p.getInt("frames", 5)
        val step = p.getInt("stepThirds", 3)
        // Before trim / extend a set was its centre ("centerThirds"); "low" of the first build is left behind.
        val low = when {
            p.contains("lowThirds") -> p.getInt("lowThirds", 0).takeIf { !p.getBoolean("lowCentred", false) }
            p.getInt("centerThirds", 0) != 0 -> p.getInt("centerThirds", 0) - step * (frames - 1) / 2
            else -> null
        }
        flow.value = normalize(Values(
            enabled = p.getBoolean("enabled", false),
            frames = frames,
            stepThirds = step,
            low = low,
            tripod = p.getBoolean("tripod", true)
        ))
    }

    /** Frames 2..9, step from the list; a step too wide for the frames comes down; the set kept on the ruler. */
    private fun normalize(v: Values): Values {
        val frames = v.frames.coerceIn(MIN_FRAMES, MAX_FRAMES)
        var step = v.stepThirds.takeIf { it in STEPS } ?: 3
        if (!fits(frames, step)) step = STEPS.last { fits(frames, it) }
        val span = step * (frames - 1)
        val low = v.low?.coerceIn(-MAX_THIRDS, MAX_THIRDS - span)?.takeIf { it != -(span / 2) }
        return v.copy(frames = frames, stepThirds = step, low = low)
    }

    fun update(next: Values) {
        val v = normalize(next)
        flow.value = v
        prefs?.edit()
            ?.putBoolean("enabled", v.enabled)
            ?.putInt("frames", v.frames)
            ?.putInt("stepThirds", v.stepThirds)
            ?.putInt("lowThirds", v.lowThirds)
            ?.putBoolean("lowCentred", v.low == null)
            ?.remove("centerThirds")
            ?.putBoolean("tripod", v.tripod)
            ?.apply()
    }

    fun setEnabled(on: Boolean) {
        update(values.value.copy(enabled = on))
        // Bracketing and the timed burst both take over the Burst shutter: one at a time.
        if (on && TimedBurstSettings.values.value.enabled)
            TimedBurstSettings.update(TimedBurstSettings.values.value.copy(enabled = false))
    }

    /** "−2", "+1⅓", "0" for a value in thirds. */
    fun evLabel(thirds: Int): String =
        if (thirds == 0) "0" else (if (thirds < 0) "−" else "+") + magnitude(kotlin.math.abs(thirds))

    /** "⅓", "1", "1⅓" for a step in thirds (no sign). */
    fun stepLabel(thirds: Int): String = magnitude(thirds)

    private fun magnitude(a: Int): String {
        val whole = a / 3
        val frac = when (a % 3) { 1 -> "⅓"; 2 -> "⅔"; else -> "" }
        return when {
            whole == 0 && frac.isEmpty() -> "0"
            whole == 0 -> frac
            else -> "$whole$frac"
        }
    }

    /** The shutter for an offset of [ev] from [meteredNs]. */
    fun shutterNs(meteredNs: Long, ev: Double): Long = (meteredNs * Math.pow(2.0, ev)).toLong().coerceAtLeast(1L)
}
