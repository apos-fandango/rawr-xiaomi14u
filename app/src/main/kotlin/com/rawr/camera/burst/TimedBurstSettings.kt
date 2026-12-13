package com.rawr.camera.burst

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * X14U timed burst (intervalometer, Nov 17; Dec 11 in Burst, its top bar button): with it on, the shutter starts a run of [photos]
 * shots (0 = until stopped), one every [intervalS] seconds, focus and white balance locked at the first, exposure
 * too when [lockExposure]. Kept across launches; leaving Burst turns it off.
 */
object TimedBurstSettings {
    data class Values(
        val enabled: Boolean = false,
        val photos: Int = 300,
        val intervalS: Int = 2,
        val lockExposure: Boolean = true,
        /** Dec 11: focus held from the press for the whole run (an intervalometer's way); off = AF for each shot. */
        val lockFocus: Boolean = true,
        /** Merge each shot (HDR+ / Rexture) when on: Auto merges only at intervals of [MERGE_MIN_INTERVAL_S] and up. */
        val mergeAuto: Boolean = true,
        /** Dec 13: seconds before the first photo (the press's shake and a tripod head's settle die out). */
        val startDelayS: Int = 0
    ) {
        /** Whether this run's shots are merged (when merging is on in the camera). */
        val merges: Boolean get() = mergeAuto && intervalS >= MERGE_MIN_INTERVAL_S
        /** About how long a run takes (null: until stopped). */
        val durationS: Int? get() = if (photos > 0) (photos - 1) * intervalS else null
    }

    /** 0 = until stopped (∞). */
    val PHOTOS = listOf(10, 30, 60, 120, 300, 600, 0)
    val INTERVALS = listOf(1, 2, 5, 10, 30, 60)
    val START_DELAYS = listOf(0, 3, 10, 30, 60)
    /** A merge takes a few seconds: shorter intervals shoot single frames under Auto. */
    const val MERGE_MIN_INTERVAL_S = 5

    /**
     * Dec 13 (user's tripod tests: with OIS on the land jumped up to ~4 px between shots, ~0.8 px with it off): true
     * while a run goes; the settings sync turns OIS off meanwhile and gives the user's setting back after.
     */
    private val runFlow = MutableStateFlow(false)
    val runActive: StateFlow<Boolean> = runFlow.asStateFlow()
    fun setRunActive(active: Boolean) { runFlow.value = active }

    /** Set while a run goes that shoots single frames (the capture settings turn the merge off for it). */
    @Volatile var runSingleFrame = false

    private var prefs: SharedPreferences? = null
    private val flow = MutableStateFlow(Values())
    val values: StateFlow<Values> = flow.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_timed_burst", Context.MODE_PRIVATE)
        prefs = p
        flow.value = Values(
            enabled = p.getBoolean("enabled", false),
            photos = p.getInt("photos", 300).takeIf { it in PHOTOS } ?: 300,
            intervalS = p.getInt("intervalS", 2).takeIf { it in INTERVALS } ?: 2,
            lockExposure = p.getBoolean("lockExposure", true),
            lockFocus = p.getBoolean("lockFocus", true),
            mergeAuto = p.getBoolean("mergeAuto", true),
            startDelayS = p.getInt("startDelayS", 0).takeIf { it in START_DELAYS } ?: 0
        )
    }

    fun update(next: Values) {
        // Dec 13: the timed burst and exposure bracketing both take over the Burst shutter: one at a time.
        if (next.enabled && !flow.value.enabled && BracketSettings.values.value.enabled)
            BracketSettings.update(BracketSettings.values.value.copy(enabled = false))
        flow.value = next
        prefs?.edit()
            ?.putBoolean("enabled", next.enabled)
            ?.putInt("photos", next.photos)
            ?.putInt("intervalS", next.intervalS)
            ?.putBoolean("lockExposure", next.lockExposure)
            ?.putBoolean("lockFocus", next.lockFocus)
            ?.putBoolean("mergeAuto", next.mergeAuto)
            ?.putInt("startDelayS", next.startDelayS)
            ?.apply()
    }
}
