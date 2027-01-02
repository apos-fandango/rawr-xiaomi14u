package com.rawr.camera.video

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.ColorSpaceTransform
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import com.rawr.camera.BuildConfig
import com.rawr.camera.integration.RawPreviewCoordinator
import com.rawr.camera.storage.CaptureFileNames
import com.rawr.camera.storage.CaptureTime
import org.json.JSONArray
import org.json.JSONObject

/**
 * X14U (Jan 2, 2027): RAW video, from Paulo Gonçalves' 17U fork (utalpt/rawr xiaomi-17u). The camera's RAW frames - the same
 * the viewfinder develops, so the whole sensor readout - are compressed losslessly (LJ92, as in CinemaDNG) and written with
 * the microphone's PCM to one .rraw file (native video/RawVideoWriter), in Documents/Rawr RAW. The header carries what a DNG
 * needs: CFA, black and white levels, colour matrices, the white balance at the start. No HEVC is recorded alongside.
 * Left out here: his camera monitor under the viewfinder (ours keeps developing the RAW), the Gyroflow log.
 */
class RawVideoRecorder(private val context: Context, private val preview: RawPreviewCoordinator) : VideoRecording {
    private var uri: Uri? = null
    private var target: java.io.File? = null
    private var running = false
    /** Frames in the file, once closed. */
    var written = 0
        private set
    private var audio: AudioRecord? = null
    private var audioThread: Thread? = null
    @Volatile private var audioOn = false
    override val isRecording: Boolean get() = running
    override val outputUri: Uri? get() = uri

