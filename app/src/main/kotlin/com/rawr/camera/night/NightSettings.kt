package com.rawr.camera.night

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * X14U Night and Motion settings (Dec 4 Night; Dec 10 Motion), kept across launches: which of the two modes is on
 * (both run on the Night machinery), each mode's plan (Night: ASTRO; Motion: SMOOTH / LIGHT TRAILS) and each plan's
 * TIME (Night: Auto or 30 s - 6 min) or LENGTH (Motion). The two buttons right of the shutter cycle them, like Burst's
 * FPS / PRE. [plan] and [timeS] are the current mode's.
 */
object NightSettings {
    private var prefs: SharedPreferences? = null
    private val familyFlow = MutableStateFlow(NightFamily.Sky)
    private val planFlow = MutableStateFlow(NightPlan.Astro)
    private val timeFlow = MutableStateFlow(0)
    /** Night (the sky) or Motion (long exposure). Also Compose state ([familyNow]) for the mode strip. */
    val family: StateFlow<NightFamily> = familyFlow.asStateFlow()
    var familyNow by androidx.compose.runtime.mutableStateOf(NightFamily.Sky)
        private set
    val plan: StateFlow<NightPlan> = planFlow.asStateFlow()
    /** Seconds; Night: 0 = Auto (Astro 4 min); Motion: the LENGTH. */
    val timeS: StateFlow<Int> = timeFlow.asStateFlow()

    private fun storedPlan(family: NightFamily): NightPlan {
        val key = if (family == NightFamily.Sky) "plan" else "motion_plan"
        val options = NightPlan.of(family)
        return prefs?.getString(key, null)?.let { n -> options.firstOrNull { it.name == n } } ?: options.first()
    }

    private fun storedTime(plan: NightPlan): Int {
        val key = if (plan == NightPlan.Astro) "time" else "time_${plan.name}"
        return prefs?.getInt(key, NightPlanner.defaultTime(plan))?.takeIf { it in NightPlanner.times(plan) }
            ?: NightPlanner.defaultTime(plan)
    }

    private fun load() {
        val plan = storedPlan(familyFlow.value)
        planFlow.value = plan
        timeFlow.value = storedTime(plan)
    }

    /** The mode strip picked Night (Sky) or Motion. */
    fun setFamily(family: NightFamily) {
        familyFlow.value = family
        familyNow = family
        prefs?.edit()?.putString("family", family.name)?.apply()
        load()
    }

    /**
     * Night's sky focus in dioptres, per lens (Dec 18, user: start at the focus last set in Night on that lens). The X14U
     * 1x's scale is offset: true infinity reads ~1.6–1.7 m (0.6 D): sharpest at 1.6 m by day (level and 45° up), stars
     * ~25% narrower at 1.68 m than at 22 m on Dec 17. So the first time it is 1.6 m on the X14U's 1x (Build.DEVICE
     * "aurora"), 0 D elsewhere. Replaces the AF-learned infinity (Dec 8: 0.47 D; AF hunted on faint stars).
     */
    const val NIGHT_FOCUS_X14U_1X_D = 0.625f
    /** The Night sky ruler's range (Dec 18, user): about 1 m … 5 m on the X14U's scale. */
    const val NIGHT_FOCUS_NEAR_D = 1.0f
    const val NIGHT_FOCUS_FAR_D = 0.2f

    /** The ruler's ends (near, far) in dioptres: 1 m … 5 m on the X14U's 1x; 2 m … ∞ elsewhere (a true scale). */
    fun nightFocusRange(lensId: String): Pair<Float, Float> =
        if (android.os.Build.DEVICE == "aurora" && lensId == "1x") NIGHT_FOCUS_NEAR_D to NIGHT_FOCUS_FAR_D else .5f to 0f

    fun defaultNightFocus(lensId: String): Float =
        if (android.os.Build.DEVICE == "aurora" && lensId == "1x") NIGHT_FOCUS_X14U_1X_D else 0f

    private fun focusKey(lensId: String) = "night_focus_d_$lensId"

    /** Where Night's sky plans start on this lens: the last focus set there, else the default. */
    fun nightFocusD(lensId: String): Float =
        prefs?.getFloat(focusKey(lensId), Float.NaN)?.takeIf { it.isFinite() && it >= 0f && it <= 2f }
            ?: defaultNightFocus(lensId)

