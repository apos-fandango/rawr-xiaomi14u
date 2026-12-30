package com.rawr.doom

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

/** The game's screen. Open, so that Rawr can add its own reader for the grip. */
open class GameActivity : Activity() {
    private lateinit var game: GameView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        game = GameView(this) { finish() }
        setContentView(game)
        hideBars(window)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars(window) else game.pause()
    }

    override fun onPause() { super.onPause(); game.pause() }
    override fun onDestroy() { super.onDestroy(); game.release() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (game.back()) @Suppress("DEPRECATION") super.onBackPressed() }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = game.key(keyCode, true, event) || super.onKeyDown(keyCode, event)
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = game.key(keyCode, false, event) || super.onKeyUp(keyCode, event)
}

internal fun hideBars(window: android.view.Window) {
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    } else @Suppress("DEPRECATION") {
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
}
