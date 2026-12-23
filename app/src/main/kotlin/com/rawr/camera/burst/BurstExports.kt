package com.rawr.camera.burst

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Dec 14 (user: view the merged photo / video from the burst viewer): what Rawr made from a burst and saved to its
 * DCIM folder — HDR merges (JPEG, DNG), stacks (Average, Lighten, Clean) and videos. Single frames exported on their
 * own (RAWR_<folder>_NNN) stay out: they are in the frame strip already. Read from MediaStore, so a file deleted in
 * the gallery is gone here too.
 */
object BurstExports {
    data class Export(val uri: Uri, val name: String, val mime: String, val kind: String, val takenAt: Long,
                      val bytes: Long) {
        val isVideo get() = mime.startsWith("video/")
        val isDng get() = mime == "image/x-adobe-dng" || name.endsWith(".dng", ignoreCase = true)
    }

    private val frameExport = Regex("_\\d{3}(\\s\\(\\d+\\))?\\.[A-Za-z]+$")

    /** The kind shown on the tile, from the file name Rawr gave it. */
    private fun kind(name: String, folder: String): String? {
        val rest = name.removePrefix("RAWR_${folder}_").substringBeforeLast('.').substringBefore(' ').uppercase()
        val dng = name.endsWith(".dng", ignoreCase = true)
        return when (rest) {
            "HDR" -> if (dng) "HDR DNG" else "HDR"
            "AVERAGE" -> "Average"
            "LIGHTEN" -> "Lighten"
            "CLEAN" -> "Clean"
            "TIMELAPSE" -> "Timelapse"
            "BURST" -> "Video"
            // Dec 18 (user: the Star trails stack said saved, but no View exports): the night stacks and the build-up.
            "TRAILS" -> if (dng) "Star trails DNG" else "Star trails"
            "ASTRO" -> if (dng) "Stars DNG" else "Stars"
            "BUILDUP" -> "Build-up"
            else -> null
        }
    }

    fun list(context: Context, info: BurstInfo): List<Export> {
        val dir = BurstStore.exportDir(info)
        val prefix = "RAWR_${info.folder}_"
        val out = mutableListOf<Export>()
        for (collection in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            runCatching {
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                        MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND " +
                        "${MediaStore.MediaColumns.IS_PENDING} = 0",
                    arrayOf(dir, "$prefix%"), null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        if (frameExport.containsMatchIn(name)) continue
                        val kind = kind(name, info.folder) ?: continue
                        out += Export(ContentUris.withAppendedId(collection, c.getLong(0)), name, c.getString(2).orEmpty(),
                            kind, c.getLong(3) * 1000L, c.getLong(4))
                    }
                }
            }
        }
        return out.sortedBy { it.takenAt }
    }

    private val thumbs = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** MediaStore's thumbnail at about [side] px (a video's first frame, a DNG's preview). */
    suspend fun thumbnail(context: Context, export: Export, side: Int): Bitmap? {
        val key = "${export.uri}@$side"
        thumbs.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(export.uri, Size(side, side), null) }.getOrNull()
        }?.also { thumbs.put(key, it) }
    }

    /** Open: a photo in the gallery, a DNG in a RAW editor (Rawr's or another), a video in the player. */
    fun open(context: Context, export: Export): Boolean = runCatching {
        val intent = if (export.isDng) {
            Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/x-adobe-dng")
                .putExtra(Intent.EXTRA_STREAM, export.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Edit the DNG with")
        } else {
            Intent(Intent.ACTION_VIEW).setDataAndType(export.uri, export.mime.ifEmpty { if (export.isVideo) "video/mp4" else "image/jpeg" })
        }
        context.startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.isSuccess

    fun share(context: Context, export: Export): Boolean = runCatching {
        val send = Intent(Intent.ACTION_SEND).setType(export.mime.ifEmpty { "*/*" })
            .putExtra(Intent.EXTRA_STREAM, export.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.isSuccess
}
