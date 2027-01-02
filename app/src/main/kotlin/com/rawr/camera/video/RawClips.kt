package com.rawr.camera.video

import android.content.Context
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** X14U (Jan 2, 2027): the RAW videos (.rraw in Documents/Rawr RAW) as their own screen shows them. */
object RawClips {
    data class Details(val frames: Int, val fps: Int, val startedAt: Long, val sound: Boolean) {
        val seconds: Double get() = frames / fps.coerceAtLeast(1).toDouble()
    }

    private val reader = RrawReader(everyFrame = false)

    private fun key(clip: RawVideoConversion.Clip) = clip.uri.toString()
    private fun fd(context: Context, clip: RawVideoConversion.Clip): () -> Int = {
        requireNotNull(context.contentResolver.openFileDescriptor(clip.uri, "r")) { "Cannot open ${clip.name}" }.detachFd()
    }

    // What the list shows is kept (Android may clear it): reading a long clip's index takes a moment each time.
    private fun cached(context: Context, clip: RawVideoConversion.Clip, extension: String) =
        File(context.cacheDir, "raw_clips/${clip.uri.lastPathSegment}_${clip.bytes}.$extension")

    fun details(context: Context, clip: RawVideoConversion.Clip): Details? {
        val kept = cached(context, clip, "json")
        runCatching { JSONObject(kept.readText()) }.getOrNull()?.let {
            return Details(it.optInt("frames"), it.optInt("fps", 30), it.optLong("startedAt"), it.optBoolean("sound"))
        }
        val info = reader.info(key(clip), fd(context, clip)) ?: return null
        runCatching {
            kept.parentFile?.mkdirs()
            kept.writeText(JSONObject().put("frames", info.frames).put("fps", info.fps)
                .put("startedAt", info.startedUnixMs).put("sound", info.sound).toString())
        }
        return Details(info.frames, info.fps, info.startedUnixMs, info.sound)
    }

    fun thumbnail(context: Context, clip: RawVideoConversion.Clip): File? {
        val kept = cached(context, clip, "jpg")
        if (kept.length() > 0) return kept
        val bitmap = picture(context, clip, 0, 500) ?: return null
        return runCatching {
            kept.parentFile?.mkdirs()
            kept.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            kept
        }.getOrNull().also { bitmap.recycle() }
    }

    fun picture(context: Context, clip: RawVideoConversion.Clip, index: Int, want: Int): Bitmap? =
        reader.picture(key(clip), fd(context, clip), index, want)

    /** Frame [index] as a DNG in Rawr's own storage, for Develop (lent to other apps by FileProvider). */
    fun frameDng(context: Context, clip: RawVideoConversion.Clip, index: Int): File? {
        val dir = File(context.filesDir, "raw_frames").apply { mkdirs() }
        val out = File(dir, "%s_%06d.dng".format(Locale.US, clip.name.removeSuffix(".rraw"), index + 1))
        if (out.length() > 0) return out
        val part = File(dir, "${out.name}.part")
        val error = runCatching {
            ParcelFileDescriptor.open(part, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                ParcelFileDescriptor.MODE_READ_WRITE).use { reader.writeDng(key(clip), fd(context, clip), index, it.fd) }
        }.getOrElse { it.message ?: "error" }
        if (error.isEmpty() && part.renameTo(out)) return out
        android.util.Log.w("RawrRawVideo", "RAW_FRAME_DNG ${out.name} $error")
        part.delete()
        return null
    }

    /** Frames taken out for Develop stay a week. */
    fun cleanup(context: Context) {
        val limit = System.currentTimeMillis() - 7 * 86_400_000L
        File(context.filesDir, "raw_frames").listFiles()?.filter { it.lastModified() < limit }?.forEach { it.delete() }
    }

    /** Deletes the .rraw files (not their DNG folders); how many went. */
    fun delete(context: Context, clips: List<RawVideoConversion.Clip>): Int = clips.count { clip ->
        reader.release { it == key(clip) }
        val gone = runCatching { context.contentResolver.delete(clip.uri, null, null) > 0 }.getOrDefault(false)
        if (gone) listOf("json", "jpg").forEach { cached(context, clip, it).delete() }
        gone
    }

    fun freeBytes(): Long = runCatching { android.os.Environment.getExternalStorageDirectory().usableSpace }.getOrDefault(0L)

    /** What a conversion writes: the same compressed frames, or two bytes for each of the 12.6 million pixels. */
    fun needed(bytes: Long, frames: Int, compressed: Boolean): Long = if (compressed) bytes else frames * 4096L * 3072L * 2L

    /** "0:31", with [tenths] "0:31.4". */
    fun clock(seconds: Double, tenths: Boolean = false): String {
        if (!tenths) return "%d:%02d".format(Locale.US, seconds.toInt() / 60, seconds.toInt() % 60)
        val t = Math.round(seconds * 10)
        return "%d:%02d.%d".format(Locale.US, t / 600, t / 10 % 60, t % 10)
    }

    /** One picture in the strip for this many frames: at most sixty for a whole clip. */
    fun stripStep(frames: Int): Int = ((frames + 59) / 60).coerceAtLeast(1)
}
