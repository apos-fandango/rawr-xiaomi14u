package com.rawr.camera.settings.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * X14U Settings → Capture (Dec 2): "f/2 on its own camera". Off (default): the 1x's f/2 is camera 0's "f/2.0", so
 * every stop changes live without a camera restart. On: the aperture ruler's f/2 is camera 2's "f/2" (the route before
 * Dec 2; moving to or from it restarts the camera). 50 MP keeps camera 2's f/2 either way (its fastest path).
 */
object ApertureSettings {
    data class Values(val f2OwnCamera: Boolean = false)

    private var prefs: SharedPreferences? = null
    private val flow = MutableStateFlow(Values())
    val values: StateFlow<Values> = flow.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_aperture", Context.MODE_PRIVATE)
        prefs = p
        flow.value = Values(p.getBoolean("f2OwnCamera", false))
    }

    fun update(next: Values) {
        flow.value = next
        prefs?.edit()?.putBoolean("f2OwnCamera", next.f2OwnCamera)?.apply()
    }
}
