package com.rawr.camera.burst

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Burst file format: light-developed JPEG, JPEG + DNG, or RAW (DNG) only (developed later, frame by frame). Long (Jan 2,
 * 2027): RAW only, every frame of a long run in one file ([LongBurst]), without frames from before the press.
 */
enum class BurstFormat(val label: String) { Jpeg("JPEG"), JpegDng("JPEG+DNG"), Raw("RAW"), Long("RAW LONG") }

/**
 * X14U Burst mode settings (kept across launches): pre-capture length, speed, file format. The speed and PRE buttons
 * right of the shutter and the format button in the top bar change them (Dec 2; before, the other way round).
 */
object BurstSettings {
    val SPEEDS = listOf(10, 20, 30)
    const val DEFAULT_FPS = 20
    /** Pre-capture choices in seconds (0 = off). */
    val PRE_SECONDS = listOf(0, 1, 2, 3)
    const val DEFAULT_PRE = 2
    /** Most live frames per hold (the shutter's ring fills toward it); pre-capture frames come on top. */
    const val MAX_SHOTS = 100
    /** A JPEG-only burst keeps its RAW privately this long (full-quality develop later). */
    const val RAW_KEEP_DAYS = 7

    /** Long: the camera runs at 30, so every frame, every second or every third one; and how many at most. */
    val LONG_SPEEDS = listOf(10, 15, 30)
    val LONG_FRAMES = listOf(60, 100, 200, 300)

    private var prefs: SharedPreferences? = null
    private val longFpsFlow = MutableStateFlow(LONG_SPEEDS.last())
    private val longFramesFlow = MutableStateFlow(LONG_FRAMES.last())
    val longFps: StateFlow<Int> = longFpsFlow.asStateFlow()
    val longFrames: StateFlow<Int> = longFramesFlow.asStateFlow()
    private val fpsFlow = MutableStateFlow(DEFAULT_FPS)
    private val formatFlow = MutableStateFlow(BurstFormat.Jpeg)
    private val preFlow = MutableStateFlow(DEFAULT_PRE)
    val fps: StateFlow<Int> = fpsFlow.asStateFlow()
    val format: StateFlow<BurstFormat> = formatFlow.asStateFlow()
    /** Seconds kept from before the shutter (0 = off). */
    val pre: StateFlow<Int> = preFlow.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_burst", Context.MODE_PRIVATE)
        prefs = p
        fpsFlow.value = p.getInt("fps", DEFAULT_FPS).takeIf { it in SPEEDS } ?: DEFAULT_FPS
        formatFlow.value = p.getString("format", null)?.let { name -> BurstFormat.entries.firstOrNull { it.name == name } }
            ?: if (p.getBoolean("dng", false)) BurstFormat.JpegDng else BurstFormat.Jpeg
        longFpsFlow.value = p.getInt("longFps", LONG_SPEEDS.last()).takeIf { it in LONG_SPEEDS } ?: LONG_SPEEDS.last()
        longFramesFlow.value = p.getInt("longFrames", LONG_FRAMES.last()).takeIf { it in LONG_FRAMES } ?: LONG_FRAMES.last()
        preFlow.value = p.getInt("pre", DEFAULT_PRE).takeIf { it in PRE_SECONDS } ?: DEFAULT_PRE
    }

    fun cycleFps() {
        val next = SPEEDS[(SPEEDS.indexOf(fpsFlow.value) + 1) % SPEEDS.size]
        fpsFlow.value = next
        prefs?.edit()?.putInt("fps", next)?.apply()
    }

    /** What the next run saves: a timed run or a bracket set is never Long, it saves RAW then. */
    fun formatFor(format: BurstFormat, long: Boolean) = if (format == BurstFormat.Long && !long) BurstFormat.Raw else format

    fun cycleFormat(long: Boolean) {
        val choices = BurstFormat.entries.filter { long || it != BurstFormat.Long }
        val next = choices[(choices.indexOf(formatFor(formatFlow.value, long)) + 1) % choices.size]
        formatFlow.value = next
        prefs?.edit()?.putString("format", next.name)?.apply()
    }

    /** Dec 12 (user): choices from the row above the shutter. */
    fun setFps(v: Int) {
        if (v !in SPEEDS) return
        fpsFlow.value = v
        prefs?.edit()?.putInt("fps", v)?.apply()
    }

    fun setLongFps(v: Int) {
        if (v !in LONG_SPEEDS) return
        longFpsFlow.value = v
        prefs?.edit()?.putInt("longFps", v)?.apply()
    }

    fun setLongFrames(v: Int) {
        if (v !in LONG_FRAMES) return
        longFramesFlow.value = v
        prefs?.edit()?.putInt("longFrames", v)?.apply()
    }

    fun setPre(v: Int) {
        if (v !in PRE_SECONDS) return
        preFlow.value = v
        prefs?.edit()?.putInt("pre", v)?.apply()
    }

    fun cyclePre() {
        val next = PRE_SECONDS[(PRE_SECONDS.indexOf(preFlow.value) + 1) % PRE_SECONDS.size]
        preFlow.value = next
        prefs?.edit()?.putInt("pre", next)?.apply()
    }

    /** Frames the pre-capture ring holds for the current settings. */
    fun preFrames(): Int = pre.value * fps.value
}

/** The run a Burst shutter press starts, from the saved settings. */
object BurstControl {
    fun start(): com.rawr.camera.architecture.StartBurst = BracketSettings.values.value.takeIf { it.enabled }?.let { b ->
        // Exposure bracket (Dec 13): a numbered JPEG + DNG set for merging (RAW only when Burst is set to RAW).
        val raw = BurstSettings.formatFor(BurstSettings.format.value, long = false) == BurstFormat.Raw
        com.rawr.camera.architecture.StartBurst(
            fps = BurstSettings.fps.value,
            format = if (raw) com.rawr.camera.model.CaptureOutputFormat.Dng else com.rawr.camera.model.CaptureOutputFormat.DngAndJpeg,
            limit = b.frames,
            pre = false,
            burstFormat = if (raw) BurstFormat.Raw.name else BurstFormat.JpegDng.name,
            bracketEvs = b.evs()
        )
    } ?: if (BurstSettings.format.value == BurstFormat.Long) com.rawr.camera.architecture.StartBurst(
        fps = BurstSettings.longFps.value,
        format = com.rawr.camera.model.CaptureOutputFormat.Dng,
        limit = BurstSettings.longFrames.value,
        burstFormat = BurstFormat.Long.name
    ) else com.rawr.camera.architecture.StartBurst(
        fps = BurstSettings.fps.value,
        // Every frame keeps a (private) DNG so the viewer can develop it in full quality; a JPEG burst's DNGs go
        // after RAW_KEEP_DAYS, JPEG+DNG keeps them.
        format = when (BurstSettings.format.value) {
            BurstFormat.Jpeg, BurstFormat.JpegDng -> com.rawr.camera.model.CaptureOutputFormat.DngAndJpeg
            BurstFormat.Raw, BurstFormat.Long -> com.rawr.camera.model.CaptureOutputFormat.Dng
        },
        limit = BurstSettings.MAX_SHOTS,
        pre = BurstSettings.pre.value > 0,
        burstFormat = BurstSettings.format.value.name
    )
}
