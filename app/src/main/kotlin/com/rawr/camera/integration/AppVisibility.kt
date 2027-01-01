package com.rawr.camera.integration

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * Whether any Rawr screen is showing (Dec 27, user: a third of the night's battery use was Rawr's, the phone idle).
 * What only serves the screen (the ten-times-a-second camera state, sensors, Astro's daylight guard) rests while none is.
 */
object AppVisibility {
    private val showing = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())
    private val mutable = MutableStateFlow(true)
    val visible: StateFlow<Boolean> = mutable
    private var registered = false
    private var app: Application? = null

    /** Call before the first activity's onStart (the camera's view model does). */
    @Synchronized
    fun init(application: Application) {
        if (registered) return
        registered = true
        app = application
        HiddenUse.returned(application)  // a new process: Android may have closed the one that left the screen
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = change { showing.add(activity) }
            override fun onActivityStopped(activity: Activity) = change { showing.remove(activity) }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun change(edit: () -> Unit) {
        edit()
        val now = showing.isNotEmpty()
        if (now != mutable.value) {
            mutable.value = now
            android.util.Log.i("RawrPower", "APP_VISIBLE $now")
            app?.let { if (now) HiddenUse.returned(it) else HiddenUse.left(it) }
        }
    }

    /** Waits for a Rawr screen; returns at once while one is showing. */
    suspend fun awaitVisible() {
        if (!mutable.value) mutable.first { it }
    }
}
