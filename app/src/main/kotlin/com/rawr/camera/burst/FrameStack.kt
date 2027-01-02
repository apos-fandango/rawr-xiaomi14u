package com.rawr.camera.burst

import android.content.ContentValues
import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import java.io.File

/** OpenCV frame stacking (StackJni.cpp in librawrcam_pano), loaded the first time a run is stacked. */
internal object FrameStackNative {
    private val loaded: Boolean by lazy { runCatching { System.loadLibrary("rawrcam_pano") }.isSuccess }
    val available: Boolean get() = loaded

    interface Progress {
        /** False stops the stack. */
        fun onProgress(done: Int, total: Int): Boolean
    }

    /** "OK|<frames used> of <frames>[, <n> aligned]" on success, else why not. [alignMode]: [FrameStack.Align.id]. */
    external fun stack(paths: Array<String>, mode: Int, alignMode: Int, outPath: String, quality: Int, progress: Progress?): String

    /**
     * Dec 13: each frame's tripod shift onto the middle one: [width, height, dx0, dy0, …] in full-size pixels, or empty
     * when the scene has too few still patches to measure.
     */
    external fun shifts(paths: Array<String>, progress: Progress?): FloatArray

    /**
     * Dec 13: an exposure bracket set (EV order) fused into one photo (exposure fusion), [ref] = the frame nearest the
     * meter; [alignMode] as [FrameStack.Align.id]. "OK|…" or why not.
     */
    external fun fuseHdr(
        paths: Array<String>, ref: Int, alignMode: Int, outPath: String, quality: Int, strength: Float,
        /** Dec 13: the frames' EVs and where to write the UltraHDR gain map (null: none); "…\tGAIN=<max>" when written. */
        evs: DoubleArray?, gainPath: String?,
        /** Dec 13: leave out frames where something moved against the 0 EV frame (needs [evs]). */
        deghost: Boolean, progress: Progress?
    ): String

    /**
     * Dec 13: the set's DNGs (EV order) merged into one linear 16-bit DNG with the whole set's range; [evs] = the
     * manifest's EVs (used when a DNG's EXIF has no exposure). "OK|…" or why not.
     */
    /** Dec 13: Settings' chroma subsampling for this library's JPEGs (Stack, HDR, Pano): 0 = 4:4:4, 1 = 4:2:2, 2 = 4:2:0. */
    external fun setJpegSampling(sampling: Int)

    external fun mergeRawHdr(paths: Array<String>, evs: DoubleArray, ref: Int, alignMode: Int, outPath: String, deghost: Boolean, progress: Progress?): String

    /**
     * Dec 18: a night run's DNGs stacked into one DNG ([NightStack.id]: 0 star trails, 1 astro on the stars, 2 average);
     * [kelvin] > 0 = that white balance. Decoded frames wait in [tempDir] (astro / average). "OK|frames|aligned|hot|dropped|filled".
     */
    external fun stackNight(paths: Array<String>, mode: Int, kelvin: Int, tempDir: String, outPath: String,
                            description: String, progress: Progress?): String
}

/**
 * X14U Stack (burst viewer): a burst's or timed run's JPEGs into one photo, saved with the run's exports
 * (DCIM/Rawr Timed or DCIM/Rawr Bursts) with the first frame's EXIF and how it was made.
 */
object FrameStack {
    /** Dec 12: shown as the shared effect cards ([effect]); the file suffixes stay as they were. */
    enum class Mode(val id: Int, val label: String, val note: String, val suffix: String,
                    internal val effect: com.rawr.camera.ui.FrameEffect) {
        Average(0, "Smooth motion", "long exposure", "AVERAGE", com.rawr.camera.ui.FrameEffect.SmoothMotion),
        Lighten(1, "Light and star trails", "star / light trails", "LIGHTEN", com.rawr.camera.ui.FrameEffect.LightAndStarTrails),
        Clean(2, "Remove movers", "removes movers", "CLEAN", com.rawr.camera.ui.FrameEffect.RemoveMovers)
    }

    data class Result(val uri: Uri?, val message: String)

