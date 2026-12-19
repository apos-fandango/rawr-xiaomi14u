package com.rawr.camera.burst

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * X14U (Dec 18, user: a 203-frame export stalled or slowed down as soon as the screen went off): the burst viewer's
 * long jobs (stacks, time-lapse / GIF export) keep running in the foreground with a progress notification and a
 * partial wake lock, as the DNG conversion does (DngConvertService). Started with the job, gone when it ends.
 */
class BurstJobService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            BurstJobs.cancel()
            return START_NOT_STICKY
        }
        channel(this)
        // The platform overload: older AndroidX masks out MEDIA_PROCESSING.
        startForeground(NOTIFICATION, notification(BurstJobs.state.value),
            if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val nm = getSystemService(NotificationManager::class.java)
        val promoted = runCatching {
            NotificationManager::class.java.getMethod("canPostPromotedNotifications").invoke(nm) as Boolean
        }.getOrNull()
        android.util.Log.i("RawrBurst", "BURST_JOB_SERVICE started notifications=${nm.areNotificationsEnabled()} " +
            "promoted=${promoted ?: "n/a"} sdk=${Build.VERSION.SDK_INT}")
        if (wakeLock?.isHeld != true) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rawr:burst_job").apply { acquire(3 * 60 * 60 * 1000L) }
        }
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        scope.launch {
            val manager = getSystemService(NotificationManager::class.java)
            var lastPercent = -1
            BurstJobs.state.collect { job ->
                if (job == null) {
                    stopSelf()
                    return@collect
                }
                // At most one update per percent: notifications are rate-limited.
                val percent = (job.second * 100).toInt()
                if (percent != lastPercent) {
                    lastPercent = percent
                    manager.notify(NOTIFICATION, notification(job))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        BurstJobs.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    // Dec 18 (user: the job should also show in the pill around the selfie camera): built with the platform builder so
    // it can ask to be promoted as a Live Update (Android 16 QPR1+; HyperOS's Super Island shows those): ongoing, a
    // title, a progress bar, no colour, the "42%" as the status chip's short text. Both calls are looked up at run time
    // (they are newer than this build's SDK); where they don't exist it is a normal progress notification.
    private fun notification(job: Pair<String, Float>?): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, BurstJobService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val percent = ((job?.second ?: 0f) * 100).toInt().coerceIn(0, 100)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(com.rawr.camera.R.drawable.ic_notification)
            .setContentTitle(job?.first ?: "Working")
            .setContentText("$percent%")
            .setProgress(100, percent, job == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, com.rawr.camera.R.drawable.ic_notification), "Stop", stop).build())
            // Dec 19 (user: it opened the list): the run the job works on, in the viewer already open if it is.
            .setContentIntent(PendingIntent.getActivity(this, 0,
                BurstViewerActivity.intent(this, BurstJobs.folder)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        runCatching {
            Notification.Builder::class.java.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                .invoke(builder, true)
        }.onFailure { builder.extras.putBoolean("android.requestPromotedOngoing", true) }
        runCatching {
            Notification.Builder::class.java.getMethod("setShortCriticalText", String::class.java).invoke(builder, "$percent%")
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "rawr_burst_jobs"
        private const val NOTIFICATION = 4211
        private const val ACTION_STOP = "com.rawr.camera.BURST_JOB_STOP"

        private fun channel(context: Context) {
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Burst stacks and exports", NotificationManager.IMPORTANCE_LOW))
        }

        /** From the viewer while it's on screen (a foreground service may only start from the foreground). */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, BurstJobService::class.java)) }
                .onFailure { android.util.Log.w("RawrBurst", "BURST_JOB_SERVICE not started: ${it.message}") }
        }
    }
}
