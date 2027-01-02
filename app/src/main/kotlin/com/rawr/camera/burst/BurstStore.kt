package com.rawr.camera.burst

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File

/** Dec 18 (user): a run says what it is: its label, its stacks and where its exports go. */
enum class RunKind(val id: String, val label: String) {
    Burst("burst", "BURST"), Timed("timed", "TIMED"), StarTrails("trails", "STAR TRAILS"), Astro("astro", "ASTRO");
    companion object {
        fun of(id: String?, folder: String, intervalS: Int): RunKind = entries.firstOrNull { it.id == id && it != Timed }
            // Runs written before Dec 18 say "timed"; Night's STAR TRAILS runs are named TRAILS_…
            ?: if (folder.startsWith("TRAILS_")) StarTrails else if (folder.startsWith("ASTRO_")) Astro
            else if (intervalS > 0 || id == "timed") Timed else Burst
    }
}

/** One frame of a burst: its file number (time order; pre-capture frames first) and its files. */
data class BurstFrame(val number: Int, val jpeg: File?, val dng: File?) {
    /** The file to look at (JPEG when there is one). */
    val view: File? get() = jpeg?.takeIf { it.length() > 0 } ?: dng?.takeIf { it.length() > 0 }
}

/** A burst in Rawr's private storage (files/burst_frames/<folder>/) with what its manifest says. */
data class BurstInfo(
    val folder: String,
    val startedAt: Long,
    val fps: Int,
    val preFrames: Int,
    /** File number of the frame at the press. */
    val pressNumber: Int,
    /** File number of the cover (the press frame unless changed). */
    val cover: Int,
    val format: String,
    /** Days the DNGs stay (0 = kept). */
    val rawKeepDays: Int,
    val frames: List<BurstFrame>,
    /** A timed burst (intervalometer) run: seconds between its photos; 0 for a burst. */
    val intervalS: Int = 0,
    /** Dec 13: an exposure bracket set: each frame's EV from the meter, in file order (null: not a bracket set). */
    val bracketEvs: List<Double>? = null,
    /** Dec 13: a bracket set taken as Tripod (OIS off), else Handheld. */
    val bracketTripod: Boolean = true,
    /** Dec 18 (user): what made the run: Burst, Timed (Burst's intervalometer), or Night's STAR TRAILS / ASTRO. */
    val kind: RunKind = if (intervalS > 0) RunKind.Timed else RunKind.Burst,
    /** Dec 18: a night run's frame exposure in seconds (0 = unknown; then the frames' EXIF tells). */
    val frameS: Double = 0.0,
    /** Jan 2, 2027: a long burst's one file (its frames' DNGs are [PackedFrame]s); null for a burst of files. */
    val packed: File? = null
) {
    val isTimed: Boolean get() = intervalS > 0
    /** Astro's own runs (STAR TRAILS, STARS): their exports go to DCIM/Rawr Astro (DCIM/Rawr Night before Dec 23). */
    val isNight: Boolean get() = kind == RunKind.StarTrails || kind == RunKind.Astro
    val isBracket: Boolean get() = bracketEvs != null
    val coverFrame: BurstFrame? get() = frames.firstOrNull { it.number == cover } ?: frames.firstOrNull()
    val lengthSeconds: Float get() = if (fps > 0) frames.size / fps.toFloat() else 0f
    /** Whole days left before the DNGs go (null = kept, or none). */
    fun rawDaysLeft(now: Long = System.currentTimeMillis()): Int? {
        if (rawKeepDays <= 0 || frames.none { it.dng != null }) return null
        val left = startedAt + rawKeepDays * 86_400_000L - now
        return ((left + 86_399_999L) / 86_400_000L).toInt().coerceAtLeast(0)
    }
}

/**
 * X14U bursts: frames stay in Rawr's own storage, out of other galleries; the burst viewer reviews them and
 * exports the chosen ones to DCIM/Rawr Bursts/<folder>/.
 */
object BurstStore {
    fun framesRoot(context: Context) = File(context.filesDir, "burst_frames")
    private fun manifestFile(context: Context, folder: String) = File(File(context.filesDir, "bursts"), "$folder.json")

    /** Newest first (bursts and timed runs together, by when they started). */
    fun list(context: Context): List<BurstInfo> =
        framesRoot(context).listFiles()?.filter { it.isDirectory }
            // Dec 12 (user): a run or burst of one frame is no burst (it can't play, export as video or stack);
            // [dissolveSingle] gives its photo to the gallery.
            ?.mapNotNull { load(context, it.name) }?.filter { it.frames.size >= 2 }
            ?.sortedByDescending { it.startedAt }.orEmpty()

