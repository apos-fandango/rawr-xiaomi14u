package com.rawr.doom

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The photos of one level as strips of film, like a real contact sheet. */
object ContactSheet {
    private const val W = 96; private const val H = 72; private const val K = 3; private const val COLUMNS = 6
    private const val CW = W * K + 26; private const val CH = H * K + 66

    /** Call on the game thread: the engine holds the photos. */
    fun make(count: Int, level: Int, caught: Int, total: Int, seconds: Int): Bitmap {
        val rows = ((count + COLUMNS - 1) / COLUMNS).coerceAtLeast(1)
        val out = Bitmap.createBitmap(COLUMNS * CW + 60, rows * (CH + 14) + 130, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); val p = Paint(); val t = Paint(Paint.ANTI_ALIAS_FLAG); val pic = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        c.drawColor(Color.rgb(22, 20, 20))
        t.typeface = Typeface.DEFAULT_BOLD; t.textSize = 44f; t.color = Color.rgb(255, 214, 150); c.drawText(Progress.LEVELS[level - 1], 34f, 66f, t)
        t.typeface = Typeface.MONOSPACE; t.textSize = 28f; t.color = Color.rgb(190, 180, 166); t.textAlign = Paint.Align.RIGHT
        c.drawText("$caught of $total  ${seconds / 60}:${"%02d".format(seconds % 60)}  ${SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(Date())}", out.width - 34f, 64f, t)
        for (row in 0 until rows) {
            val y = 100 + row * (CH + 14); p.color = Color.rgb(46, 30, 22); c.drawRect(30f, y.toFloat(), 30f + COLUMNS * CW, (y + CH).toFloat(), p)
            p.color = Color.rgb(226, 214, 196)
            var x = 40; while (x < 24 + COLUMNS * CW) { c.drawRoundRect(x.toFloat(), y + 6f, x + 13f, y + 24f, 4f, 4f, p); c.drawRoundRect(x.toFloat(), y + CH - 24f, x + 13f, y + CH - 6f, 4f, 4f, p); x += 26 }
            t.textAlign = Paint.Align.LEFT; t.textSize = 15f; t.color = Color.rgb(240, 160, 70)
            for (i in 0 until COLUMNS) {
                val n = row * COLUMNS + i; val left = 30 + i * CW + 13; val top = y + 33
                if (n < count && Engine.picture(n, pic)) c.drawBitmap(pic, null, Rect(left, top, left + W * K, top + H * K), p) else { p.color = Color.rgb(30, 20, 16); c.drawRect(left.toFloat(), top.toFloat(), (left + W * K).toFloat(), (top + H * K).toFloat(), p); p.color = Color.rgb(226, 214, 196) }
            }
        }
        return out
    }

    /** Saves to Pictures/Rawr Doom. Returns whether it worked. */
    fun save(context: Context, sheet: Bitmap, level: Int): Boolean = try {
        val name = "RawrDoom_${Progress.LEVELS[level - 1].substringAfter(' ')}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.png"
        val r = context.contentResolver
        val uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Rawr Doom")
        })!!
        r.openOutputStream(uri)!!.use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        true
    } catch (e: Exception) { Log.w("RawrDoom", "save", e); false }
}
