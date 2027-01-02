package com.rawr.camera.video

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** X14U (Jan 2, 2027; in testing): record the sensor's RAW frames instead of HEVC ([RawVideoRecorder]). */
object RawVideoSettings {
    private var prefs: SharedPreferences? = null
    private val flow = MutableStateFlow(false)
    val on: StateFlow<Boolean> = flow.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_raw_video", Context.MODE_PRIVATE)
        prefs = p
        flow.value = p.getBoolean("on", false)
    }

    fun set(value: Boolean) {
        flow.value = value
        prefs?.edit()?.putBoolean("on", value)?.apply()
    }
}