    /**
     * Dec 13: Tripod shifts each frame by the sub-pixel drift measured on the still parts (OIS jitter, a tripod head
     * settling); Handheld matches and warps each frame (it softens fine detail a little, so not for tripod runs).
     */
    enum class Align(val id: Int, val label: String) { Off(0, "Off"), Tripod(2, "Tripod"), Handheld(1, "Handheld") }

    /** Runs on the caller's (background) thread; [progress] gets (done, total) and returns false to stop. */
    fun stack(
        context: Context,
        info: BurstInfo,
        frames: List<BurstFrame>,
        mode: Mode,
        align: Align,
        progress: (Int, Int) -> Boolean
    ): Result {
        if (!FrameStackNative.available) return Result(null, "Stacking isn't available on this build")
        FrameStackNative.setJpegSampling(OutputPrefs.jpegSampling(context))
        // Dec 14 (user: "Needs at least 2 JPEG frames" on a JPEG timed run, stacked right after it): a run's JPEGs are
        // still being written for a while after the last shot (merged frames take seconds each), and an unwritten one
        // is an empty file. Wait for them (up to 3 min; Stop works), instead of leaving them out.
        val waitUntil = System.currentTimeMillis() + 180_000L
        while (true) {
            val unwritten = frames.count { f -> f.jpeg?.let { it.exists() && it.length() == 0L } == true }
            if (unwritten == 0) break
            if (System.currentTimeMillis() > waitUntil)
                return Result(null, "$unwritten frames are still being saved. Stack again when they're in.")
            if (!progress(0, frames.size)) return Result(null, "Stopped")
            android.util.Log.i("RawrBurst", "STACK_WAIT unwritten=$unwritten")
            Thread.sleep(500L)
        }
        var files = frames.mapNotNull { it.jpeg?.takeIf { f -> f.length() > 0 } }
        // Dec 14 (user: a RAW-only timed run, "Needs at least 2 JPEG frames"): RAW-only frames are developed to
        // full-size JPEGs first (the phone's own DNG rendering, as the viewer and video export show them), then stacked.
        val developed = mutableListOf<File>()
        val dngs = frames.mapNotNull { it.dng?.takeIf { f -> f.length() > 0 } }
        val fromRaw = files.size < 2 && dngs.size >= 2
        if (fromRaw) {
            // Dec 14 (user: 30 RAW frames took ~1 min; 42 s of it developing, ~1.4 s a frame one after another):
            // three at a time (each ~48 MB while it's developed), in frame order.
            val stamp = System.currentTimeMillis()
            val outs = dngs.indices.map { File(context.cacheDir, "stack_raw_${stamp}_$it.jpg") }
            val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
            val done = java.util.concurrent.atomic.AtomicInteger(0)
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val started = android.os.SystemClock.uptimeMillis()
            try {
                val jobs = dngs.mapIndexed { i, dng ->
                    pool.submit {
                        if (stop.get()) return@submit
                        val bitmap = BurstStore.decode(dng, 8192) ?: return@submit
                        runCatching { outs[i].outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 100, it) } }
                        bitmap.recycle()
                        done.incrementAndGet()
                    }
                }
                for (job in jobs) {
                    while (!job.isDone) {
                        if (!progress(done.get(), dngs.size * 2)) stop.set(true)
                        Thread.sleep(100L)
                    }
                }
            } finally {
                pool.shutdownNow()
            }
            if (stop.get()) { outs.forEach { it.delete() }; return Result(null, "Stopped") }
            outs.forEach { if (it.length() > 0) developed += it else it.delete() }
            android.util.Log.i("RawrBurst", "STACK_DEVELOP frames=${developed.size} ms=${android.os.SystemClock.uptimeMillis() - started}")
            files = developed
        }
        android.util.Log.i("RawrBurst", "STACK_FRAMES folder=${info.folder} format=${info.format} frames=${frames.size} " +
            "jpeg=${frames.count { it.jpeg != null }} jpegWritten=${frames.count { (it.jpeg?.length() ?: 0L) > 0 }} " +
            "dng=${dngs.size} fromRaw=$fromRaw used=${files.size} first=${frames.firstOrNull()?.let { f -> listOfNotNull(f.jpeg, f.dng).joinToString { "${it.name}:${it.length()}" } }}")
        if (files.size < 2) { developed.forEach { it.delete() }; return Result(null, "Needs at least 2 frames") }
        val base = if (fromRaw) files.size else 0
        val temp = File(context.cacheDir, "stack_${System.currentTimeMillis()}.jpg")
        try {
            val summary = FrameStackNative.stack(
                files.map { it.absolutePath }.toTypedArray(), mode.id, align.id, temp.absolutePath, OutputPrefs.jpegQuality(context),
                object : FrameStackNative.Progress {
                    override fun onProgress(done: Int, total: Int) = progress(base + done, base + total)
                }
            )
            if (!summary.startsWith("OK|")) return Result(null, summary)
            val how = "${mode.label} stack of ${summary.removePrefix("OK|")}"
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "RAWR_${info.folder}_${mode.suffix}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, BurstStore.exportDir(info))
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return Result(null, "Can't save the photo")
            resolver.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out) } }
            val exifFrom = if (fromRaw) dngs.first() else files.first()
            val taken = File(context.cacheDir, "stack_exif_${System.currentTimeMillis()}")
            copyExif(context, LongBurst.real(exifFrom, taken) ?: exifFrom, uri, how)
            taken.deleteRecursively()
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return Result(uri, "Saved: $how" + if (fromRaw) " (from the DNGs)" else "")
        } finally {
            temp.delete()
            developed.forEach { it.delete() }
        }
    }

    /**
     * Dec 13 (user: no desktop HDR software): the bracket set [frames] (file order = darkest first) fused into one
     * photo, saved with the set's exports as RAWR_<folder>_HDR.jpg with the reference frame's EXIF. The reference is
     * the frame nearest the meter (from the set's manifest; the middle one otherwise).
     */
    fun mergeHdr(context: Context, info: BurstInfo, frames: List<BurstFrame>, align: Align, strength: Float, deghost: Boolean, progress: (Int, Int) -> Boolean): Result {
        if (!FrameStackNative.available) return Result(null, "HDR merge isn't available on this build")
        FrameStackNative.setJpegSampling(OutputPrefs.jpegSampling(context))
        val chosen = frames.sortedBy { it.number }.filter { it.jpeg?.takeIf { f -> f.length() > 0 } != null }
        if (chosen.size < 2) return Result(null, "Needs at least 2 JPEG frames")
        val files = chosen.map { it.jpeg!! }
        // Each frame's EV by its place in the whole set (numbers start at 1, darkest first).
        val evOf = { f: BurstFrame -> info.bracketEvs?.getOrNull(info.frames.indexOfFirst { it.number == f.number }) }
        val evs = chosen.map(evOf)
        val ref = evs.withIndex().filter { it.value != null }.minByOrNull { kotlin.math.abs(it.value!!) }?.index ?: (chosen.size / 2)
        val temp = File(context.cacheDir, "hdr_${System.currentTimeMillis()}.jpg")
        // Dec 13 (user: the app's UltraHDR setting for every JPEG): a gain map from the set's real highlights.
        val gainFile = File(context.cacheDir, "hdr_gain_${System.currentTimeMillis()}.jpg")
        val wantGain = OutputPrefs.ultraHdr(context) && android.os.Build.VERSION.SDK_INT >= 34 && evs.all { it != null }
        val quality = OutputPrefs.jpegQuality(context)
        try {
            val raw = FrameStackNative.fuseHdr(
                files.map { it.absolutePath }.toTypedArray(), ref, align.id, temp.absolutePath, quality, strength,
                // The EVs go whenever known (deghosting and the gain map both need them).
                if (evs.all { it != null }) evs.map { it ?: 0.0 }.toDoubleArray() else null, if (wantGain) gainFile.absolutePath else null,
                deghost,
                object : FrameStackNative.Progress {
                    override fun onProgress(done: Int, total: Int) = progress(done, total)
                }
            )
            val summary = raw.substringBefore('\t')
            if (!summary.startsWith("OK|")) return Result(null, summary)
            val gainMax = raw.substringAfter("\tGAIN=", "").toFloatOrNull()
            // The gain map goes on through Bitmap.compress (which drops EXIF), then the EXIF goes on the file.
            var ultra = false
            if (wantGain && gainMax != null && gainMax > 1f && android.os.Build.VERSION.SDK_INT >= 34) {
                ultra = UltraHdr.attach(temp, gainFile, gainMax, quality)
            }
            val range = evs.filterNotNull().takeIf { it.size == evs.size }?.let { e ->
                " (%+.1f … %+.1f EV)".format(java.util.Locale.US, e.first(), e.last())
            } ?: ""
            val how = "HDR merge of ${summary.removePrefix("OK|")}$range (exposure fusion, strength ${(strength * 100).toInt()}%" +
                (if (ultra) ", UltraHDR" else "") + ")"
            copyExif(files[ref], temp, how)
            if (ultra && android.os.Build.VERSION.SDK_INT >= 34 && !UltraHdr.has(temp))
                android.util.Log.w("RawrStack", "HDR_GAIN lost when the EXIF was written")
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "RAWR_${info.folder}_HDR.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, BurstStore.exportDir(info))
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return Result(null, "Can't save the photo")
            resolver.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return Result(uri, "Saved: $how")
        } finally {
            temp.delete()
            gainFile.delete()
        }
    }

    /**
     * Dec 13 (user: "DNG later in post"): the set's DNGs merged into one linear DNG (RAWR_<folder>_HDR.dng, with the
     * set's exports): the reference frame's look and metadata, the darker frames' highlights and the brighter frames'
     * clean shadows, BaselineExposure set so an editor opens it at the 0 EV frame's brightness.
     */
    fun mergeRawHdr(context: Context, info: BurstInfo, frames: List<BurstFrame>, align: Align, deghost: Boolean, progress: (Int, Int) -> Boolean): Result {
        if (!FrameStackNative.available) return Result(null, "RAW merge isn't available on this build")
        val chosen = frames.sortedBy { it.number }.filter { it.dng?.takeIf { f -> f.length() > 0 } != null }
        if (chosen.size < 2) return Result(null, "Needs at least 2 DNG frames (a JPEG + DNG set's DNGs are kept for a few days)")
        val evOf = { f: BurstFrame -> info.bracketEvs?.getOrNull(info.frames.indexOfFirst { it.number == f.number }) }
        val evs = chosen.map(evOf)
        val ref = evs.withIndex().filter { it.value != null }.minByOrNull { kotlin.math.abs(it.value!!) }?.index ?: (chosen.size / 2)
        val temp = File(context.cacheDir, "hdr_${System.currentTimeMillis()}.dng")
        try {
            val summary = FrameStackNative.mergeRawHdr(
                chosen.map { it.dng!!.absolutePath }.toTypedArray(), evs.map { it ?: 0.0 }.toDoubleArray(), ref, align.id,
                temp.absolutePath, deghost,
                object : FrameStackNative.Progress {
                    override fun onProgress(done: Int, total: Int) = progress(done, total)
                }
            )
            if (!summary.startsWith("OK|")) return Result(null, summary)
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "RAWR_${info.folder}_HDR.dng")
                put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.RELATIVE_PATH, BurstStore.exportDir(info))
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return Result(null, "Can't save the DNG")
            resolver.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return Result(uri, "Saved DNG: RAW merge of ${summary.removePrefix("OK|")}")
        } finally {
            temp.delete()
        }
    }

    /** Dec 18 (user, mockup v2): the viewer's night stacks, from a run's DNGs. */
    enum class NightStack(val id: Int, val suffix: String, val label: String) {
        StarTrails(0, "TRAILS", "Star trails"), Astro(1, "ASTRO", "Astro"), Average(2, "ASTRO", "Astro (no alignment)")
    }

    /** Astro stacks at most this many frames (~10 min of 10 s frames: the sky turns, the ground blurs past it). */
    const val ASTRO_MAX_FRAMES = 60

    /**
     * Dec 18: STAR TRAILS (the run's own blend, TrailsStack) or Astro (AstroStack: the sky aligned on the stars, the
     * ground fixed; [stack] Average = no alignment) from the run's DNGs, saved with the run's exports as
     * RAWR_<folder>_TRAILS / _ASTRO .dng and a .jpg developed from it (the phone's own DNG rendering, as the viewer
     * shows RAW frames; Rawr's DNG editor develops the DNG fully). [kelvin] > 0: a Night white balance preset.
     */
    fun stackNight(context: Context, info: BurstInfo, frames: List<BurstFrame>, stack: NightStack, kelvin: Int,
                   progress: (Int, Int) -> Boolean): Result {
        if (!FrameStackNative.available) return Result(null, "Stacking isn't available on this build")
        val dngs = frames.sortedBy { it.number }.mapNotNull { it.dng?.takeIf { f -> f.length() > 0 } }
        if (dngs.size < 2) return Result(null, "Needs at least 2 DNG frames")
        if (stack != NightStack.StarTrails && dngs.size > ASTRO_MAX_FRAMES)
            return Result(null, "Astro takes up to $ASTRO_MAX_FRAMES frames: select fewer")
        val stamp = System.currentTimeMillis()
        val temp = File(context.cacheDir, "night_$stamp.dng")
        val jpeg = File(context.cacheDir, "night_$stamp.jpg")
        val tempDir = File(context.cacheDir, "night_frames_$stamp").apply { mkdirs() }
        val wb = if (kelvin > 0) ", ${kelvin} K" else ""
        val how = "${stack.label} stack of ${dngs.size} frames$wb (Rawr ${info.kind.label.lowercase()} run ${info.folder})"
        try {
            val summary = FrameStackNative.stackNight(dngs.map { it.absolutePath }.toTypedArray(), stack.id, kelvin,
                tempDir.absolutePath, temp.absolutePath, how,
                object : FrameStackNative.Progress {
                    // The JPEG afterwards is the last step.
                    override fun onProgress(done: Int, total: Int) = progress(done, total + 1)
                })
            if (!summary.startsWith("OK|")) return Result(null, summary)
            val parts = summary.removePrefix("OK|").split('|')
            val aligned = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val dropped = parts.getOrNull(3)?.toIntOrNull() ?: 0
            val filled = parts.getOrNull(4)?.toIntOrNull() ?: 0
            val resolver = context.contentResolver
            val name = "RAWR_${info.folder}_${stack.suffix}"
            fun publish(file: File, display: String, mime: String): Uri? {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, display)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, BurstStore.exportDir(info))
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                return uri
            }
            val dngUri = publish(temp, "$name.dng", "image/x-adobe-dng") ?: return Result(null, "Can't save the DNG")
            // The JPEG: the DNG as the phone renders it (upright), the first frame's EXIF.
            var jpegUri: Uri? = null
            BurstStore.decode(temp, 8192)?.let { bitmap ->
                runCatching { jpeg.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, OutputPrefs.jpegQuality(context), it) } }
                bitmap.recycle()
                if (jpeg.length() > 0) {
                    copyExif(dngs.first(), jpeg, how)
                    jpegUri = publish(jpeg, "$name.jpg", "image/jpeg")
                }
            }
            progress(1, 1)
            val alignedNote = when {
                stack == NightStack.Astro -> ", $aligned aligned on the stars"
                // Dec 18: frames moved while exposing are left out and rebuilt from their neighbours.
                stack == NightStack.StarTrails && dropped > 0 ->
                    ", $dropped moved while exposing" + (if (filled > 0) " ($filled rebuilt)" else " (left out)")
                else -> ""
            }
            return Result(jpegUri ?: dngUri, "Saved: ${stack.label} of ${dngs.size} frames$alignedNote (DNG" +
                (if (jpegUri != null) " + JPEG" else "") + ")")
        } finally {
            temp.delete()
            jpeg.delete()
            tempDir.deleteRecursively()
        }
    }

    /** Dec 13: onto a file (the HDR merge writes its EXIF before saving). */
    private fun copyExif(from: File, to: File, description: String) {
        runCatching { writeExif(ExifInterface(from.path), ExifInterface(to.path), description) }
    }

    private fun copyExif(context: Context, from: File, to: Uri, description: String) {
        runCatching {
            val source = ExifInterface(from.path)
            context.contentResolver.openFileDescriptor(to, "rw")?.use { pfd ->
                writeExif(source, ExifInterface(pfd.fileDescriptor), description)
            }
        }
    }

    @Suppress("DEPRECATION") // TAG_ISO_SPEED_RATINGS: the framework ExifInterface has no newer name for 0x8827.
    private fun writeExif(source: ExifInterface, target: ExifInterface, description: String) {
        listOf(
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_SOFTWARE
        ).forEach { tag -> source.getAttribute(tag)?.let { target.setAttribute(tag, it) } }
        // OpenCV wrote the pixels upright.
        target.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        // Dec 19 (user): exports show as new in the gallery, the shot date kept. DateTimeOriginal (what galleries sort
        // by) and DateTime become the export's; DateTimeDigitized keeps the first frame's capture time (copied above),
        // and the description says both.
        val now = java.time.ZonedDateTime.now()
        val exifDate = now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", java.util.Locale.ROOT))
        val offset = now.format(java.time.format.DateTimeFormatter.ofPattern("xxx", java.util.Locale.ROOT))
        val shot = source.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        target.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifDate)
        target.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
        target.setAttribute(ExifInterface.TAG_DATETIME, exifDate)
        target.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
        source.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)?.let { target.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, it) }
        val shotText = shot?.let {
            runCatching {
                java.time.LocalDateTime.parse(it, java.time.format.DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", java.util.Locale.ROOT))
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT))
            }.getOrNull()
        }
        val described = description + (shotText?.let { " · shot $it" } ?: "") + " · exported " +
            now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT))
        target.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, described)
        target.setAttribute(ExifInterface.TAG_USER_COMMENT, described)
        target.saveAttributes()
    }
}