    /** "…_041" or, a merged photo, "…_041_MF6": the frame number. */
    private val numberRule = Regex("""_(\d+)(?:_MF\d+)?$""")

    fun latest(context: Context): BurstInfo? = list(context).firstOrNull()

    fun load(context: Context, folder: String): BurstInfo? {
        val dir = File(framesRoot(context), folder)
        if (!dir.isDirectory) return null
        val numbered = dir.listFiles().orEmpty().mapNotNull { file ->
            val number = numberRule.find(file.nameWithoutExtension)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@mapNotNull null
            number to file
        }.groupBy({ it.first }, { it.second })
        // A merged (timed burst) photo has its base DNG and the merged one: the merged one goes with the JPEG.
        fun pick(files: List<java.io.File>, ext: String) = files.filter { it.extension.equals(ext, true) }
            .maxByOrNull { if (it.nameWithoutExtension.contains("_MF")) 1 else 0 }
        val json = runCatching { JSONObject(manifestFile(context, folder).readText()) }.getOrNull()
        val packed = LongBurst.file(dir).takeIf { it.length() > 0 }
        val frames = if (packed != null) {
            LongBurst.frames(packed, json?.optInt("liveFrames", 0)?.takeIf { it > 0 } ?: LongBurst.count(packed))
        } else numbered.keys.sorted().map { n ->
            val files = numbered.getValue(n)
            BurstFrame(n, pick(files, "jpg"), pick(files, "dng"))
        }
        val press = json?.optInt("pressNumber", 1) ?: 1
        return BurstInfo(
            folder = folder,
            startedAt = json?.optLong("startedAt") ?: dir.lastModified(),
            fps = json?.optInt("fps", 20) ?: 20,
            preFrames = json?.optInt("preFrames", 0) ?: 0,
            pressNumber = press,
            cover = json?.optInt("cover", press) ?: press,
            format = json?.optString("format", "Jpeg") ?: "Jpeg",
            rawKeepDays = json?.optInt("rawKeepDays", 0) ?: 0,
            frames = frames,
            intervalS = json?.optInt("intervalS", 0) ?: 0,
            bracketEvs = json?.optJSONArray("bracketEv")?.let { a -> List(a.length()) { a.optDouble(it) } },
            bracketTripod = json?.optBoolean("bracketTripod", true) ?: true,
            kind = RunKind.of(json?.optString("kind"), folder, json?.optInt("intervalS", 0) ?: 0),
            frameS = json?.optDouble("frameS", 0.0)?.takeIf { it.isFinite() } ?: 0.0,
            packed = packed
        )
    }

    /** A timed burst run ended: its manifest (the viewer plays it at [playFps]). */
    fun writeTimedManifest(context: Context, folder: String, startedAt: Long, intervalS: Int, photos: Int, playFps: Int = 24,
                           kind: RunKind = RunKind.Timed, frameS: Double = 0.0) {
        runCatching {
            val file = manifestFile(context, folder)
            file.parentFile?.mkdirs()
            file.writeText(JSONObject()
                .put("folder", folder).put("kind", kind.id).put("frameS", frameS).put("startedAt", startedAt)
                .put("intervalS", intervalS).put("fps", playFps).put("preFrames", 0)
                .put("pressNumber", 1).put("cover", 1).put("liveFrames", photos)
                .put("format", "Jpeg").put("rawKeepDays", 0).toString(2))
        }
    }

    /** Where a run's exports go: DCIM/Rawr Bursts, DCIM/Rawr Timed or (Dec 18, Astro's runs) DCIM/Rawr Astro. */
    fun exportDir(info: BurstInfo): String = when {
        // The run's build-up video (…_BUILDUP) goes next to its other exports.
        info.isNight -> "DCIM/Rawr Astro/${info.folder.removeSuffix("_BUILDUP")}/"
        info.isTimed -> "DCIM/Rawr Timed/${info.folder}/"
        else -> "DCIM/Rawr Bursts/${info.folder}/"
    }

    fun setCover(context: Context, folder: String, number: Int) {
        val file = manifestFile(context, folder)
        val json = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
        file.parentFile?.mkdirs()
        file.writeText(json.put("cover", number).toString(2))
    }

    fun deleteFrames(context: Context, folder: String, numbers: Set<Int>) {
        val info = load(context, folder) ?: return
        if (info.packed != null) return  // one file: [keepOnly]
        info.frames.filter { it.number in numbers }.forEach { frame -> frame.jpeg?.delete(); frame.dng?.delete() }
        if (load(context, folder)?.frames.isNullOrEmpty()) deleteBurst(context, folder)
    }

