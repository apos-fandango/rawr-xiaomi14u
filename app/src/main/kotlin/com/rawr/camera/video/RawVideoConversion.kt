package com.rawr.camera.video

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.rawr.camera.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * RAW video (.rraw) to CinemaDNG, from Paulo Gonçalves' 17U fork - one DNG per frame and a WAV of the sound, in
 * Documents/Rawr RAW/<clip>_CinemaDNG (video/RawVideoConvert.cpp). Compressed DNGs keep the recording's lossless
 * JPEG tiles as they are (DaVinci Resolve, Adobe); uncompressed ones are for apps without lossless JPEG.
 */
object RawVideoConversion {
    data class Clip(val uri: Uri, val name: String, val bytes: Long)
    data class State(
        val running: Boolean = false,
        val clip: String = "",
        val done: Int = 0,
        val total: Int = 0,
        val message: String = ""
    )

    private const val PREFS = "x14u_raw_video"
    private const val FOLDER = "Documents/Rawr RAW"
    private const val THREADS = 4

    private val stateFlow = MutableStateFlow(State())
    val state: StateFlow<State> = stateFlow
    private val cancelled = AtomicBoolean(false)
    @Volatile private var worker: Thread? = null

    fun compressed(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("raw_dng_lj92", true)

    fun setCompressed(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("raw_dng_lj92", value).apply()
    }

    /** This app's recordings in Documents/Rawr RAW, newest first. */
    fun clips(context: Context): List<Clip> = runCatching {
        val collection = MediaStore.Files.getContentUri("external")
        val columns = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE)
        context.contentResolver.query(collection, columns,
            "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ? AND ${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("$FOLDER/", "%.rraw"), "${MediaStore.Files.FileColumns.DATE_ADDED} DESC")?.use { c ->
            buildList {
                while (c.moveToNext()) add(Clip(ContentUris.withAppendedId(collection, c.getLong(0)), c.getString(1),
                    c.getLong(2)))
            }
        }?.filter { clip ->
            // files deleted with a file manager can stay in Android's media index, so
            // the viewer listed recordings that were gone ("Could not open the burst"). A listed file that can't be
            // opened is gone: its stale entry is dropped from the index and from the list.
            val there = runCatching { context.contentResolver.openFileDescriptor(clip.uri, "r")?.use { true } ?: false }
                .getOrDefault(false)
            if (!there) runCatching { context.contentResolver.delete(clip.uri, null, null) }
            there
        } ?: emptyList()
    }.getOrDefault(emptyList())

    /** Where a clip's DNGs go. */
    fun dngFolder(clip: Clip) = "$FOLDER/${clip.name.removeSuffix(".rraw")}_CinemaDNG/"

