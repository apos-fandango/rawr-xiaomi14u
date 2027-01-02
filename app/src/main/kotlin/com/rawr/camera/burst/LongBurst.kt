package com.rawr.camera.burst

import android.content.Context
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import com.rawr.camera.video.RrawReader
import java.io.File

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

/** X14U (Jan 2, 2027): a long burst's file and what comes out of it. */
object LongBurst {
    const val EXTENSION = "rraw"
    /** A frame's own number, as in a burst of files: "BURST_…_012.dng". */
    fun dngName(rraw: File, number: Int) = "%s_%03d.dng".format(java.util.Locale.US, rraw.nameWithoutExtension, number)

    fun file(dir: File) = File(dir, "${dir.name}.$EXTENSION")

    fun frames(rraw: File, count: Int): List<BurstFrame> {
        val each = (rraw.length() / count.coerceAtLeast(1)).coerceAtLeast(1L)
        return List(count) { BurstFrame(it + 1, null, PackedFrame(rraw, it + 1, each)) }
    }

    private val reader = RrawReader(everyFrame = true)
    private fun fd(rraw: File): () -> Int = { ParcelFileDescriptor.open(rraw, ParcelFileDescriptor.MODE_READ_ONLY).detachFd() }

    /** Before its file goes. */
    fun release(dir: File) = reader.release { File(it).parentFile?.path == dir.path }

    /** Frames in the file (for one whose manifest was never written). */
    fun count(rraw: File): Int = reader.info(rraw.path, fd(rraw))?.frames ?: 0

    /** The frame upright, its longest side at least [want] where it has that many pixels. */
    fun decode(frame: PackedFrame, want: Int): Bitmap? = reader.picture(frame.rraw.path, fd(frame.rraw), frame.number - 1, want)

    /** The frame as a DNG on [out]; "" or why not. */
    fun writeDng(frame: PackedFrame, out: Int): String = reader.writeDng(frame.rraw.path, fd(frame.rraw), frame.number - 1, out)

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