    /**
     * [burstFrames]: a short .rraw without sound, that many frames at the camera's [fps] / [burstEvery], with Photo's own
     * viewfinder left on; 0 = a RAW video. [burstIntervalMs]: milliseconds between them (0 = at a frame rate).
     * [file]: into this file of Rawr's own storage (a long burst) instead of Documents/Rawr RAW; the 30 fps it needs stay
     * on then, since Burst holds them while long bursts are chosen.
     */
    @Synchronized fun start(fps: Int, deviceRotationDegrees: Int, muted: Boolean = false, distortionCorrection: Boolean = false,
                            burstFrames: Int = 0, burstEvery: Int = 1, burstIntervalMs: Int = 0, file: java.io.File? = null) {
        check(!running) { "Video recording already active" }
        val rotation = preview.videoRotationDegrees(deviceRotationDegrees)
        check(rotation >= 0) { "Camera orientation is not ready for recording" }
        // A burst: what its frames can take at most (16 bits a sample never happens; ~12 MB is the largest seen).
        check(freeBytes() >= if (file != null) MIN_FREE_BYTES + burstFrames * 13_000_000L else MIN_FREE_BYTES * 2) {
            if (file != null) "Not enough free storage for a long burst" else "Not enough free storage for RAW video"
        }
        check(preview.beginVideoFps(fps)) { "RAW camera could not lock $fps fps" }
        val chosen = fps
        try {
            val snapshot = JSONObject(preview.cameraControlSnapshot())
            val rawWidth = snapshot.optInt("rawWidth")
            val rawHeight = snapshot.optInt("rawHeight")
            check(rawWidth > 0 && rawHeight > 0) { "RAW stream size unknown" }
            check(file == null || rawWidth.toLong() * rawHeight <= 16_000_000L) { "Long bursts need the 12 MP RAW" }
            val captureTime = CaptureTime.snapshot()
            val burst = burstFrames > 0
            val name = CaptureFileNames.baseName(captureTime) + (if (burst) "_BURST" else "") + ".rraw"
            val values = ContentValues().apply {
                put(MediaStore.Files.FileColumns.DISPLAY_NAME, name)
                put(MediaStore.Files.FileColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, "Documents/Rawr RAW")
                put(MediaStore.Files.FileColumns.IS_PENDING, 1)
            }
            target = file
            if (file == null) uri = checkNotNull(context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)) {
                "Could not create $name in Documents/Rawr RAW"
            }
            val fd = if (file != null) {
                file.parentFile?.mkdirs()
                android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_CREATE or
                    android.os.ParcelFileDescriptor.MODE_TRUNCATE or android.os.ParcelFileDescriptor.MODE_READ_WRITE).detachFd()
            } else requireNotNull(context.contentResolver.openFileDescriptor(requireNotNull(uri), "rw")).use { it.detachFd() }
            val header = header(snapshot, chosen, rotation, captureTime.wallClockUnixMillis)
            // Settings > Video's lens correction: the CinemaDNGs then carry the lens profile's distortion (WarpRectilinear).
            header.put("distortionCorrection", distortionCorrection)
            if (burst) {
                header.put("fps", (chosen / burstEvery.coerceAtLeast(1)).coerceAtLeast(1))
                header.put("burstFrames", burstFrames)
                if (burstIntervalMs > 0) header.put("burstIntervalMs", burstIntervalMs)
            }
            // The largest frame: 16 bits per pixel (a RAW10 stream needs less). The recorded area: RawVideoArea.
            val area = RawVideoArea.of(snapshot, chosen)
            header.put("area", JSONObject().put("x", area.x).put("width", area.width).put("rows", area.rows))
            // the raw-frame area the lens shading maps in the META records span (the image: the whole
            // width, the rows above the mode's padding).
            header.put("shadingMapArea", JSONObject().put("x", 0).put("y", 0).put("width", rawWidth).put("height", area.rows))
            // A burst is over in seconds and shares the memory with Photo (the user's 943 frames never had more than 5 waiting).
            RawVideoNative.nativeQueueMb(if (burst) 1024 else 0)
            check(RawVideoNative.nativeStart(fd, header.toString(), rawWidth.toLong() * rawHeight * 2, chosen,
                    area.rows, area.width, area.x)) {
                "RAW writer did not start"
            }
            running = true
            if (burst) RawVideoNative.nativeBurst(burstEvery.coerceAtLeast(1), burstFrames)
            if (!burst) {
                if (!muted) startAudio()
                // Why a file has no sound (the user's first take, Jan 2, had none and the log didn't say).
                android.util.Log.i("RawrRawVideo", "RAW_VIDEO_SOUND " + when {
                    muted -> "off: muted in Settings or with the microphone key"
                    audio == null -> "off: the microphone could not be opened"
                    else -> "on"
                })
            }
            android.util.Log.i("RawrRawVideo",
                "RAW video $rawWidth x $rawHeight at $chosen fps, area ${area.width}x${area.rows} from column ${area.x} -> $name ${thermal()}")
        } catch (error: Throwable) {
            if (file == null) runCatching { preview.endVideoFps() }
            file?.delete()
            file?.parentFile?.delete()  // the burst's folder, if it is empty
            uri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            uri = null
            throw error
        }
    }

    private fun header(snapshot: JSONObject, fps: Int, rotation: Int, wallMs: Long) =
        JSONObject().apply {
            put("format", "Rawr RAW video 1 (LJ92 tiles)")
            put("app", "RAWR ${BuildConfig.VERSION_NAME}")
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("startedUnixMs", wallMs)
            put("fps", fps)
            put("rotationDegrees", rotation)
            put("audio", JSONObject().put("rate", AUDIO_RATE).put("channels", 2).put("bits", 16))
            val cameraId = snapshot.optString("cameraId")
            put("cameraId", cameraId)
            runCatching { put("camera", characteristics(cameraId)) }
            // White balance at the start (the viewfinder's auto WB gains): AsShotNeutral = 1 / gain, G = 1.
            val r = snapshot.optDouble("autoWbGainR", 0.0)
            val g = snapshot.optDouble("autoWbGainG", 0.0)
            val b = snapshot.optDouble("autoWbGainB", 0.0)
            if (r > 0 && g > 0 && b > 0) put("asShotNeutral", JSONArray().put(g / r).put(1.0).put(g / b))
            put("snapshot", snapshot)
        }

    private fun characteristics(cameraId: String): JSONObject {
        val c = context.getSystemService(CameraManager::class.java).getCameraCharacteristics(cameraId)
        fun m(t: ColorSpaceTransform?) = t?.let { x ->
            JSONArray().apply { for (row in 0..2) for (col in 0..2) put(x.getElement(col, row).toDouble()) }
        }
        return JSONObject().apply {
            c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)?.let { put("cfa", it) }
            c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p ->
                put("blackLevelPattern", JSONArray().apply { for (y in 0..1) for (x in 0..1) put(p.getOffsetForIndex(x, y)) })
            }
            c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)?.let { put("whiteLevel", it) }
            c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)?.let { put("illuminant1", it) }
            c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.let { put("illuminant2", it.toInt()) }
            m(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1))?.let { put("colorMatrix1", it) }
            m(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2))?.let { put("colorMatrix2", it) }
            m(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1))?.let { put("forwardMatrix1", it) }
            m(c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2))?.let { put("forwardMatrix2", it) }
            m(c.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1))?.let { put("calibration1", it) }
            m(c.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2))?.let { put("calibration2", it) }
            c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.let { put("focalLengthMm", it.toDouble()) }
            c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull()?.let { put("aperture", it.toDouble()) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudio() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val min = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return
        val record = runCatching {
            AudioRecord(MediaRecorder.AudioSource.CAMCORDER, AUDIO_RATE, AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK_BYTES * 4))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED } ?: return
        audio = record
        audioOn = true
        record.startRecording()
        audioThread = Thread({
            val buffer = ByteArray(CHUNK_BYTES)
            // a chunk is stamped with the time its first sample was recorded, counted in samples from
            // the first one (boot time, as the sensor's). It was stamped with the time it was handed over, which comes
            // in fits and starts (a 30 Nov .rraw: 123 chunks of 20 ms up to ~50 ms out of place, none lost), and a
            // reader that places chunks by their stamps (Klipp 0.23's 8 ms rule) cut and padded the sound. Chunks are
            // moved later only when sound was really lost: the hand-over falling LOST_NS further behind than it began.
            val stamp = android.media.AudioTimestamp()
            var frames = 0L
            var startNs = 0L
            var firstLagNs = 0L
            var recorderClock = false
            var worstLagNs = 0L
            var losses = 0
            while (audioOn) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) continue
                val read = n / 4
                val arrivedNs = SystemClock.elapsedRealtimeNanos() - read * 1_000_000_000L / AUDIO_RATE
                if (startNs == 0L) {
                    val known = runCatching {
                        record.getTimestamp(stamp, android.media.AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS
                    }.getOrDefault(false) && stamp.nanoTime > 0L
                    val recordedNs = if (known) stamp.nanoTime - stamp.framePosition * 1_000_000_000L / AUDIO_RATE else 0L
                    // The recorder's own clock when it is believable (within half a second of the hand-over).
                    recorderClock = known && kotlin.math.abs(arrivedNs - recordedNs) < 500_000_000L
                    startNs = if (recorderClock) recordedNs else arrivedNs
                    firstLagNs = arrivedNs - startNs
                }
                var atNs = startNs + frames * 1_000_000_000L / AUDIO_RATE
                val lostNs = arrivedNs - atNs - firstLagNs
                if (lostNs > LOST_NS) {
                    startNs += lostNs
                    atNs += lostNs
                    losses++
                } else if (lostNs > worstLagNs) worstLagNs = lostNs
                RawVideoNative.nativeAudio(buffer, n, atNs)
                frames += read
            }
            android.util.Log.i("RawVideo", "RAW_AUDIO_STAMPS frames=$frames clock=${if (recorderClock) "recorder" else "arrival"} " +
                "firstLagMs=${firstLagNs / 1_000_000} worstLateMs=${worstLagNs / 1_000_000} losses=$losses")
        }, "RawVideoAudio").apply { start() }
    }

    private fun stopAudio() {
        audioOn = false
        runCatching { audio?.stop() }
        runCatching { audioThread?.join(1000) }
        runCatching { audio?.release() }
        audio = null
        audioThread = null
    }

    @Synchronized override fun stats(): JSONObject = runCatching { JSONObject(RawVideoNative.nativeStats()) }
        .getOrDefault(JSONObject()).apply {
            // X14U: stops (and saves) while there is still room to finish the file.
            if (running && freeBytes() < MIN_FREE_BYTES) put("failure", "Storage is nearly full")
        }

    private fun freeBytes(): Long = runCatching { android.os.Environment.getExternalStorageDirectory().usableSpace }
        .getOrDefault(Long.MAX_VALUE)

    override fun journalSnapshot() = Unit

    @Synchronized override fun close() {
        if (!running) return
        running = false
        stopAudio()
        val result = runCatching { JSONObject(RawVideoNative.nativeStop()) }.getOrDefault(JSONObject())
        val line = "RAW video stopped: $result ${thermal()}"
        android.util.Log.i("RawrRawVideo", line)
        keepLine((if (target != null) "burst " else "clip ") + line)
        written = result.optJSONObject("stats")?.optInt("written") ?: 0
        if (target == null) runCatching { preview.endVideoFps() }
        val saved = uri
        if (saved != null) {
            runCatching {
                context.contentResolver.update(saved,
                    ContentValues().apply { put(MediaStore.Files.FileColumns.IS_PENDING, 0) }, null, null)
            }
        }
        check(result.optBoolean("ok")) {
            "RAW recording failed: ${result.optJSONObject("stats")?.optString("failure")}"
        }
    }

    /**
     * X14U (Jan 2): the last recordings' numbers in a file of their own, which Export Diagnostic Bundle includes: other
     * apps' lines push ours out of Android's log within minutes (the user's first long burst left none).
     */
    private fun keepLine(line: String) {
        runCatching {
            val log = java.io.File(context.filesDir, LOG_FILE)
            val kept = if (log.exists()) log.readLines().takeLast(LOG_LINES - 1) else emptyList()
            val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
            log.writeText((kept + "$time $line").joinToString("\n", postfix = "\n"))
        }.onFailure { android.util.Log.w("RawrRawVideo", "log file: $it") }
    }

    /** Heat at the start and end of a recording (status 0 none .. 6 shutdown; headroom 1.0 = throttling). */
    private fun thermal(): String = runCatching {
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        "thermalStatus=${pm.currentThermalStatus} headroom=%.2f".format(pm.getThermalHeadroom(0))
    }.getOrDefault("")

    companion object {
        const val LOG_FILE = "rawr_rawvideo_log.txt"
        private const val LOG_LINES = 40
        private const val AUDIO_RATE = 48_000
        private const val MIN_FREE_BYTES = 2_000_000_000L
        /** Sound counted as lost once its hand-over is this much later than its place by the sample count. */
        private const val LOST_NS = 200_000_000L
        private const val CHUNK_BYTES = 48_000 / 50 * 4  // 20 ms of stereo 16-bit
    }
}

