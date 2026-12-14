package com.rawr.camera.storage

import androidx.core.content.edit
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/** Read-only MediaStore access for the capture-screen "last image" affordance. */
class GalleryMediaStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("gallery_thumbnail", Context.MODE_PRIVATE)

    fun rememberPublishedJpeg(uri: Uri) {
        prefs.edit { putString("latest_jpeg_uri", uri.toString()) }
    }

    /**
     * X14U: the newest Rawr capture of either kind: [findLatestRawrPhoto] or the newest RAWR_ video, whichever was
     * added last (Nov 18: videos never showed as the thumbnail).
     */
    fun findLatestRawrImage(): Uri? {
        val photo = findLatestRawrPhoto()
        val video = findLatestRawrVideo() ?: return photo
        if (photo == null) return video.first
        return if (video.second > addedSeconds(photo)) video.first else photo
    }

    /** The newest RAWR_ video (MP4 or MOV, published) and when it was added (seconds). */
    private fun findLatestRawrVideo(): Pair<Uri, Long>? {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val name = MediaStore.Video.Media.DISPLAY_NAME
        return runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DATE_ADDED),
                "($name LIKE ? OR $name LIKE ?) AND ${MediaStore.Video.Media.IS_PENDING} = 0",
                arrayOf("RAWR_%.mp4", "RAWR_%.mov"),
                "${MediaStore.Video.Media.DATE_ADDED} DESC, ${MediaStore.Video.Media._ID} DESC"
            )?.use { c ->
                // The newest whose file is still there (utalpt 8c6404a0).
                var found: Pair<Uri, Long>? = null
                var looked = 0
                while (found == null && looked++ < 20 && c.moveToNext()) {
                    val uri = Uri.withAppendedPath(collection, c.getLong(0).toString())
                    if (opens(uri)) found = uri to c.getLong(1)
                }
                found
            }
        }.getOrNull()
    }

    private fun addedSeconds(uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_ADDED), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L
    }.getOrDefault(0L)

    /**
     * Newest Rawr capture: the remembered JPEG, else the newest RAWR_ JPEG or
     * DNG (a DNG-only capture still gets a thumbnail). A JPEG published with
     * the same name as the newest DNG is preferred; it decodes faster.
     */
    private fun findLatestRawrPhoto(): Uri? {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
        // Burst frames carry Pixel-style names ("00040IMG_00040_BURST…") so Google Photos stacks them.
        val name = MediaStore.Images.Media.DISPLAY_NAME
        val selection = "($name LIKE ? OR $name LIKE ? OR $name LIKE ? OR $name LIKE ?) AND " +
            "${MediaStore.Images.Media.IS_PENDING} = 0"
        val selectionArgs = arrayOf("RAWR_%.jpg", "RAWR_%.dng", "%IMG_%_BURST%.jpg", "%IMG_%_BURST%.dng")
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
        val newest = context.contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
            // Dec 14 (from utalpt 8c6404a0 / 0afc87a1 / 0e99d377 by Paulo Gonçalves): a row whose file is gone
            // (deleted outside MediaStore) stays listed, so the newest row whose file still opens wins; and the
            // capture's JPEG when it has one (a merged shot's is "…_372_MF17.jpg" beside "…_372.dng").
            val rows = buildList {
                while (size < 40 && cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1).orEmpty())
            }.filter { opens(Uri.withAppendedPath(collection, it.first.toString())) }.take(4)
            val first = rows.firstOrNull() ?: return@use null
            val base = first.second.substringBeforeLast('.').replace(Regex("_MF\\d+$"), "")
            (rows.firstOrNull { it.second.endsWith(".jpg", true) && it.second.startsWith(base) } ?: first)
        } ?: return rememberedJpeg()
        return Uri.withAppendedPath(collection, newest.first.toString())
    }

    /**
     * The row's file is there: only a missing file counts against it (a stale row's open throws
     * FileNotFoundException); any other refusal leaves the row in (the gallery app opens it, not Rawr).
     */
    private fun opens(uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: true
    } catch (_: java.io.FileNotFoundException) {
        false
    } catch (_: Exception) {
        true
    }

    // Dec 14 (from utalpt 82e5c91a / 0e99d377 by Paulo Gonçalves): a photo deleted in a gallery app goes to the trash,
    // where its file still opens, so the remembered photo counts only while MediaStore has it and it isn't trashed.
    private fun rememberedJpeg(): Uri? =
        prefs.getString("latest_jpeg_uri", null)?.let(Uri::parse)?.takeIf { remembered ->
            runCatching {
                context.contentResolver.query(remembered,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED), null, null, null)
                    ?.use { it.moveToFirst() && it.getInt(1) == 0 } ?: false
            }.getOrDefault(false)
        }

    /** True for DNG content (loadThumbnail cannot decode most RAWs). */
    fun isDng(uri: Uri): Boolean =
        context.contentResolver.getType(uri)?.let { it == "image/x-adobe-dng" || it == "image/dng" || it == "image/x-dng" } == true
}