    /** Jan 2, 2027: Keep on a long burst: the kept frames become a RAW burst of DNG files. "" or why nothing changed. */
    fun keepOnly(context: Context, folder: String, numbers: Set<Int>, progress: (Int, Int) -> Boolean): String {
        val info = load(context, folder) ?: return "The burst can't be read"
        val failed = LongBurst.keepOnly(info, numbers, progress)
        if (failed.isEmpty()) runCatching {
            val file = manifestFile(context, folder)
            val json = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
            file.writeText(json.put("format", "Raw").put("liveFrames", numbers.size).toString(2))
        }
        return failed
    }

    /**
     * Dec 12: a run or burst that ended with one frame: that photo (with its DNG) goes to the run's gallery folder
     * like an export, and the run is removed. Returns true when it was one. Call once no more frames can arrive.
     */
    fun dissolveSingle(context: Context, folder: String): Boolean {
        val info = load(context, folder) ?: return false
        if (info.frames.size != 1) return false
        val exported = export(context, folder, setOf(info.frames[0].number), withDng = true)
        if (exported > 0) deleteBurst(context, folder)
        return exported > 0
    }

    /** [dissolveSingle] a minute after a run ends, when the last photo has been written. */
    fun dissolveSingleLater(context: Context, folder: String) {
        val app = context.applicationContext
        Thread {
            Thread.sleep(60_000L)
            runCatching { dissolveSingle(app, folder) }
        }.apply { isDaemon = true; name = "rawr-burst-single" }.start()
    }

    fun deleteBurst(context: Context, folder: String) {
        LongBurst.release(File(framesRoot(context), folder))
        File(framesRoot(context), folder).deleteRecursively()
        manifestFile(context, folder).delete()
        // The small playback pictures [decodePlayback] kept for it.
        File(context.cacheDir, "burst_playback/$folder").deleteRecursively()
    }

    /** What deleting [folders] frees, in bytes. */
    fun bytes(context: Context, folders: Collection<String>): Long =
        folders.sumOf { folder -> File(framesRoot(context), folder).walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    /** "1.2 GB", "340 MB". */
    fun sizeText(bytes: Long): String =
        if (bytes >= 1_000_000_000L) "%.1f GB".format(java.util.Locale.US, bytes / 1e9)
        else "${(bytes + 999_999L) / 1_000_000L} MB"

    /** The run [step] places further down the list ([folders], newest first) than [folder]; null at its end. */
    fun neighbour(folders: List<String>, folder: String, step: Int): String? =
        folders.indexOf(folder).takeIf { it >= 0 }?.let { folders.getOrNull(it + step) }

    /**
     * Copies the frames to DCIM/Rawr Bursts/<folder>/ (JPEG, or the DNG of a RAW-only frame) so every gallery sees
     * them. Returns how many were exported.
     */
    fun export(context: Context, folder: String, numbers: Set<Int>, withDng: Boolean = false): Int {
        val info = load(context, folder) ?: return 0
        val resolver = context.contentResolver
        var done = 0
        info.frames.filter { it.number in numbers }.forEach { frame ->
            val files = buildList {
                frame.jpeg?.takeIf { it.length() > 0 }?.let { add(it to "image/jpeg") }
                if (withDng || frame.jpeg == null) frame.dng?.takeIf { it.length() > 0 }?.let { add(it to "image/x-adobe-dng") }
            }
            files.forEach { (file, mime) ->
                runCatching {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "RAWR_${folder}_%03d.${file.extension}".format(frame.number))
                        put(MediaStore.Images.Media.MIME_TYPE, mime)
                        put(MediaStore.Images.Media.RELATIVE_PATH, exportDir(info))
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching
                    if (file is PackedFrame) {
                        val failed = resolver.openFileDescriptor(uri, "rw")?.use { LongBurst.writeDng(file, it.fd) } ?: "no file"
                        if (failed.isNotEmpty()) {
                            resolver.delete(uri, null, null)
                            error(failed)
                        }
                    } else resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                    resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                    done++
                }
            }
        }
        return done
    }