/** The area RAW video records: the whole frame; columns a multiple of 4 (whole RAW10 groups, same CFA phase). */
internal data class RawVideoArea(val x: Int, val width: Int, val rows: Int) {
    companion object {
        fun of(snapshot: JSONObject, fps: Int): RawVideoArea {
            val rawHeight = snapshot.optInt("rawHeight")
            val rows = snapshot.optInt(if (fps > 30) "keptRowsEndHighFps" else "keptRowsEnd").takeIf { it in 1..rawHeight } ?: rawHeight
            return RawVideoArea(0, snapshot.optInt("rawWidth") and -4, rows)
        }
    }
}

/** jni/RawVideoJni.cpp. */
internal object RawVideoNative {
    init { System.loadLibrary("rawrcam_native") }

    /** [imageWidth] columns from [imageX] (a centred crop, e.g. 4:3 at 60 fps as the other codecs) of [imageRows]. */
    @JvmStatic external fun nativeStart(fd: Int, header: String, maxFrameBytes: Long, fps: Int, imageRows: Int,
                                        imageWidth: Int, imageX: Int): Boolean
    @JvmStatic external fun nativeAudio(pcm: ByteArray, bytes: Int, timestampNs: Long)
    /** The RAW viewfinder is under the monitor: fewer frames for it (metering only). */
    @JvmStatic external fun nativeViewfinderHidden()
    /** Photo's BURST drive: keep 1 camera frame in [every], [maxFrames] at most. */
    @JvmStatic external fun nativeBurst(every: Int, maxFrames: Int)
    /** X14U: the next recording's frame queue in MB (0 = RAW video's own 2 GB). */
    @JvmStatic external fun nativeQueueMb(mb: Int)
    @JvmStatic external fun nativeStop(): String
    @JvmStatic external fun nativeStats(): String
}
