package com.rawr.camera.burst

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * X14U exposure bracketing in Burst (Dec 13; idea from a friend of the user: expo bracketing burst with lower and upper
 * limits). On, the Burst shutter takes one set per tap: [Values.frames] photos spread evenly between the lower and
 * upper limit around the metered exposure (the limits follow the meter, user's choice). ISO stays at the metered
 * value and the shutter changes, so every frame has the same noise. Kept across launches (the last used limits).
 *
 * Limits are in thirds of a stop (-9..+9 = -3..+3 EV).
 */
object BracketSettings {
    data class Values(
        val enabled: Boolean = false,
        val frames: Int = 5,
        val lowThirds: Int = -6,
        val highThirds: Int = 6
    ) {
        val lowEv: Double get() = lowThirds / 3.0
        val highEv: Double get() = highThirds / 3.0

        /** Each frame's offset from the meter, darkest first, spread evenly between the limits. */
        fun evs(): List<Double> {
            if (frames <= 1 || highThirds == lowThirds) return List(frames.coerceAtLeast(1)) { lowEv }
            val step = (highEv - lowEv) / (frames - 1)
            return List(frames) { lowEv + it * step }
        }

        val stepEv: Double get() = if (frames > 1) (highEv - lowEv) / (frames - 1) else 0.0
    }

    val FRAMES = listOf(3, 5, 7, 9)
    const val MIN_THIRDS = -9
    const val MAX_THIRDS = 9

    private var prefs: SharedPreferences? = null
    private val flow = MutableStateFlow(Values())
    val values: StateFlow<Values> = flow.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_bracket", Context.MODE_PRIVATE)
        prefs = p
        val low = p.getInt("low", -6).coerceIn(MIN_THIRDS, MAX_THIRDS)
        val high = p.getInt("high", 6).coerceIn(MIN_THIRDS, MAX_THIRDS)
        flow.value = Values(
            enabled = p.getBoolean("enabled", false),
            frames = p.getInt("frames", 5).takeIf { it in FRAMES } ?: 5,
            lowThirds = minOf(low, high),
            highThirds = maxOf(low, high)
        )
    }

    fun update(next: Values) {
        val v = next.copy(
            frames = next.frames.takeIf { it in FRAMES } ?: 5,
            lowThirds = next.lowThirds.coerceIn(MIN_THIRDS, MAX_THIRDS),
            highThirds = next.highThirds.coerceIn(MIN_THIRDS, MAX_THIRDS)
        ).let { if (it.lowThirds > it.highThirds) it.copy(lowThirds = it.highThirds) else it }
        flow.value = v
        prefs?.edit()
            ?.putBoolean("enabled", v.enabled)
            ?.putInt("frames", v.frames)
            ?.putInt("low", v.lowThirds)
            ?.putInt("high", v.highThirds)
            ?.apply()
    }

    fun setEnabled(on: Boolean) {
        update(values.value.copy(enabled = on))
        // Bracketing and the timed burst both take over the Burst shutter: one at a time.
        if (on && TimedBurstSettings.values.value.enabled)
            TimedBurstSettings.update(TimedBurstSettings.values.value.copy(enabled = false))
    }

    /** "-2", "+1⅓", "0" for a value in thirds. */
    fun evLabel(thirds: Int): String {
        if (thirds == 0) return "0"
        val sign = if (thirds < 0) "−" else "+"
        val a = kotlin.math.abs(thirds)
        val whole = a / 3
        val frac = when (a % 3) { 1 -> "⅓"; 2 -> "⅔"; else -> "" }
        return sign + (if (whole > 0) "$whole" else "") + frac.ifEmpty { if (whole == 0) "0" else "" }
    }

    /** One decimal ("1.0", "0.7") for the step. */
    fun stepLabel(ev: Double): String = "%.1f".format(java.util.Locale.US, (ev * 10).roundToInt() / 10.0)

    /** The shutter for an offset of [ev] from [meteredNs]. */
    fun shutterNs(meteredNs: Long, ev: Double): Long = (meteredNs * Math.pow(2.0, ev)).toLong().coerceAtLeast(1L)
}
