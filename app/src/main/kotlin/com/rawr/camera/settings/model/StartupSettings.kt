package com.rawr.camera.settings.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * X14U Settings → Capture: "Remember last settings" (Dec 2). On (default): the aperture of each mode and lens, and
 * each mode's exposure mode and white balance, come back as left after the app restarts. Off: every mode starts at
 * f/2 (Photo on A), as before. The capture screen keeps these memories as "key=value;…" strings; they are stored here.
 */
object StartupSettings {
    data class Values(val remember: Boolean = true)

    private var prefs: SharedPreferences? = null
    private val flow = MutableStateFlow(Values())
    val values: StateFlow<Values> = flow.asStateFlow()
    private val written = mutableMapOf<String, String>()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_startup", Context.MODE_PRIVATE)
        prefs = p
        flow.value = Values(p.getBoolean("remember", true))
    }

    fun update(next: Values) {
        flow.value = next
        prefs?.edit()?.putBoolean("remember", next.remember)?.apply()
    }

    /** True the first time it is asked for [name] (a one-off migration), false after. */
    fun once(name: String): Boolean {
        val p = prefs ?: return false
        if (p.getBoolean("once_$name", false)) return false
        p.edit().putBoolean("once_$name", true).apply()
        return true
    }

    /** The stored memory [name] ("aperture", "modes"), or "" when Remember is off. */
    fun restored(name: String): String =
        if (!flow.value.remember) "" else prefs?.getString("memory_$name", "").orEmpty()

    /** Stores memory [name]; a write only when it changed (the capture screen calls this on every recomposition). */
    fun keep(name: String, raw: String) {
        if (written[name] == raw) return
        written[name] = raw
        prefs?.edit()?.putString("memory_$name", raw)?.apply()
    }
}