    /** JPEG bursts' DNGs go after their keep time; Build A's raw job copies (files/burst_raw) go too. */
    fun cleanup(context: Context) {
        File(context.filesDir, "burst_raw").deleteRecursively()
        val now = System.currentTimeMillis()
        // One-frame runs left from before (or whose end was missed): their photo to the gallery, the entry gone.
        // Only ended ones: a timed run's manifest says 0 photos until it ends (a long interval can leave one photo for
        // minutes), a burst's is written at its end.
        framesRoot(context).listFiles()?.filter { it.isDirectory && now - it.lastModified() > 120_000L }
            ?.filter { dir ->
                runCatching { org.json.JSONObject(manifestFile(context, dir.name).readText()).optInt("liveFrames", 0) > 0 }
                    .getOrDefault(false)
            }
            ?.forEach { dissolveSingle(context, it.name) }
        list(context).forEach { info ->
            if (info.rawKeepDays > 0 && now > info.startedAt + info.rawKeepDays * 86_400_000L) {
                info.frames.forEach { frame -> if (frame.jpeg != null) frame.dng?.delete() }
            }
        }
    }

    /** A sampled bitmap for [file] (ImageDecoder; EXIF orientation applied), longest side about [maxSide]. */
    fun decode(file: File, maxSide: Int): Bitmap? = runCatching {
        if (file is PackedFrame) return@runCatching LongBurst.decode(file, maxSide)
        if (file.length() == 0L) return@runCatching null
        // ImageDecoder applies the EXIF orientation (BitmapFactory didn't: frames showed turned).
        if (file.extension.equals("jpg", true)) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                var sample = 1
                while (maxOf(info.size.width, info.size.height) / (sample * 2) >= maxSide) sample *= 2
                decoder.setTargetSampleSize(sample)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            // DNG: ImageDecoder leaves the Orientation tag out (15 Nov: RAW-only bursts showed turned), so it's
            // applied here.
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val scale = maxSide / maxOf(info.size.width, info.size.height).toFloat()
                if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            oriented(bitmap, file)
        }
    }.getOrNull()

    /**
     * A playback frame for [file]: longest side about [maxSide] (a JPEG decodes at the power-of-two step at or above
     * 0.7x of it), 16-bit colour (half the memory; fine for motion), EXIF orientation applied.
     */
    /**
     * Dec 18 (user: every visit to a run decoded all its frames again; 203 DNGs ~1 s each): a decoded playback frame
     * is kept as a small JPEG in the app's cache (by run, frame, size and the file's length / time), so the next visit
     * reads that instead. The cache is Android's to clear.
     */
    fun decodePlayback(file: File, maxSide: Int, cacheRoot: File?): Bitmap? {
        val cached = cacheRoot?.let {
            File(File(it, "burst_playback/${file.parentFile?.name ?: "run"}"),
                "${file.nameWithoutExtension}_${maxSide}_${file.length()}_${file.lastModified()}.jpg")
        }
        if (cached != null && cached.length() > 0) {
            runCatching {
                BitmapFactory.decodeFile(cached.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
            }.getOrNull()?.let { return it }
        }
        val bitmap = decodePlayback(file, maxSide) ?: return null
        if (cached != null) runCatching {
            cached.parentFile?.mkdirs()
            val tmp = File(cached.path + ".tmp")
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            tmp.renameTo(cached)
        }
        return bitmap
    }

    fun decodePlayback(file: File, maxSide: Int): Bitmap? = runCatching {
        if (file.length() == 0L) return@runCatching null
        val decoded = if (file.extension.equals("jpg", true)) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                var sample = 1
                while (maxOf(info.size.width, info.size.height) / (sample * 2) >= maxSide * 7 / 10) sample *= 2
                decoder.setTargetSampleSize(sample)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
            }
        } else {
            decode(file, if (file is PackedFrame) maxSide * 7 / 10 else maxSide) ?: return@runCatching null
        }
        if (decoded.config == Bitmap.Config.RGB_565) decoded
        else decoded.copy(Bitmap.Config.RGB_565, false)?.also { decoded.recycle() } ?: decoded
    }.getOrNull()

    /** [bitmap] turned by [file]'s EXIF Orientation, unless the decoder already turned it. */
    private fun oriented(bitmap: Bitmap, file: File): Bitmap {
        val exif = runCatching { android.media.ExifInterface(file.path) }.getOrNull() ?: return bitmap
        val orientation = exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
        val matrix = android.graphics.Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> matrix.setScale(1f, -1f)
            5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            6 -> matrix.setRotate(90f)
            7 -> { matrix.setRotate(270f); matrix.postScale(-1f, 1f) }
            8 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        if (orientation >= 5) {
            // A quarter turn the decoder already made shows as swapped sides against the stored image.
            val w = exif.getAttributeInt(android.media.ExifInterface.TAG_IMAGE_WIDTH, 0)
            val h = exif.getAttributeInt(android.media.ExifInterface.TAG_IMAGE_LENGTH, 0)
            if (w > 0 && h > 0 && w != h && (w > h) != (bitmap.width > bitmap.height)) return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
