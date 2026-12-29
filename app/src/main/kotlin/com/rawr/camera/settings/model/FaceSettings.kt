package com.rawr.camera.settings.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * X14U Settings → Capture: "Focus on faces" (continuous AF follows the main face, eye when seen) and "Expose for
 * faces" (exposure set for it). A tapped focus or exposure point takes priority. "Continuous AF" (Dec 28, user: his
 * Olympus works with it off): off, in the photo modes the lens stays where it last focused. Kept across launches.
 */
object FaceSettings {
    data class Values(val focus: Boolean = true, val exposure: Boolean = true, val tapHoldMs: Int = 4000,
        val continuous: Boolean = true,
        /** Dec 29 (user: far taps softer than the ruler's ∞): a far tap on the 1x or 2x tries infinity once, keeps the sharper. */
        val farCheck: Boolean = true,
        /** Not kept: a timed run that focuses for each shot needs continuous AF while it goes. */
        val runFocuses: Boolean = false) {
        val effectiveContinuous: Boolean get() = continuous || runFocuses

        /** "Until the next tap" isn't offered with Focus on faces on (faces would never come back): 4 s then. */
        val effectiveTapHoldMs: Int get() = if (tapHoldMs == 0 && focus) 4000 else tapHoldMs
    }

    /** Tap focus hold choices (ms); 0 = until the next tap. */
    val TAP_HOLDS = listOf(2000, 4000, 6000, 10000, 20000, 30000, 0)

    private var prefs: SharedPreferences? = null
    private val flow = MutableStateFlow(Values())
    val values: StateFlow<Values> = flow.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_faces", Context.MODE_PRIVATE)
        prefs = p
        flow.value = Values(p.getBoolean("focus", true), p.getBoolean("exposure", true),
            p.getInt("tapHoldMs", 4000).takeIf { it in TAP_HOLDS } ?: 4000, p.getBoolean("continuous", true),
            p.getBoolean("farCheck", true))
    }

    fun update(next: Values) {
        flow.value = next
        prefs?.edit()?.putBoolean("focus", next.focus)?.putBoolean("exposure", next.exposure)
            ?.putInt("tapHoldMs", next.tapHoldMs)?.putBoolean("continuous", next.continuous)
            ?.putBoolean("farCheck", next.farCheck)?.apply()
    }
}
