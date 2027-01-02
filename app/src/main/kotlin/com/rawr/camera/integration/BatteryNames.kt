package com.rawr.camera.integration

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.health.HealthStats
import android.os.health.PackageHealthStats
import android.os.health.ProcessHealthStats
import android.os.health.SystemHealthManager
import android.os.health.UidHealthStats
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Android's battery statistics for Rawr by name (Jan 2, user's night: a wake lock of Rawr's was on for 2 h 54 min while Rawr was
 * closed, and HIDDEN_USE couldn't say which). Everything since the last full charge, so a bundle exported the morning after
 * still names the night's. Written only when the diagnostics are exported. The names are the system's: "rawr:..." is one of
 * Rawr's own, others are what Android held on Rawr's behalf (audio, location, jobs).
 */
object BatteryNames {
    const val FILE = "rawr_battery_names.txt"

    data class Timed(val name: String, val ms: Long, val count: Int)

    /** "title:" and one line a name, longest first; nothing when nothing ran. */
    fun section(title: String, entries: List<Timed>): String {
        val shown = entries.filter { it.ms > 0L || it.count > 0 }.sortedByDescending { it.ms }
        if (shown.isEmpty()) return ""
        return shown.joinToString("\n", prefix = "$title:\n", postfix = "\n") {
            "  %.1f s  x%d  %s".format(Locale.ROOT, it.ms / 1000f, it.count, it.name)
        }
    }

    /** Null when Android gives no statistics and no list of ended processes. */
    fun read(context: Context): String? = buildString {
        append(runCatching { statistics(context) }.getOrElse { "statistics failed: $it\n" })
        append(runCatching { ended(context) }.getOrElse { "ended processes failed: $it\n" })
    }.ifEmpty { null }

    private fun statistics(context: Context): String {
        val stats = context.getSystemService(SystemHealthManager::class.java)?.takeMyUidSnapshot() ?: return ""
        fun ms(key: Int) = if (stats.hasMeasurement(key)) stats.getMeasurement(key) else 0L
        return buildString {
            append("since the last full charge: on battery %.1f min, phone awake %.1f min\n".format(Locale.ROOT,
                ms(UidHealthStats.MEASUREMENT_REALTIME_BATTERY_MS) / 60_000f, ms(UidHealthStats.MEASUREMENT_UPTIME_BATTERY_MS) / 60_000f))
            append(section("wake locks, partial", stats.named(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL)))
            append(section("wake locks, full", stats.named(UidHealthStats.TIMERS_WAKELOCKS_FULL)))
            append(section("wake locks, window", stats.named(UidHealthStats.TIMERS_WAKELOCKS_WINDOW)))
            append(section("wake locks, draw", stats.named(UidHealthStats.TIMERS_WAKELOCKS_DRAW)))
            append(section("sensors, by number", stats.named(UidHealthStats.TIMERS_SENSORS)))
            append(section("jobs", stats.named(UidHealthStats.TIMERS_JOBS)))
            append(section("syncs", stats.named(UidHealthStats.TIMERS_SYNCS)))
            append(section("in use", listOf(
                "gps" to UidHealthStats.TIMER_GPS_SENSOR, "audio" to UidHealthStats.TIMER_AUDIO,
                "video" to UidHealthStats.TIMER_VIDEO, "camera" to UidHealthStats.TIMER_CAMERA,
                "flashlight" to UidHealthStats.TIMER_FLASHLIGHT, "vibrator" to UidHealthStats.TIMER_VIBRATOR,
                "foreground activity" to UidHealthStats.TIMER_FOREGROUND_ACTIVITY,
                "state top" to UidHealthStats.TIMER_PROCESS_STATE_TOP_MS,
                "state top, screen off" to UidHealthStats.TIMER_PROCESS_STATE_TOP_SLEEPING_MS,
                "state foreground service" to UidHealthStats.TIMER_PROCESS_STATE_FOREGROUND_SERVICE_MS,
                "state foreground" to UidHealthStats.TIMER_PROCESS_STATE_FOREGROUND_MS,
                "state background" to UidHealthStats.TIMER_PROCESS_STATE_BACKGROUND_MS,
                "state cached" to UidHealthStats.TIMER_PROCESS_STATE_CACHED_MS
            ).mapNotNull { (name, key) -> if (stats.hasTimer(key)) Timed(name, stats.getTimerTime(key), stats.getTimerCount(key)) else null }))
            if (stats.hasStats(UidHealthStats.STATS_PROCESSES)) {
                append(section("CPU by process (x starts)", stats.getStats(UidHealthStats.STATS_PROCESSES).map { (name, process) ->
                    fun of(key: Int) = if (process.hasMeasurement(key)) process.getMeasurement(key) else 0L
                    Timed(name, of(ProcessHealthStats.MEASUREMENT_USER_TIME_MS) + of(ProcessHealthStats.MEASUREMENT_SYSTEM_TIME_MS),
                        of(ProcessHealthStats.MEASUREMENT_STARTS_COUNT).toInt())
                }))
            }
            if (stats.hasStats(UidHealthStats.STATS_PACKAGES)) {
                append(section("wakeup alarms", stats.getStats(UidHealthStats.STATS_PACKAGES).values
                    .filter { it.hasMeasurements(PackageHealthStats.MEASUREMENTS_WAKEUP_ALARMS_COUNT) }
                    .flatMap { it.getMeasurements(PackageHealthStats.MEASUREMENTS_WAKEUP_ALARMS_COUNT).entries }
                    .map { Timed(it.key, 0L, it.value.toInt()) }))
            }
        }
    }

    private fun HealthStats.named(key: Int): List<Timed> =
        if (hasTimers(key)) getTimers(key).map { (name, timer) -> Timed(name, timer.time, timer.count) } else emptyList()

    /** When and why Android ended Rawr's last processes. */
    private fun ended(context: Context): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        val list = context.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(context.packageName, 0, 16).orEmpty()
        if (list.isEmpty()) return ""
        return list.joinToString("\n", prefix = "ended processes:\n", postfix = "\n") {
            "  ${time.format(Date(it.timestamp))}  ${it.processName.substringAfterLast('.')}  ${reason(it.reason)}  ${it.description.orEmpty()}"
        }
    }

    private fun reason(code: Int): String = when (code) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit"
        ApplicationExitInfo.REASON_SIGNALED -> "signal"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much use"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "reason $code"
    }
}
