package com.rawr.camera.burst

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.ParcelFileDescriptor
import com.rawr.camera.video.RawVideoConversion
import com.rawr.camera.video.RawVideoConvertNative
import org.json.JSONObject
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * X14U (Jan 2, 2027): one frame of a long burst, standing where its DNG would be. A long burst is one .rraw (RAW video's
 * lossless file, from Paulo Gonçalves' 17U fork), not a DNG a frame: 300 DNGs written at 30 fps are more than the
 * phone's file system keeps up with. The viewer, the video export and the stacks go on working with files;
 * [BurstStore.decode] draws this one from the .rraw, and [LongBurst.real] writes it out where a real DNG is needed.
 */
class PackedFrame(val rraw: File, val number: Int, private val bytes: Long) :
    File(rraw.parentFile, LongBurst.dngName(rraw, number)) {
    override fun exists() = rraw.exists()
    override fun length() = bytes
    override fun lastModified() = rraw.lastModified()
}

/** X14U (Jan 2, 2027): reads long bursts (native video/RawVideoConvert.cpp, RawVideoPicture.cpp). */
object LongBurst {
    const val EXTENSION = "rraw"
    /** A frame's own number, as in a burst of files: "BURST_…_012.dng". */
    fun dngName(rraw: File, number: Int) = "%s_%03d.dng".format(java.util.Locale.US, rraw.nameWithoutExtension, number)

    fun file(dir: File) = File(dir, "${dir.name}.$EXTENSION")

    fun frames(rraw: File, count: Int): List<BurstFrame> {
        val each = (rraw.length() / count.coerceAtLeast(1)).coerceAtLeast(1L)
        return List(count) { BurstFrame(it + 1, null, PackedFrame(rraw, it + 1, each)) }
    }

    /**
     * How far a [longSide] is halved for a picture of at least [want] pixels a side: 0 = every pixel (also when more is
     * asked for than there is), at most 5 times.
     */
    fun level(longSide: Int, want: Int): Int {
        var level = 0
        while (level < 5 && (longSide shr (level + 1)) >= want) level++
        return level
    }

    // The burst looked at last stays open (opening reads its index). Many read at once; another burst waits for them.
    private val lock = ReentrantReadWriteLock()
    private var openPath: String? = null
    private var handle = 0L
    private var count = 0
    private var rotation = 0
    private var startedUnixMs = 0L

    private fun <T> use(rraw: File, work: () -> T): T? {
        repeat(4) {
            lock.read { if (handle != 0L && openPath == rraw.path) return work() }
            if (!lock.write { handle != 0L && openPath == rraw.path || open(rraw) }) return null
        }
        return null
    }

    private fun open(rraw: File): Boolean {
        closeLocked()
        val fd = runCatching { ParcelFileDescriptor.open(rraw, ParcelFileDescriptor.MODE_READ_ONLY).detachFd() }.getOrNull()
            ?: return false
        val opened = RawVideoConvertNative.nativeOpen(fd)
        if (opened == 0L) return false
        val header = runCatching { JSONObject(RawVideoConvertNative.nativeInfo(opened)).optJSONObject("header") }.getOrNull()
            ?: JSONObject()
        RawVideoConversion.setup(opened, header)
        startedUnixMs = header.optLong("startedUnixMs")
        RawVideoConvertNative.nativeStill(opened, header.optInt("focal35"), startedUnixMs,
            java.util.TimeZone.getDefault().getOffset(startedUnixMs) / 60_000, 0.0)
        count = RawVideoConvertNative.nativeEveryFrame(opened)
        rotation = ((header.optInt("rotationDegrees") % 360) + 360) % 360
        handle = opened
        openPath = rraw.path
        return true
    }

    private fun closeLocked() {
        if (handle != 0L) RawVideoConvertNative.nativeClose(handle)
        handle = 0L
        openPath = null
    }

    /** Before its file goes. */
    fun release(dir: File) = lock.write { if (openPath?.let { File(it).parentFile?.path } == dir.path) closeLocked() }

    /** Frames in the file (for one whose manifest was never written). */
    fun count(rraw: File): Int = use(rraw) { count } ?: 0

    /** The frame upright, its longest side at least [want] where it has that many pixels. */
    fun decode(frame: PackedFrame, want: Int): Bitmap? = use(frame.rraw) {
        val full = RawVideoConvertNative.nativePictureSize(handle, frame.number - 1, 0)
        if (full.size != 2) null
        else draw(frame, level(maxOf(full[0], full[1]), want))?.let { bitmap ->
            if (rotation == 0) bitmap
            else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                Matrix().apply { setRotate(rotation.toFloat()) }, true).also { if (it !== bitmap) bitmap.recycle() }
        }
    }

    private fun draw(frame: PackedFrame, level: Int): Bitmap? {
        val size = RawVideoConvertNative.nativePictureSize(handle, frame.number - 1, level)
        if (size.size != 2) return null
        val bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
        val error = RawVideoConvertNative.nativePicture(handle, frame.number - 1, level, bitmap)
        if (error.isEmpty()) return bitmap
        android.util.Log.w("RawrBurst", "LONG_BURST_PICTURE frame=${frame.number} level=$level $error")
        bitmap.recycle()
        return null
    }

    /** The frame as a DNG (as the camera sent it, with a small preview for galleries) on [fd]; "" or why not. */
    fun writeDng(frame: PackedFrame, fd: Int): String = use(frame.rraw) {
        val preview = draw(frame, 3)
        val jpeg = preview?.let { p -> java.io.ByteArrayOutputStream().also { p.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray() }
        RawVideoConvertNative.nativeDngWithPreview(handle, frame.number - 1, fd, jpeg, preview?.width ?: 0, preview?.height ?: 0)
            .also { preview?.recycle() }
    } ?: "the burst can't be read"

    /** [file] itself, or for a frame inside a long burst its DNG in [dir], written now; null when that fails. */
    fun real(file: File, dir: File): File? {
        if (file !is PackedFrame) return file
        val out = File(dir, file.name)
        if (out.length() > 0) return out
        dir.mkdirs()
        val part = File(dir, "${file.name}.part")
        val error = runCatching {
            ParcelFileDescriptor.open(part, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                ParcelFileDescriptor.MODE_READ_WRITE).use { writeDng(file, it.fd) }
        }.getOrElse { it.message ?: "error" }
        if (error.isEmpty() && part.renameTo(out)) return out
        android.util.Log.w("RawrBurst", "LONG_BURST_DNG frame=${file.number} $error")
        part.delete()
        return null
    }

    /** A small JPEG of [frame] for the camera's gallery button (it takes files), in the app's cache. */
    fun cover(context: Context, frame: PackedFrame): File? {
        val out = File(context.cacheDir, "burst_playback/${frame.rraw.nameWithoutExtension}/cover_${frame.number}.jpg")
        if (out.length() > 0) return out
        val bitmap = decode(frame, 360) ?: return null
        return runCatching {
            out.parentFile?.mkdirs()
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            out
        }.getOrNull().also { bitmap.recycle() }
    }

    /** Where a frame taken out for Develop stays (lent to other apps by FileProvider; gone with the burst). */
    fun developDir(rraw: File) = File(rraw.parentFile, "develop")

    /**
     * Keeps only [numbers]: they become DNG files and the .rraw goes, which is what frees the space. Returns "" or why
     * nothing was changed.
     */
    fun keepOnly(info: BurstInfo, numbers: Set<Int>, progress: (Int, Int) -> Boolean): String {
        val packed = info.frames.filter { it.number in numbers }.mapNotNull { it.dng as? PackedFrame }
        val rraw = packed.firstOrNull()?.rraw ?: return "Nothing to keep"
        val dir = rraw.parentFile ?: return "The burst can't be read"
        if (dir.usableSpace < packed.sumOf { it.length() } * 11 / 10 + 500_000_000L) return "Not enough free storage to keep that many"
        val staging = File(dir, "keep")
        staging.deleteRecursively()
        packed.forEachIndexed { i, frame ->
            val failed = if (real(frame, staging) == null) "Couldn't write the frames, nothing deleted"
                else if (!progress(i + 1, packed.size)) "Stopped, nothing deleted" else null
            if (failed != null) {
                staging.deleteRecursively()
                return failed
            }
        }
        // Every kept frame is written: now the whole file can go.
        staging.listFiles().orEmpty().forEach { it.renameTo(File(dir, it.name)) }
        staging.deleteRecursively()
        release(dir)
        rraw.delete()
        return ""
    }
}
