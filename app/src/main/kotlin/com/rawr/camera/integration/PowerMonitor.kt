package com.rawr.camera.integration

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.roundToInt
import java.util.Locale

/**
 * X14U power readout (Dec 22, user): what the app costs while it runs, without root.
 *
 * [watts] is a 10 s average of the battery's current times its voltage; null while the phone is plugged in (the
 * battery then measures the charger, not the app). [heat] is Android's thermal status (0 none, 1 light, 2 moderate,
 * 3 severe, 4 critical, 5 emergency, 6 shutdown) and [headroom] its forecast for 10 s ahead (1.0 = where it starts
 * slowing the phone; NaN unknown). [cpu] is this process's share of all CPU cores over the last 2 s, in percent.
 * Memory is in MB (PSS: total, native heap, graphics), read every 10 s. [fps] is viewfinder frames the GPU finished
 * per second (0 while the camera rests, e.g. in REF). [on] lists what was on: see the VM's powerState.
 * [gpuMhz] and [gpuBusy] (Dec 22, after the Local tone bench: did the GPU idle or clock down?) are the GPU clock and
 * busy percent from the kernel's kgsl files, averaged over the last 10 s; null where Android doesn't let an app read
 * them (the log says which, once: GPU_SYSFS). [gpuMemMb] (Dec 23) is this app's GPU memory from the kernel's kgsl
 * per-process files where readable: Android's "graphics" figure leaves most Vulkan memory out (the multiframe ring
 * alone is 0.84 GB). On the user's phone those files aren't readable (Dec 23), so [freeRamMb] (the system's available
 * memory, ActivityManager) shows what Rawr's GPU memory takes from everything else: it rises when the merge arena is
 * freed.
 */
data class PowerReading(
    val watts: Float?,
    val milliamps: Int?,
    val volts: Float?,
    val plugged: Boolean,
    val heat: Int,
    val headroom: Float,
    val batteryC: Float?,
    val cpu: Float,
    val cores: Int,
    val memoryMb: Int?,
    val nativeMb: Int?,
    val graphicsMb: Int?,
    val fps: Float,
    val on: String,
    val gpuMhz: Int? = null,
    val gpuBusy: Int? = null,
    val gpuMemMb: Int? = null,
    val freeRamMb: Int? = null,
    val totalRamMb: Int? = null
)

/**
 * Replaces ThermalLog (Nov 20): while the capture screen is in the foreground it samples every 2 s for the readout
 * ([reading]) and writes a line every 10 s, and on every thermal status change, to the log (tag RawrThermal, the
 * THERMAL lines as before plus the new fields) and to rawr_power_log.csv in the app's files, which Export Diagnostic
 * Bundle includes. The log runs whether the readout is shown or not. Its own cost: a few system reads every 2 s and
 * the memory read every 10 s, all on its own thread.
 */
