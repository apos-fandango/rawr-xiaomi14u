package com.rawr.camera.video

import android.graphics.Bitmap
import android.graphics.Matrix
import org.json.JSONObject
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * X14U (Jan 2, 2027): pictures and DNGs out of .rraw files (RAW videos and long bursts; native video/RawVideoConvert.cpp,
 * RawVideoPicture.cpp). The file looked at last stays open, since opening one reads its whole index. Many threads read at
 * once; a switch to another file waits for them. [everyFrame]: the frames as they were taken (a burst); else the
 * recording's own time line, a missed frame filled with the one before (as the CinemaDNGs).
 */
internal class RrawReader(private val everyFrame: Boolean) {
    data class Info(val frames: Int, val fps: Int, val startedUnixMs: Long, val sound: Boolean)

    private val lock = ReentrantReadWriteLock()
    private var key: String? = null
    private var handle = 0L
    private var rotation = 0
    private var info = Info(0, 30, 0L, false)

    /** [work] with [file] open ([fd] gives a descriptor to keep); null when it can't be read. */
    private fun <T> use(file: String, fd: () -> Int, work: () -> T): T? {
        repeat(4) {
            lock.read { if (handle != 0L && key == file) return work() }
            if (!lock.write { (handle != 0L && key == file) || open(file, fd) }) return null
        }
        return null
    }

    private fun open(file: String, fd: () -> Int): Boolean {
        closeLocked()
        val opened = runCatching { RawVideoConvertNative.nativeOpen(fd()) }.getOrDefault(0L)
        if (opened == 0L) return false
        val said = runCatching { JSONObject(RawVideoConvertNative.nativeInfo(opened)) }.getOrDefault(JSONObject())
        val header = said.optJSONObject("header") ?: JSONObject()
        val timeline = runCatching { JSONObject(RawVideoConversion.setup(opened, header)) }.getOrDefault(JSONObject())
        val started = header.optLong("startedUnixMs")
        RawVideoConvertNative.nativeStill(opened, header.optInt("focal35"), started,
            java.util.TimeZone.getDefault().getOffset(started) / 60_000, 0.0)
        val frames = if (everyFrame) RawVideoConvertNative.nativeEveryFrame(opened)
            else timeline.optInt("outputs", said.optInt("frames"))
        rotation = ((header.optInt("rotationDegrees") % 360) + 360) % 360
        info = Info(frames, header.optInt("fps", 30).coerceAtLeast(1), started, said.optLong("audioBytes") > 0)
        handle = opened
        key = file
        return true
    }

    private fun closeLocked() {
        if (handle != 0L) RawVideoConvertNative.nativeClose(handle)
        handle = 0L
        key = null
    }

    /** Lets go of the open file if [which] says so (before it is deleted). */
    fun release(which: (String) -> Boolean) = lock.write { if (key?.let(which) == true) closeLocked() }

    fun info(file: String, fd: () -> Int): Info? = use(file, fd) { info }

    /** Frame [index] (from 0) upright, its longest side at least [want] where it has that many pixels. */
    fun picture(file: String, fd: () -> Int, index: Int, want: Int): Bitmap? = use(file, fd) {
        val full = RawVideoConvertNative.nativePictureSize(handle, index, 0)
        if (full.size != 2) null
        else draw(index, level(maxOf(full[0], full[1]), want))?.let { bitmap ->
            if (rotation == 0) bitmap
            else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                Matrix().apply { setRotate(rotation.toFloat()) }, true).also { if (it !== bitmap) bitmap.recycle() }
        }
    }

    private fun draw(index: Int, level: Int): Bitmap? {
        val size = RawVideoConvertNative.nativePictureSize(handle, index, level)
        if (size.size != 2) return null
        val bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
        val error = RawVideoConvertNative.nativePicture(handle, index, level, bitmap)
        if (error.isEmpty()) return bitmap
        android.util.Log.w("RawrRawVideo", "RRAW_PICTURE frame=$index level=$level $error")
        bitmap.recycle()
        return null
    }

    /** The frame as a DNG (as the camera sent it, with a small preview for galleries) on [out]; "" or why not. */
    fun writeDng(file: String, fd: () -> Int, index: Int, out: Int): String = use(file, fd) {
        val preview = draw(index, 3)
        val jpeg = preview?.let { p -> java.io.ByteArrayOutputStream().also { p.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray() }
        RawVideoConvertNative.nativeDngWithPreview(handle, index, out, jpeg, preview?.width ?: 0, preview?.height ?: 0)
            .also { preview?.recycle() }
    } ?: "the file can't be read"

    companion object {
        /**
         * How often a [longSide] is halved for a picture of at least [want] pixels a side: 0 = every pixel (also when more
         * is asked for than there is), at most 5 times.
         */
        fun level(longSide: Int, want: Int): Int {
            var level = 0
            while (level < 5 && (longSide shr (level + 1)) >= want) level++
            return level
        }
    }
}
