package com.rawr.camera.burst

import android.content.Context

/**
 * X14U (Dec 13, user: "one selector"): the app's JPEG quality and UltraHDR settings, mirrored here so every JPEG Rawr
 * writes outside the photo pipeline (burst viewer Stack and HDR merge, Pano) follows them. The settings sync writes
 * them on every change; other screens read them.
 */
object OutputPrefs {
    private const val FILE = "x14u_output"
    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun set(jpegQuality: Int, ultraHdr: Boolean) {
        appContext?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.edit()
            ?.putInt("jpegQuality", jpegQuality)?.putBoolean("ultraHdr", ultraHdr)?.apply()
    }

    /** 95–100, as the settings allow (98 until the settings have been read once). */
    fun jpegQuality(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("jpegQuality", 98).coerceIn(95, 100)

    fun ultraHdr(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("ultraHdr", true)
}