class PowerMonitor(
    private val context: Context,
    /** Viewfinder frames finished so far (NativePreviewEngine.viewfinderFrames). */
    private val frames: () -> Long,
    /** What is on now, comma-separated (looks, local tone, editor, REF, scopes, recording...). */
    private val state: () -> String,
    /** The app's own GPU memory in MB as the native side counts it (Dec 23); null = unknown. */
    private val gpuMemory: () -> Int? = { null }
) {
    private val thread = HandlerThread("RawrPower").apply { start() }
    private val handler = Handler(thread.looper)
    private val power = context.getSystemService(PowerManager::class.java)
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private val logFile = File(context.filesDir, LOG_FILE)
    private val mutableReading = MutableStateFlow<PowerReading?>(null)
    val reading: StateFlow<PowerReading?> = mutableReading.asStateFlow()

    private var active = false
    private var ticks = 0
    private var lastWall = 0L
    private var lastCpu = 0L
    private var lastFrames = 0L
    private val wattSamples = ArrayDeque<Float>()
    private var memory: Triple<Int, Int, Int>? = null
    private val gpuClockSamples = ArrayDeque<Float>()
    private val gpuBusySamples = ArrayDeque<Float>()
    private var gpuClockFile: File? = null
    private var gpuBusyFile: File? = null
    private var gpuProbed = false
    private var gpuMemFiles: List<File> = emptyList()
    private var gpuMemMb: Int? = null
    private var freeRam: Pair<Int, Int>? = null
    private val activities = context.getSystemService(android.app.ActivityManager::class.java)

    /** Finds which GPU files this app may read (SELinux decides; varies by ROM). Once per process. */
    private fun probeGpu() {
        if (gpuProbed) return
        gpuProbed = true
        fun readable(path: String) = File(path).takeIf { f -> runCatching { f.readText().isNotBlank() }.getOrDefault(false) }
        gpuClockFile = CLOCK_FILES.firstNotNullOfOrNull { readable(it) }
        gpuBusyFile = BUSY_FILES.firstNotNullOfOrNull { readable(it) }
        Log.i(TAG, "GPU_SYSFS clock=${gpuClockFile?.path ?: "none"} busy=${gpuBusyFile?.path ?: "none"}")
        // Per-process GPU memory (bytes): every readable file is logged once, the gpumem_* ones are summed.
        val dir = File("/sys/class/kgsl/kgsl/proc/${Process.myPid()}")
        val files = runCatching { dir.listFiles()?.toList() }.getOrNull().orEmpty().filter { it.isFile }
        val seen = files.mapNotNull { f -> runCatching { f.name + "=" + f.readText().trim().take(24) }.getOrNull() }
        Log.i(TAG, "GPU_MEM_SYSFS dir=${dir.path} listed=${files.size} readable=${seen.joinToString(" ").ifEmpty { "none" }}")
        gpuMemFiles = files.filter { it.name.startsWith("gpumem_") && runCatching { it.readText() }.isSuccess }
    }

    private fun readGpuMemMb(): Int? {
        if (gpuMemFiles.isEmpty()) return null
        val bytes = gpuMemFiles.sumOf { f -> runCatching { f.readText().trim().toLong() }.getOrDefault(0L) }
        return (bytes / (1024 * 1024)).toInt().takeIf { bytes > 0 }
    }

    /** MHz from Hz (kgsl gpuclk, devfreq cur_freq) or MHz (/sys/kernel/gpu/gpu_clock). */
    private fun readGpuMhz(): Float? {
        val v = gpuClockFile?.let { f -> runCatching { f.readText().trim().split(Regex("\\s+")).first().toDouble() }.getOrNull() }
            ?: return null
        return (if (v > 100_000) v / 1e6 else v).toFloat()
    }

    /** Percent: "NN %" (gpu_busy_percentage, gpu_busy) or "busy total" (gpubusy, the kernel's last window). */
    private fun readGpuBusy(): Float? {
        val parts = gpuBusyFile?.let { f -> runCatching { f.readText().trim().replace("%", " ").split(Regex("\\s+")) }.getOrNull() }
            ?.mapNotNull { it.toDoubleOrNull() } ?: return null
        return when {
            parts.size >= 2 -> if (parts[1] > 0) (parts[0] * 100 / parts[1]).toFloat() else null
            parts.size == 1 -> parts[0].toFloat()
            else -> null
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            sample(log = ticks % LOG_EVERY == 0, why = "tick")
            ticks++
            handler.postDelayed(this, PERIOD_MS)
        }
    }
    private val statusListener = PowerManager.OnThermalStatusChangedListener { handler.post { sample(log = true, why = "change") } }

    fun setActive(value: Boolean) {
        handler.post {
            if (value == active) return@post
            active = value
            if (value) {
                ticks = 0
                probeGpu()
                gpuClockSamples.clear()
                gpuBusySamples.clear()
                wattSamples.clear()
                memory = null
                lastWall = SystemClock.elapsedRealtime()
                lastCpu = Process.getElapsedCpuTime()
                lastFrames = runCatching(frames).getOrDefault(0L)
                runCatching { power?.addThermalStatusListener(statusListener) }
                handler.postDelayed(tick, PERIOD_MS)
            } else {
                handler.removeCallbacks(tick)
                runCatching { power?.removeThermalStatusListener(statusListener) }
                sample(log = true, why = "pause")
                mutableReading.value = null
            }
        }
    }

    fun close() {
        setActive(false)
        thread.quitSafely()
    }

    private fun sample(log: Boolean, why: String) {
        val now = SystemClock.elapsedRealtime()
        val cpuNow = Process.getElapsedCpuTime()
        val framesNow = runCatching(frames).getOrDefault(lastFrames)
        val wall = (now - lastWall).coerceAtLeast(1L)
        val cpu = (cpuNow - lastCpu).coerceAtLeast(0L) * 100f / wall / cores
        val fps = (framesNow - lastFrames).coerceAtLeast(0L) * 1000f / wall
        lastWall = now
        lastCpu = cpuNow
        lastFrames = framesNow

        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        }.getOrNull()
        val plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val batteryC = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }
        val volts = sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }?.let { it / 1000f }
        val raw = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrNull()
            ?.takeIf { it != Int.MIN_VALUE && it != 0 }
        // Microamps by the spec; some phones report milliamps (a camera never draws under 20 mA).
        val milliamps = raw?.let { kotlin.math.abs(it) }?.let { if (it < 20_000) it else it / 1000 }
        if (plugged) wattSamples.clear()
        else if (milliamps != null && volts != null) {
            wattSamples.addLast(milliamps / 1000f * volts)
            while (wattSamples.size > AVERAGE_SAMPLES) wattSamples.removeFirst()
        }
        val watts = if (plugged || wattSamples.isEmpty()) null else wattSamples.average().toFloat()

        if (memory == null || log) {
            gpuMemMb = runCatching { gpuMemory() }.getOrNull()?.takeIf { it > 0 } ?: readGpuMemMb()
            freeRam = runCatching {
                val info = android.app.ActivityManager.MemoryInfo()
                activities?.getMemoryInfo(info)
                Pair((info.availMem / (1024 * 1024)).toInt(), (info.totalMem / (1024 * 1024)).toInt())
            }.getOrNull()?.takeIf { it.second > 0 }
            memory = runCatching {
                val info = Debug.MemoryInfo()
                Debug.getMemoryInfo(info)
                fun stat(name: String) = (info.getMemoryStat(name)?.toIntOrNull() ?: 0) / 1024
                Triple(info.totalPss / 1024, stat("summary.native-heap"), stat("summary.graphics"))
            }.getOrNull()
        }
        readGpuMhz()?.let { gpuClockSamples.addLast(it); while (gpuClockSamples.size > AVERAGE_SAMPLES) gpuClockSamples.removeFirst() }
        readGpuBusy()?.let { gpuBusySamples.addLast(it); while (gpuBusySamples.size > AVERAGE_SAMPLES) gpuBusySamples.removeFirst() }
        val gpuMhz = gpuClockSamples.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val gpuBusy = gpuBusySamples.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val heat = runCatching { power?.currentThermalStatus ?: -1 }.getOrDefault(-1)
        val headroom = runCatching { power?.getThermalHeadroom(10) ?: Float.NaN }.getOrDefault(Float.NaN)
        val on = runCatching(state).getOrDefault("")
        val reading = PowerReading(
            watts, milliamps, volts, plugged, heat, headroom, batteryC, cpu, cores,
            memory?.first, memory?.second, memory?.third, fps, on, gpuMhz, gpuBusy, gpuMemMb,
            freeRam?.first, freeRam?.second
        )
        if (active) mutableReading.value = reading
        if (log) write(why, reading)
    }

    private fun write(why: String, r: PowerReading) {
        val appMin = (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 60_000f
        fun f(v: Float?, digits: Int = 1) = v?.let { "%.${digits}f".format(Locale.ROOT, it) } ?: ""
        Log.i(
            TAG,
            ("THERMAL %s status=%d headroom=%.2f battery=%sC appMin=%.1f power=%sW current=%smA volt=%sV plugged=%d " +
                "cpu=%.1f%% pssMB=%s nativeMB=%s gfxMB=%s fps=%.1f gpuMHz=%s gpuBusy=%s gpuMemMB=%s freeMB=%s on=%s").format(
                Locale.ROOT, why, r.heat, r.headroom, f(r.batteryC).ifEmpty { "?" }, appMin, f(r.watts, 2).ifEmpty { "?" },
                r.milliamps?.toString() ?: "?", f(r.volts, 2).ifEmpty { "?" }, if (r.plugged) 1 else 0, r.cpu,
                r.memoryMb?.toString() ?: "?", r.nativeMb?.toString() ?: "?", r.graphicsMb?.toString() ?: "?", r.fps,
                r.gpuMhz?.toString() ?: "?", r.gpuBusy?.toString() ?: "?", r.gpuMemMb?.toString() ?: "?",
                r.freeRamMb?.toString() ?: "?", r.on
            )
        )
        runCatching {
            // A log from an older build has other columns: start a new one (the old one stays as .1).
            val stale = logFile.exists() && logFile.length() > 0L &&
                logFile.bufferedReader().use { it.readLine() } != CSV_HEADER
            if (stale || logFile.length() > MAX_LOG_BYTES) {
                val old = File(logFile.path + ".1")
                old.delete()
                logFile.renameTo(old)
            }
            val header = !logFile.exists() || logFile.length() == 0L
            logFile.appendText(buildString {
                if (header) append(CSV_HEADER).append('\n')
                val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(java.util.Date())
                append(listOf(
                    time, why, f(r.watts, 2), r.milliamps?.toString() ?: "", f(r.volts, 2), if (r.plugged) "1" else "0",
                    r.heat.toString(), f(r.headroom, 2), f(r.batteryC), f(r.cpu), r.cores.toString(),
                    r.memoryMb?.toString() ?: "", r.nativeMb?.toString() ?: "", r.graphicsMb?.toString() ?: "",
                    f(r.fps), f(appMin), r.gpuMhz?.toString() ?: "", r.gpuBusy?.toString() ?: "",
                    r.gpuMemMb?.toString() ?: "", r.freeRamMb?.toString() ?: "", "\"${r.on}\""
                ).joinToString(","))
                append('\n')
            })
        }
    }

    companion object {
        const val LOG_FILE = "rawr_power_log.csv"
        private const val CSV_HEADER =
            "time,why,watts,mA,volts,plugged,heat,headroom,batteryC,cpuPct,cores,pssMB,nativeMB,gfxMB,fps,appMin,gpuMHz,gpuBusy,gpuMemMB,freeMB,on"
        private const val TAG = "RawrThermal"
        private const val PERIOD_MS = 2_000L
        /** A log line every 5 samples (10 s). */
        private const val LOG_EVERY = 5
        /** The watts shown: the last 5 samples (10 s). */
        private const val AVERAGE_SAMPLES = 5
        private const val MAX_LOG_BYTES = 1_000_000L
        private val CLOCK_FILES = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/kernel/gpu/gpu_clock"
        )
        private val BUSY_FILES = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/kernel/gpu/gpu_busy",
            "/sys/class/kgsl/kgsl-3d0/gpubusy"
        )
    }
}