    /** How many DNGs a clip's folder holds. */
    fun dngs(context: Context, clip: Clip): Int = runCatching {
        context.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns._ID),
            "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ? AND ${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(dngFolder(clip), "%.dng"), null)?.use { it.count }
    }.getOrNull() ?: 0

    /** What a conversion did; [complete]: every frame (and the sound) is there. */
    private class Outcome(val message: String, val complete: Boolean)

    /** [deleteAfter]: the .rraw goes once every DNG is written. False when another conversion is running. */
    @Synchronized fun start(context: Context, clip: Clip, deleteAfter: Boolean = false): Boolean {
        if (stateFlow.value.running) return false
        val app = context.applicationContext
        val lj92 = compressed(app)
        cancelled.set(false)
        stateFlow.value = State(running = true, clip = clip.name, message = "Opening")
        RawVideoConvertService.start(app)
        worker = Thread({
            val message = runCatching {
                val outcome = convert(app, clip, lj92)
                if (!deleteAfter || !outcome.complete) outcome.message
                else if (RawClips.delete(app, listOf(clip)) == 1) "${outcome.message}, RAW clip deleted"
                else "${outcome.message}, RAW clip kept"
            }.getOrElse { "Couldn't convert: ${it.message}" }
            android.util.Log.i("RawrRawVideo", "RAW_VIDEO_CONVERT ${clip.name} deleteAfter=$deleteAfter: $message")
            stateFlow.value = stateFlow.value.copy(running = false, message = message)
            RawVideoConvertService.stop(app)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }, "RawVideoConvert").apply { start() }
        return true
    }

    fun cancel() = cancelled.set(true)

    private fun convert(context: Context, clip: Clip, lj92: Boolean): Outcome {
        val resolver = context.contentResolver
        val fd = requireNotNull(resolver.openFileDescriptor(clip.uri, "r")) { "Cannot open ${clip.name}" }.detachFd()
        val handle = RawVideoConvertNative.nativeOpen(fd)
        check(handle != 0L) { "Not a Rawr RAW video" }
        try {
            val info = JSONObject(RawVideoConvertNative.nativeInfo(handle))
            val header = info.optJSONObject("header") ?: JSONObject()
            val timeline = JSONObject(setup(handle, header))
            // DNGs: the recorded frames on the recording's frame rate, missed frames filled with the one before.
            val frames = timeline.optInt("outputs", info.optInt("frames"))
            val filled = timeline.optInt("filled")
            val base = clip.name.removeSuffix(".rraw")
            val folder = dngFolder(clip)
            // A conversion before this one (stopped, or with the other kind of DNG): replaced, not added to.
            runCatching {
                resolver.delete(MediaStore.Files.getContentUri("external"), "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ?", arrayOf(folder))
            }
            stateFlow.value = stateFlow.value.copy(total = frames, message = "Converting")
            // Keeps the DNGs out of the gallery.
            runCatching { create(context, folder, ".nomedia")?.let { u -> resolver.openOutputStream(u)?.close() } }
            val next = AtomicInteger(0)
            val done = AtomicInteger(0)
            val firstError = arrayOfNulls<String>(1)
            val threads = List(THREADS) {
                Thread {
                    while (!cancelled.get() && firstError[0] == null) {
                        val i = next.getAndIncrement()
                        if (i >= frames) break
                        val name = "%s_%06d.dng".format(base, i)
                        val failure = runCatching {
                            val uri = checkNotNull(create(context, folder, name)) { "Cannot create $name" }
                            requireNotNull(resolver.openFileDescriptor(uri, "w")).use { pfd ->
                                RawVideoConvertNative.nativeDng(handle, i, pfd.fd, lj92)
                            }
                        }.fold({ it }, { it.message ?: "error" })
                        if (failure.isNotEmpty()) {
                            synchronized(firstError) { if (firstError[0] == null) firstError[0] = "frame $i: $failure" }
                            break
                        }
                        val n = done.incrementAndGet()
                        if (n % 8 == 0 || n == frames) stateFlow.value = stateFlow.value.copy(done = n)
                    }
                }.apply { start() }
            }
            threads.forEach { it.join() }
            firstError[0]?.let { error(it) }
            if (cancelled.get()) return Outcome("Stopped at ${done.get()} of $frames frames", false)
            var wav = ""
            if (info.optLong("audioBytes") > 0) {
                wav = runCatching {
                    val uri = checkNotNull(create(context, folder, "$base.wav")) { "cannot create the WAV" }
                    requireNotNull(resolver.openFileDescriptor(uri, "w")).use { pfd ->
                        RawVideoConvertNative.nativeWav(handle, pfd.fd)
                    }
                }.fold({ if (it.isEmpty()) " + WAV" else " (WAV failed: $it)" }, { " (WAV failed: ${it.message})" })
            }
            android.util.Log.i("RawrRawVideo", "RAW_VIDEO_CONVERTED frames=$frames filled=$filled " +
                "cameraFps=${timeline.optDouble("measuredFps")} truncated=${info.optBoolean("truncated")} wav=$wav")
            val written = dngs(context, clip)
            return Outcome(if (written < frames) "$written of $frames DNGs saved" else "$frames DNGs$wav saved",
                written >= frames && !wav.contains("failed"))
        } finally {
            RawVideoConvertNative.nativeClose(handle)
        }
    }

    internal fun create(context: Context, folder: String, name: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.DISPLAY_NAME, name)
            // Not an image type: thousands of frames would otherwise fill the gallery.
            put(MediaStore.Files.FileColumns.MIME_TYPE, if (name.endsWith(".wav")) "audio/x-wav" else "application/octet-stream")
            put(MediaStore.Files.FileColumns.RELATIVE_PATH, folder)
        }
        return context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
    }

    /**
     * 18 values for the native side - 1 when the recording had distortion correction on and the lens
     * profile carries a model, then its width, height, fx, fy, cx, cy, k[8], outputScale and the raw frame's size.
     */
    private fun distortion(header: JSONObject): DoubleArray {
        val none = DoubleArray(18)
        if (!header.optBoolean("distortionCorrection", false)) return none
        val snapshot = header.optJSONObject("snapshot") ?: return none
        val d = snapshot.optJSONObject("profileDistortion") ?: return none
        val k = d.optJSONArray("k") ?: return none
        if (k.length() < 8) return none
        return doubleArrayOf(1.0, d.optDouble("width", 0.0), d.optDouble("height", 0.0), d.optDouble("fx", 0.0),
            d.optDouble("fy", 0.0), d.optDouble("cx", 0.0), d.optDouble("cy", 0.0)) +
            DoubleArray(8) { k.optDouble(it, 0.0) } +
            doubleArrayOf(d.optDouble("outputScale", 1.0), snapshot.optDouble("rawWidth", 0.0),
                snapshot.optDouble("rawHeight", 0.0))
    }

    internal fun setup(handle: Long, header: JSONObject): String {
        val camera = header.optJSONObject("camera") ?: JSONObject()
        fun matrix(key: String): DoubleArray {
            val a = camera.optJSONArray(key)
            return if (a != null && a.length() == 9) DoubleArray(9) { a.optDouble(it) } else DoubleArray(9) { Double.NaN }
        }
        fun array(a: JSONArray?, n: Int, fallback: Double) = DoubleArray(n) { a?.optDouble(it, fallback) ?: fallback }
        val doubles = matrix("colorMatrix1") + matrix("colorMatrix2") + matrix("forwardMatrix1") +
            matrix("forwardMatrix2") + matrix("calibration1") + matrix("calibration2") +
            array(camera.optJSONArray("blackLevelPattern"), 4, 0.0) +
            doubleArrayOf(camera.optDouble("whiteLevel", 0.0)) +
            array(header.optJSONArray("asShotNeutral"), 3, 1.0) +
            doubleArrayOf(camera.optDouble("focalLengthMm", 0.0), camera.optDouble("aperture", 0.0)) +
            distortion(header)
        val orientation = when (((header.optInt("rotationDegrees") % 360) + 360) % 360) {
            90 -> 6
            180 -> 3
            270 -> 8
            else -> 1
        }
        val ints = intArrayOf(camera.optInt("cfa", 0), orientation, header.optInt("fps", 30),
            camera.optInt("illuminant1", 0), camera.optInt("illuminant2", 0))
        val make = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val strings = arrayOf(make, Build.MODEL, "$make ${Build.MODEL}",
            header.optString("app", "RAWR ${BuildConfig.VERSION_NAME}"))
        return RawVideoConvertNative.nativeSetup(handle, ints, doubles, strings)
    }
}