    fun setNightFocusD(lensId: String, diopters: Float) {
        if (!diopters.isFinite() || diopters < 0f || diopters > 2f) return
        prefs?.edit()?.putFloat(focusKey(lensId), diopters)?.apply()
    }

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_night", Context.MODE_PRIVATE)
        prefs = p
        trailsVideo = p.getBoolean("trails_video", false)
        focusViewMs = p.getInt("focus_view_ms", FOCUS_VIEW_DEFAULT_MS).takeIf { it in FOCUS_VIEW_MS } ?: FOCUS_VIEW_DEFAULT_MS
        starView = p.getString("star_view", null)?.let { n -> StarView.entries.firstOrNull { it.name == n } } ?: StarView.Auto
        milkyWay = p.getString("milky_way", null)?.let { n -> MilkyWay.entries.firstOrNull { it.name == n } } ?: MilkyWay.Medium
        // Dec 11: Motion hidden in releases (X14uModeOrder.motionEnabled): a saved Motion opens Night instead.
        val family = p.getString("family", null)?.let { n -> NightFamily.entries.firstOrNull { it.name == n } }
            ?.takeIf { it != NightFamily.Motion || com.rawr.camera.ui.X14uModeOrder.motionEnabled } ?: NightFamily.Sky
        familyFlow.value = family
        familyNow = family
        load()
    }

    /** STAR TRAILS (Dec 17, user): save the build-up as a short video beside the photo ("+ build-up video" chip). */
    var trailsVideo by androidx.compose.runtime.mutableStateOf(false)
        private set
    fun chooseTrailsVideo(on: Boolean) {
        trailsVideo = on
        prefs?.edit()?.putBoolean("trails_video", on)?.apply()
    }

    /**
     * Night sky focusing (Dec 18, user): the viewfinder's frame time while the loupe is open (the exposure row's VF).
     * Faster frames move smoothly but show fewer faint stars; star peaking sums the frames since the lens last moved.
     */
    val FOCUS_VIEW_MS = listOf(100, 200, 500, 1000)
    const val FOCUS_VIEW_DEFAULT_MS = 200
    var focusViewMs by androidx.compose.runtime.mutableIntStateOf(FOCUS_VIEW_DEFAULT_MS)
        private set
    fun chooseFocusViewMs(ms: Int) {
        if (ms !in FOCUS_VIEW_MS) return
        focusViewMs = ms
        prefs?.edit()?.putInt("focus_view_ms", ms)?.apply()
    }
    /** Night sky plans (Dec 18, user): the lens last used for them (the 1x or the 3x); null: the 1x. */
    fun skyLens(): String? = prefs?.getString("sky_lens", null)
    fun setSkyLens(lensId: String) {
        if (prefs?.getString("sky_lens", null) != lensId) prefs?.edit()?.putString("sky_lens", lensId)?.apply()
    }

    /**
     * Astro's viewfinder (Dec 23, user; as Google Camera's Astro toggle): AUTO shows the star view (the plan's
     * exposure) only while the scene is dark enough for the night sky, a normal view otherwise; ON always the star
     * view; OFF always the normal view. It decides the view only: the shot is the plan's either way.
     */
    enum class StarView(val label: String) { Auto("AUTO"), On("ON"), Off("OFF") }
    var starView by androidx.compose.runtime.mutableStateOf(StarView.Auto)
        private set
    fun chooseStarView(v: StarView) {
        starView = v
        prefs?.edit()?.putString("star_view", v.name)?.apply()
    }

    /**
     * Stars' MILKY WAY (Dec 30, user): how bright its band comes out of the even sky in the JPEG. [strength]: its
     * brightest part, in times the sky's level (native/astro_stack Look.h, milkyWayLift).
     */
    enum class MilkyWay(val label: String, val strength: Float) {
        Off("OFF", 0f), Gentle("GENTLE", 4f), Medium("MEDIUM", 8f), Strong("STRONG", 13f)
    }
    var milkyWay by androidx.compose.runtime.mutableStateOf(MilkyWay.Medium)
        private set
    fun chooseMilkyWay(v: MilkyWay) {
        milkyWay = v
        prefs?.edit()?.putString("milky_way", v.name)?.apply()
    }

    fun focusViewLabel(ms: Int): String = if (ms >= 1000) "${ms / 1000} s" else "1/${1000 / ms}"

    /** Dec 12: a plan picked on its card (Night / Long exposure strips). */
    fun selectPlan(next: NightPlan) {
        if (next.family != familyFlow.value) return
        planFlow.value = next
        timeFlow.value = storedTime(next)
        prefs?.edit()?.putString(if (familyFlow.value == NightFamily.Sky) "plan" else "motion_plan", next.name)?.apply()
    }

    fun cyclePlan() {
        val options = NightPlan.of(familyFlow.value)
        val next = options[(options.indexOf(planFlow.value).coerceAtLeast(0) + 1) % options.size]
        planFlow.value = next
        timeFlow.value = storedTime(next)
        prefs?.edit()?.putString(if (familyFlow.value == NightFamily.Sky) "plan" else "motion_plan", next.name)?.apply()
    }

    fun cycleTime() {
        val plan = planFlow.value
        val t = NightPlanner.times(plan)
        val next = t[(t.indexOf(timeFlow.value).coerceAtLeast(0) + 1) % t.size]
        timeFlow.value = next
        prefs?.edit()?.putInt(if (plan == NightPlan.Astro) "time" else "time_${plan.name}", next)?.apply()
    }

    /** Dec 12 (user): a choice from the time row above the shutter. */
    fun setTime(s: Int) {
        val plan = planFlow.value
        if (s !in NightPlanner.times(plan)) return
        timeFlow.value = s
        prefs?.edit()?.putInt(if (plan == NightPlan.Astro) "time" else "time_${plan.name}", s)?.apply()
    }

    /** "Auto", "30 s", "4 min": the time row's chips (STAR TRAILS' 0: "Until stop"). */
    fun timeChip(s: Int): String = when {
        s <= 0 && planFlow.value == NightPlan.StarTrails -> "Until stop"
        s <= 0 -> "Auto"
        s >= 3600 && s % 3600 == 0 -> "${s / 3600} h"
        s < 60 -> "$s s"
        s % 60 == 0 -> "${s / 60} min"
        else -> "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** "AUTO", "30 S", "4 MIN" as on the TIME button. */
    fun timeLabel(s: Int): String = when {
        s <= 0 && planFlow.value == NightPlan.StarTrails -> "∞"
        s <= 0 -> "AUTO"
        s >= 3600 && s % 3600 == 0 -> "${s / 3600} H"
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
    /**
     * Daylight guard (Dec 23, user: a sky plan's viewfinder in daylight is white and blinding): true while the scene is
     * too bright for the night sky and the viewfinder runs on auto instead of the plan's exposure.
     */
    private val daylightFlow = MutableStateFlow(false)
    val daylightView: StateFlow<Boolean> = daylightFlow.asStateFlow()
    fun setDaylightView(on: Boolean) { daylightFlow.value = on }
    /** Astro (Dec 23, user): peaking stays off on its manual focus until ★ F opens the loupe. */
    @Volatile var hidePeaking = false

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
        trailsFlow.value = null
        trailsFrames = false
    }

    /**
     * STAR TRAILS (Dec 17): the live build-up after each frame (an ARGB image the size of the screen or less), the
     * frames in and the time since the first. Null outside a STAR TRAILS run.
     */
    data class Trails(val frames: Int, val elapsedMs: Long, val width: Int = 0, val height: Int = 0,
                      val argb: IntArray? = null, val version: Int = 0, val finishing: Boolean = false,
                      val stopReason: String? = null) {
        override fun equals(other: Any?) = other is Trails && other.version == version && other.frames == frames &&
            other.elapsedMs == elapsedMs && other.finishing == finishing && other.stopReason == stopReason
        override fun hashCode() = version * 31 + frames
    }
    private val trailsFlow = MutableStateFlow<Trails?>(null)
    val trails: StateFlow<Trails?> = trailsFlow.asStateFlow()
    fun trails(t: Trails?) { trailsFlow.value = t }

    /**
     * STAR TRAILS run events for the app side (the run's manifest in Rawr's storage, the build-up video): each new
     * preview ([preview]: [width, height, frames, version, ARGB...]) and the end.
     */
    interface TrailsListener {
        fun preview(folder: String, version: Int, preview: IntArray)
        fun ended(folder: String, startedAtWallMs: Long, frameS: Double, frames: Int)
    }
    @Volatile var trailsListener: TrailsListener? = null

    /** A STAR TRAILS run's stills are single frames (no merge), whatever the merge setting. */
    @Volatile var trailsFrames = false

    /** The phone's (battery) temperature as the run screen last read it, °C; NaN before. */
    @Volatile var phoneTempC = Float.NaN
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
