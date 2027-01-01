package com.rawr.camera.integration

import android.content.Context
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.health.HealthStats
import android.os.health.SystemHealthManager
import android.os.health.UidHealthStats
import android.util.Log
import java.io.File
import java.util.Locale

/**
 * What Rawr used while none of its screens showed (Jan 1, user: about half of the night's battery use was Rawr's, and no log
 * could say why). Android's own battery statistics for this app are noted when Rawr leaves the screen and compared when it is
 * back, so it also works when Android has closed Rawr in between. Nothing runs meanwhile. One line for every time of a minute
 * or more: in the log (RawrPower, HIDDEN_USE) and in rawr_hidden_log.txt, which Export Diagnostic Bundle includes.
 *
 * Android counts on battery only, and starts again from zero after a full charge. Its figures include Rawr Doom, and they lag:
 * the last minutes on screen can still be missing when Rawr leaves and land in the hidden time (user's log, Jan 1: 47 s of CPU
 * in 2 quiet minutes). So while the process lives its own counter gives the CPU time, with the threads that used most of it.
 */
data class HiddenUse(
    val wallMs: Long,
    val batteryPct: Int,
    /** Time on battery, and the part of it the phone was awake. */
    val onBatteryMs: Long,
    val awakeMs: Long,
    val cpuMs: Long,
    /** Time a wake lock, a sensor or a foreground service of Rawr's was on. */
    val wakeLockMs: Long,
    val sensorMs: Long,
    val serviceMs: Long,
    val pid: Int,
    /** This process's own CPU time, exact; says nothing across processes. */
    val ownCpuMs: Long
) {
    private fun fields() = longArrayOf(wallMs, batteryPct.toLong(), onBatteryMs, awakeMs, cpuMs, wakeLockMs, sensorMs, serviceMs, pid.toLong(), ownCpuMs)

    fun encode(): String = fields().joinToString(" ")

    companion object {
        const val LOG_FILE = "rawr_hidden_log.txt"
        const val MIN_HIDDEN_MS = 60_000L
        private const val MARK_FILE = "rawr_hidden_mark.txt"
        private const val MAX_LINES = 200
        private const val TAG = "RawrPower"

        fun decode(text: String): HiddenUse? {
            val v = text.trim().split(' ').map { it.toLongOrNull() ?: return null }
            if (v.size != 10) return null
            return HiddenUse(v[0], v[1].toInt(), v[2], v[3], v[4], v[5], v[6], v[7], v[8].toInt(), v[9])
        }

        /** The line for the time between [left] and [back]; null when it was too short to say anything. */
        fun line(left: HiddenUse, back: HiddenUse, threads: String = ""): String? {
            val hidden = back.wallMs - left.wallMs
            if (hidden < MIN_HIDDEN_MS) return null
            // Counters that went back were reset by a full charge: what is there now came after it.
            val reset = back.onBatteryMs < left.onBatteryMs || back.cpuMs < left.cpuMs
            fun since(value: (HiddenUse) -> Long) = if (reset) value(back) else (value(back) - value(left)).coerceAtLeast(0L)
            val own = if (left.pid == back.pid) "%.2f".format(Locale.ROOT, (back.ownCpuMs - left.ownCpuMs) / 1000f) else "?"
            return ("HIDDEN_USE hiddenMin=%.1f battery=%d->%d%% onBatteryMin=%.1f phoneAwakeMin=%.1f rawrCpuS=$own androidCpuS=%.1f " +
                "wakeLockS=%.1f sensorS=%.1f serviceS=%.1f closedMeanwhile=%d reset=%d").format(
                Locale.ROOT, hidden / 60_000f, left.batteryPct, back.batteryPct,
                since { it.onBatteryMs } / 60_000f, since { it.awakeMs } / 60_000f, since { it.cpuMs } / 1000f,
                since { it.wakeLockMs } / 1000f, since { it.sensorMs } / 1000f, since { it.serviceMs } / 1000f,
                if (left.pid != back.pid) 1 else 0, if (reset) 1 else 0
            ) + if (threads.isEmpty()) "" else " threads=$threads"
        }

        /** The threads that used most CPU between two [threadTimes], "name:seconds", most first. */
        fun busiest(before: Map<Int, Pair<String, Long>>, after: Map<Int, Pair<String, Long>>, count: Int = 6): String =
            after.map { (tid, now) -> now.first to now.second - (before[tid]?.takeIf { it.first == now.first }?.second ?: 0L) }
                .filter { it.second >= 20L }.sortedByDescending { it.second }.take(count)
                .joinToString(",") { "%s:%.2f".format(Locale.ROOT, it.first.replace(' ', '_'), it.second / 1000f) }

        /** Thread id to name and CPU milliseconds from one /proc/self/task/N/stat line; the name may hold blanks and brackets. */
        fun threadTime(stat: String, ticksPerSecond: Long): Pair<String, Long>? {
            val open = stat.indexOf('(')
            val close = stat.lastIndexOf(')')
            if (open < 0 || close < open || ticksPerSecond <= 0L) return null
            val rest = stat.substring(close + 1).trim().split(' ')  // state is field 3; utime and stime are 14 and 15
            val user = rest.getOrNull(11)?.toLongOrNull() ?: return null
            val system = rest.getOrNull(12)?.toLongOrNull() ?: return null
            return stat.substring(open + 1, close) to (user + system) * 1000L / ticksPerSecond
        }

        private fun threadTimes(): Map<Int, Pair<String, Long>> {
            val ticks = android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK)
            return File("/proc/self/task").listFiles().orEmpty().mapNotNull { task ->
                val tid = task.name.toIntOrNull() ?: return@mapNotNull null
                // A thread may end while it is read.
                runCatching { threadTime(File(task, "stat").readText(), ticks) }.getOrNull()?.let { tid to it }
            }.toMap()
        }

        private var threadsLeft: Map<Int, Pair<String, Long>>? = null  // on [handler] only

        private val handler by lazy { Handler(HandlerThread("RawrHiddenUse").apply { start() }.looper) }

        /** The last Rawr screen went. */
        fun left(context: Context) = post {
            read(context)?.let { File(context.filesDir, MARK_FILE).writeText(it.encode()) }
            threadsLeft = threadTimes()
        }

        /** A Rawr screen is back, perhaps in a new process. */
        fun returned(context: Context) = post {
            val mark = File(context.filesDir, MARK_FILE)
            if (!mark.exists()) return@post
            val before = decode(mark.readText())
            mark.delete()
            val now = read(context) ?: return@post
            val threads = threadsLeft?.let { busiest(it, threadTimes()) }.orEmpty()
            threadsLeft = null
            val line = before?.let { line(it, now, threads) } ?: return@post
            Log.i(TAG, line)
            val log = File(context.filesDir, LOG_FILE)
            val kept = if (log.exists()) log.readLines().takeLast(MAX_LINES - 1) else emptyList()
            val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(java.util.Date(now.wallMs))
            log.writeText((kept + "$time $line").joinToString("\n", postfix = "\n"))
        }

        private fun post(work: () -> Unit) {
            handler.post { runCatching(work).onFailure { Log.w(TAG, "HIDDEN_USE failed: $it") } }
        }

        private fun read(context: Context): HiddenUse? {
            val stats = context.getSystemService(SystemHealthManager::class.java)?.takeMyUidSnapshot() ?: return null
            fun measure(key: Int) = if (stats.hasMeasurement(key)) stats.getMeasurement(key) else 0L
            return HiddenUse(
                wallMs = System.currentTimeMillis(),
                batteryPct = context.getSystemService(BatteryManager::class.java)
                    ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1,
                onBatteryMs = measure(UidHealthStats.MEASUREMENT_REALTIME_BATTERY_MS),
                awakeMs = measure(UidHealthStats.MEASUREMENT_UPTIME_BATTERY_MS),
                cpuMs = measure(UidHealthStats.MEASUREMENT_USER_CPU_TIME_MS) + measure(UidHealthStats.MEASUREMENT_SYSTEM_CPU_TIME_MS),
                wakeLockMs = stats.sum(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL),
                sensorMs = stats.sum(UidHealthStats.TIMERS_SENSORS),
                serviceMs = if (stats.hasTimer(UidHealthStats.TIMER_PROCESS_STATE_FOREGROUND_SERVICE_MS))
                    stats.getTimerTime(UidHealthStats.TIMER_PROCESS_STATE_FOREGROUND_SERVICE_MS) else 0L,
                pid = Process.myPid(),
                ownCpuMs = Process.getElapsedCpuTime()
            )
        }

        private fun HealthStats.sum(key: Int): Long = if (hasTimers(key)) getTimers(key).values.sumOf { it.time } else 0L
    }
}