/** Keeps a RAW video conversion running with the screen off, with its progress. */
class RawVideoConvertService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var watching = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            RawVideoConversion.cancel()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "RAW video conversion", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, notification(RawVideoConversion.state.value),
            if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (wakeLock?.isHeld != true) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rawr:raw_video_convert").apply { acquire(2 * 60 * 60 * 1000L) }
        }
        if (!watching) {
            watching = true
            Thread {
                val manager = getSystemService(NotificationManager::class.java)
                while (watching) {
                    val s = RawVideoConversion.state.value
                    if (s.running) manager.notify(NOTIFICATION, notification(s))
                    Thread.sleep(1000)
                }
            }.start()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        RawVideoConversion.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        watching = false
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(s: RawVideoConversion.State): Notification {
        val cancel = PendingIntent.getService(this, 0, Intent(this, RawVideoConvertService::class.java)
            .setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(com.rawr.camera.R.drawable.ic_notification)
            .setContentTitle("CinemaDNG ${s.done} of ${s.total.coerceAtLeast(1)}")
            .setContentText(s.clip)
            .setProgress(s.total.coerceAtLeast(1), s.done, s.total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Cancel", cancel)
            .build()
    }

    companion object {
        private const val CHANNEL = "rawr_raw_video_convert"
        private const val NOTIFICATION = 4213
        private const val ACTION_CANCEL = "com.rawr.camera.RAW_VIDEO_CONVERT_CANCEL"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RawVideoConvertService::class.java))
        }

        @android.annotation.SuppressLint("ImplicitSamInstance")
        fun stop(context: Context) {
            context.stopService(Intent(context, RawVideoConvertService::class.java))
        }
    }
}

