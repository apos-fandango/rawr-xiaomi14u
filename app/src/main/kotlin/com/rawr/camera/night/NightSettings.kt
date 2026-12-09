package com.rawr.camera.night

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * X14U Night mode settings (Dec 4, kept across launches): the plan (Auto / Low light / Astro) and the TIME (Auto or
 * 30 s - 6 min). The two buttons right of and left of the shutter cycle them, like Burst's FPS / PRE.
 */
object NightSettings {
    private var prefs: SharedPreferences? = null
    private val planFlow = MutableStateFlow(NightPlan.Auto)
    private val timeFlow = MutableStateFlow(0)
    val plan: StateFlow<NightPlan> = planFlow.asStateFlow()
    /** Seconds; 0 = Auto (Astro 4 min, Low light 8 frames). */
    val timeS: StateFlow<Int> = timeFlow.asStateFlow()

    /**
     * Astro's infinity in dioptres, per lens (Dec 8–9). The 1x's 0 D is not sharp at infinity on the user's X14U: tap
     * AF on lights a few km away locked at 0.47 D and gave pinpoint lights where 0 D gave soft discs. That default is
     * for the X14U's 1x only (Build.DEVICE "aurora"); any other phone or lens starts at 0 D until it learns its own:
     * AF on a far light or star from the loupe (let go of its box) stores the result for that lens.
     */
    const val ASTRO_INFINITY_X14U_1X_D = 0.47f
    /** An AF result counts as "far" (stored as infinity) under this. */
    const val ASTRO_INFINITY_MAX_D = 1.5f

    private fun defaultInfinity(lensId: String): Float =
        if (android.os.Build.DEVICE == "aurora" && lensId == "1x") ASTRO_INFINITY_X14U_1X_D else 0f

    private fun key(lensId: String) = "astro_inf_d_$lensId"

    /** The stored (or default) infinity for this lens. */
    fun astroInfinityD(lensId: String): Float =
        prefs?.getFloat(key(lensId), Float.NaN)?.takeIf { it.isFinite() && it >= 0f && it < ASTRO_INFINITY_MAX_D }
            ?: defaultInfinity(lensId)

    fun learnAstroInfinity(lensId: String, diopters: Float) {
        if (!diopters.isFinite() || diopters < 0f || diopters >= ASTRO_INFINITY_MAX_D) return
        prefs?.edit()?.putFloat(key(lensId), diopters)?.apply()
    }

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_night", Context.MODE_PRIVATE)
        prefs = p
        planFlow.value = p.getString("plan", null)?.let { n -> NightPlan.entries.firstOrNull { it.name == n } } ?: NightPlan.Auto
        timeFlow.value = p.getInt("time", 0).takeIf { it in NightPlanner.TIMES } ?: 0
    }

    fun cyclePlan() {
        val next = NightPlan.entries[(planFlow.value.ordinal + 1) % NightPlan.entries.size]
        planFlow.value = next
        prefs?.edit()?.putString("plan", next.name)?.apply()
    }

    fun cycleTime() {
        val t = NightPlanner.TIMES
        val next = t[(t.indexOf(timeFlow.value).coerceAtLeast(0) + 1) % t.size]
        timeFlow.value = next
        prefs?.edit()?.putInt("time", next)?.apply()
    }

    /** "AUTO", "30 S", "4 MIN" as on the TIME button. */
    fun timeLabel(s: Int): String = when {
        s <= 0 -> "AUTO"
        s < 60 -> "$s S"
        s % 60 == 0 -> "${s / 60} MIN"
        else -> "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }
}

/**
 * X14U Night: the run in progress (Dec 4). The controller arms it at the press with the planned shot; the still
 * capture takes [takeShot] once (a merge of that many frames, merge on whatever the setting) and calls [acquired]
 * when the frames are in, and the controller then puts the exposure back.
 */
object NightRun {
    data class Run(val shot: NightShot, val startedAtMs: Long, val acquired: Boolean = false,
                   /** Stop pressed: the frames in are merged. */
                   val stopping: Boolean = false,
                   /** Keep the Night exposure this long after [acquired] (a single-frame fallback still to take). */
                   val holdMs: Long = 0L)

    private val runFlow = MutableStateFlow<Run?>(null)
    val run: StateFlow<Run?> = runFlow.asStateFlow()
    @Volatile private var pendingShot: NightShot? = null

    fun arm(shot: NightShot, nowMs: Long) {
        pendingShot = shot
        runFlow.value = Run(shot, nowMs)
    }

    /** Astro's probe changed the plan before the capture (Dec 9): the run shows and takes the new shot. */
    fun replan(shot: NightShot) {
        if (pendingShot == null) return
        pendingShot = shot
        runFlow.value = runFlow.value?.copy(shot = shot)
    }

    /** The planned shot for the next still, once; null when no Night run is armed. */
    fun takeShot(): NightShot? = pendingShot.also { pendingShot = null }

    /** The frames are in; [single]: none came, so the press falls back to one frame at the Night exposure. */
    fun acquired(single: Boolean = false) {
        runFlow.value = runFlow.value?.let { r ->
            r.copy(acquired = true, holdMs = if (single) (r.shot.frameShutterS * 1000).toLong() + 2_000L else 0L)
        }
    }

    fun stopping() {
        runFlow.value = runFlow.value?.copy(stopping = true)
    }

    /** Stopped before two frames were in (Dec 7): the shot was cancelled, no photo and no "failed" mark. Read once. */
    @Volatile private var cancelledShot = false
    fun cancelled() { cancelledShot = true }
    fun takeCancelled(): Boolean = cancelledShot.also { cancelledShot = false }

    fun clear() {
        pendingShot = null
        runFlow.value = null
    }
}

/**
 * X14U Night (Dec 4): the gyro as the Night screen last read it: [steady] (the STEADY tag, or "TRIPOD NEEDED") and
 * [shakeRadS] (smoothed rotation rate, logged with the plan).
 */
object NightMotion {
    data class Reading(val steady: Boolean = false, val shakeRadS: Double? = null)

    private val flow = MutableStateFlow(Reading())
    val reading: StateFlow<Reading> = flow.asStateFlow()
    fun update(r: Reading) { flow.value = r }
}