/** Dec 13: the HDR sheet's Strength (the fusion blended toward the 0 EV frame), remembered between merges. */
internal object HdrStrength {
    // Dec 13 (user's test: 50 % still a little lifted next to a Rexture): a gentler 10 % end (0 % would be the 0 EV frame itself).
    val CHOICES = listOf(.1f, .25f, .5f, .75f, 1f)
    private const val KEY = "hdrStrength"
    fun load(context: Context): Float =
        context.getSharedPreferences("x14u_bracket", Context.MODE_PRIVATE).getFloat(KEY, .5f).let { v ->
            CHOICES.minByOrNull { kotlin.math.abs(it - v) } ?: .5f
        }
    fun save(context: Context, value: Float) {
        context.getSharedPreferences("x14u_bracket", Context.MODE_PRIVATE).edit().putFloat(KEY, value).apply()
    }
}

/**
 * Dec 13 (user: UltraHDR for every JPEG Rawr writes): a gain map put on a JPEG through the platform (API 34+):
 * [gainPng] is the log-encoded ratio over [1, [ratioMax]] (8-bit gray, any size), written by the native HDR merge.
 */
internal object UltraHdr {
    @androidx.annotation.RequiresApi(34)
    fun attach(jpeg: File, gainPng: File, ratioMax: Float, quality: Int): Boolean = runCatching {
        val base = android.graphics.BitmapFactory.decodeFile(jpeg.path)
        val map = android.graphics.BitmapFactory.decodeFile(gainPng.path)
        if (base == null || map == null) return@runCatching false
        val gain = android.graphics.Gainmap(map).apply {
            setRatioMin(1f, 1f, 1f)
            setRatioMax(ratioMax, ratioMax, ratioMax)
            setGamma(1f, 1f, 1f)
            setEpsilonSdr(0f, 0f, 0f)
            setEpsilonHdr(0f, 0f, 0f)
            minDisplayRatioForHdrTransition = 1f
            displayRatioForFullHdr = ratioMax
        }
        base.gainmap = gain
        val tmp = File(jpeg.path + ".uhdr")
        tmp.outputStream().use { base.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, it) }
        base.recycle()
        map.recycle()
        tmp.renameTo(jpeg)
    }.getOrDefault(false)

    @androidx.annotation.RequiresApi(34)
    fun has(jpeg: File): Boolean = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }
        android.graphics.BitmapFactory.decodeFile(jpeg.path, o)?.hasGainmap() == true
    }.getOrDefault(false)
}

/** Dec 13: the HDR sheet's Deghost choice, remembered. */
internal object HdrDeghost {
    fun load(context: Context): Boolean =
        context.getSharedPreferences("x14u_bracket", Context.MODE_PRIVATE).getBoolean("hdrDeghost", true)
    fun save(context: Context, on: Boolean) {
        context.getSharedPreferences("x14u_bracket", Context.MODE_PRIVATE).edit().putBoolean("hdrDeghost", on).apply()
    }
}