/** jni/RawVideoJni.cpp (video/RawVideoConvert.cpp). */
internal object RawVideoConvertNative {
    init { System.loadLibrary("rawrcam_native") }

    /** Takes ownership of [fd]; 0 when it is not a Rawr RAW video. */
    @JvmStatic external fun nativeOpen(fd: Int): Long
    /** {"frames", "audioBytes", "truncated", "header": {...}}. */
    @JvmStatic external fun nativeInfo(handle: Long): String
    /** ints: cfa, orientation, fps, illuminant1, illuminant2; doubles: 6 matrices (NaN = none), black[4], white,
     *  neutral[3], focal, aperture; strings: make, model, unique model, software. Returns {"outputs", "filled",
     *  "measuredFps"}: the DNG sequence on the recording's frame rate. */
    @JvmStatic external fun nativeSetup(handle: Long, ints: IntArray, doubles: DoubleArray, strings: Array<String>): String
    /**
     * Burst viewer: a frame saved as a photo also gets its 35 mm focal length (0: unknown) and when it was taken. [teleMm]: where the
     * 17 Ultra's tele stood, 75 to 100 mm, for the lens's own focal length and f-number (0: as the camera says).
     */
    @JvmStatic external fun nativeStill(handle: Long, focal35: Int, startedUnixMs: Long, offsetMinutes: Int, teleMm: Double)
    /** "" when written, else the error. [fd] stays open. */
    @JvmStatic external fun nativeDng(handle: Long, index: Int, fd: Int, compressed: Boolean): String
    @JvmStatic external fun nativeWav(handle: Long, fd: Int): String
    /** Burst viewer: [count] frames from [first] merged into one DNG on [fd] (3 stack, 2 trails): "error|report". */
    @JvmStatic external fun nativeMerge(handle: Long, first: Int, count: Int, combine: Int, fd: Int): String
    /** Burst viewer: {width, height, 0xAARRGGBB pixels...} of DNG [index] at 1 pixel per 2^[shift] CFA quads a side. */
    @JvmStatic external fun nativeThumbnail(handle: Long, index: Int, shift: Int): IntArray
    /** X14U long burst: the sequence is the frames as taken (after [nativeSetup]); how many. */
    @JvmStatic external fun nativeEveryFrame(handle: Long): Int
    /** {width, height} of a frame halved [level] times, or empty. */
    @JvmStatic external fun nativePictureSize(handle: Long, index: Int, level: Int): IntArray
    /** Draws it into [bitmap] (ARGB_8888, [nativePictureSize]); "" or why not. */
    @JvmStatic external fun nativePicture(handle: Long, index: Int, level: Int, bitmap: android.graphics.Bitmap): String
    /** [nativeDng] (compressed) with a JPEG preview of [width] x [height]. */
    @JvmStatic external fun nativeDngWithPreview(handle: Long, index: Int, fd: Int, jpeg: ByteArray?, width: Int, height: Int): String
    @JvmStatic external fun nativeClose(handle: Long)
}
