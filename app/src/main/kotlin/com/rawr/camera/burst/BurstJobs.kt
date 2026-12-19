package com.rawr.camera.burst

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * X14U (Dec 11): the burst viewer's long jobs (video export, stack) outside the screen's composition. Before, a job ran
 * on the screen's scope: turning the phone rebuilt the screen, the progress and Stop were gone while the work went on,
 * and the user started it again (three time-lapse videos from one run). One job at a time; its result is a toast.
 */
object BurstJobs {
    /** The running job's title and progress (0..1), or null. */
    private val _state = MutableStateFlow<Pair<String, Float>?>(null)
    val state: StateFlow<Pair<String, Float>?> = _state

    /** Dec 19 (user: tapping the notification opened the list): the run the job works on, for the notification. */
    @Volatile var folder: String? = null
        private set

    @Volatile private var cancelled = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())

    fun cancel() { cancelled = true }

    /** Starts [work] unless a job is running (false then). [work] gets a progress callback returning false to stop. */
    @Synchronized
    fun start(app: Context, title: String, folder: String? = null, work: (progress: (Int, Int) -> Boolean) -> String): Boolean {
        if (_state.value != null) return false
        cancelled = false
        this.folder = folder
        _state.value = title to 0f
        // Dec 18: keeps running with the screen off (foreground service + wake lock); it stops itself at the end.
        BurstJobService.start(app)
        scope.launch {
            val message = runCatching {
                work { done, total ->
                    _state.value = title to done / total.coerceAtLeast(1).toFloat()
                    !cancelled
                }
            }.getOrElse { "Failed: ${it.message}" }
            _state.value = null
            main.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        }
        return true
    }
}
