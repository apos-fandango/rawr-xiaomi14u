package com.rawr.doom

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.util.Log

/** Plays the engine's sounds and each level's ambience. The order follows RD_SND_* in native/rawr/rd_game.h. */
class Sounds(private val context: Context, @Volatile var on: Boolean = true, @Volatile var music: Boolean = true) {
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val pool = SoundPool.Builder().setMaxStreams(12).setAudioAttributes(attributes).build()
    private val ids = intArrayOf(
        R.raw.shutter, R.raw.phone, R.raw.wide, R.raw.burst, R.raw.rawr1, R.raw.rawr2, R.raw.rawr3, R.raw.trike1, R.raw.trike2,
        R.raw.caught, R.raw.bump, R.raw.pickup, R.raw.empty, R.raw.won, R.raw.lock, R.raw.gate, R.raw.rawr4, R.raw.paper,
        R.raw.longneck, R.raw.ptero, R.raw.door, R.raw.flashgun, R.raw.viewopen, R.raw.viewshut
    ).map { pool.load(context, it, 1) }
    private var ambience: MediaPlayer? = null
    private var ambienceLevel = 0

    fun play(id: Int, volume: Float = 1f, pan: Float = 0f) {
        if (!on || id !in 1..ids.size) return
        val l = volume * (1f - pan.coerceAtLeast(0f)); val r = volume * (1f + pan.coerceAtMost(0f))
        pool.play(ids[id - 1], l.coerceIn(0f, 1f), r.coerceIn(0f, 1f), 1, 0, 1f)
    }

    /** A sound as Engine.sound() packs it. */
    fun playPacked(p: Int) = play(p and 255, ((p shr 8) and 255) / 8f, (((p shr 16) and 255) - 128) / 160f)

    /** The background of a level, 0 = silence. */
    @Synchronized fun ambience(level: Int) {
        val want = if (music) level else 0
        if (want == ambienceLevel) return
        ambienceLevel = want
        try {
            ambience?.release(); ambience = null
            if (want in 1..3) ambience = MediaPlayer.create(context, intArrayOf(R.raw.amb1, R.raw.amb2, R.raw.amb3)[want - 1], attributes, 0)?.apply { isLooping = true; setVolume(.75f, .75f); start() }
        } catch (e: Exception) { Log.w("RawrDoom", "ambience", e) }
    }

    fun release() { ambience(0); pool.release() }

    companion object { const val SHUTTER = 1; const val RAWR = 5; const val TRIKE = 17; const val LOCK = 15; const val LONG = 19; const val PTERO = 20; const val BUMP = 11 }
}
