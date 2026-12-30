package com.rawr.doom

import android.content.Context

/** What is remembered between games: reached levels, stars, difficulty, music and sounds. */
class Progress(context: Context) {
    private val p = @Suppress("DEPRECATION") context.getSharedPreferences("progress", Context.MODE_MULTI_PROCESS)   // inside Rawr the game runs in its own process
    // the first builds had only the jungle and remembered nothing: whoever updates from them goes on with the lab
    private val first = try { context.packageManager.getPackageInfo(context.packageName, 0).let { if (it.lastUpdateTime > it.firstInstallTime) 2 else 1 } } catch (e: Exception) { 1 }
    var unlocked: Int get() = p.getInt("unlocked", first); set(v) { p.edit().putInt("unlocked", v).apply() }
    var difficulty: Int get() = p.getInt("difficulty", 1); set(v) { p.edit().putInt("difficulty", v).apply() }
    var music: Boolean get() = p.getBoolean("music", sound); set(v) { p.edit().putBoolean("music", v).apply() }
    var sound: Boolean get() = p.getBoolean("sound", true); set(v) { p.edit().putBoolean("sound", v).apply() }
    fun stars(level: Int) = p.getInt("stars$level", 0)
    fun finished(level: Int, stars: Int) {
        if (stars > stars(level)) p.edit().putInt("stars$level", stars).apply()
        if (level + 1 > unlocked && level < LEVELS.size) unlocked = level + 1
    }

    companion object {
        val LEVELS = arrayOf("The Jungle", "The Lab", "The City")
        val DIFFICULTY = arrayOf("Easy", "Normal", "Hard")
    }
}
