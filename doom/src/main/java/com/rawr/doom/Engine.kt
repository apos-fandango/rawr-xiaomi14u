package com.rawr.doom

import android.content.Context
import android.graphics.Bitmap
import java.io.File

/** The Doom engine. It lives once per app process and is only used from the game thread. */
object Engine {
    init { System.loadLibrary("rawrdoom") }

    private var started = false

    external fun start(wad: String, dir: String)
    external fun input(forward: Float, side: Float, turnDegrees: Float, focus: Boolean, hold: Boolean)
    external fun shoot()
    external fun nextCamera(direction: Int)
    external fun selectCamera(slot: Int)
    /** 1 opens the map, 0 closes it, -1 switches. */
    external fun map(open: Int)
    /** For the automatic test: 1 = all cameras, 2 = level finished. */
    external fun test(what: Int)
    external fun restart()
    /** Level 1 to 3; keep = take cameras and film along from the level just finished. */
    external fun startLevel(level: Int, keep: Boolean)
    external fun setDifficulty(d: Int)
    external fun step(): Int
    external fun draw(bitmap: Bitmap)
    external fun state(out: IntArray)
    external fun picture(n: Int, bitmap: Bitmap): Boolean
    external fun sound(): Int

    fun ensureStarted(context: Context) {
        if (started) { startLevel(1, false); return }
        val wad = File(context.filesDir, "rawr.wad")
        context.assets.open("rawr.wad").use { i -> wad.outputStream().use { i.copyTo(it) } }
        start(wad.path, context.filesDir.path)
        started = true
    }
}
