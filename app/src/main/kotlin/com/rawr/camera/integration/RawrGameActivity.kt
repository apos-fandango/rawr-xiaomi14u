package com.rawr.camera.integration

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.rawr.doom.GameActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Rawr Doom with the Photography Kit's red button for the map (user, Dec 31). That button reaches no app as a key, so the
 * game reads the grip over USB as the camera does, in its own process. The camera lets the grip go when it leaves the
 * screen, a moment after the game has come up: until then the game asks again. It gives the grip back in onPause, before
 * the camera starts reading. Without the reader (turned off in Settings) the grip's keys work as ever, but no map.
 */
class RawrGameActivity : GameActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope? = null
    private var tries = 0

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = GripUsbReader.stop()
    }

    private val take = object : Runnable {
        override fun run() {
            if (GripUsbReader.running.value || tries++ >= TRIES) return
            GripUsbReader.start(this@RawrGameActivity, quiet = true)
            main.postDelayed(this, RETRY_MS)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!intent.getBooleanExtra(EXTRA_GRIP, false)) return
        scope = MainScope().also { s -> s.launch { GripEvents.actions.collect(::act) } }
        GripEvents.leverRouter = { way ->
            press(if (way > 0) KeyEvent.KEYCODE_ZOOM_IN else KeyEvent.KEYCODE_ZOOM_OUT)
            true
        }
        ContextCompat.registerReceiver(
            this, unplugged, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED), ContextCompat.RECEIVER_EXPORTED
        )
        tries = 0
        take.run()
    }

    override fun onPause() {
        scope?.let {
            it.cancel()
            scope = null
            main.removeCallbacks(take)
            unregisterReceiver(unplugged)
            GripEvents.leverRouter = null
            GripUsbReader.stop()
        }
        super.onPause()
    }

    private fun act(action: GripEvents.Action) {
        when (action) {
            GripEvents.Action.Focus -> key(KeyEvent.KEYCODE_FOCUS, true)
            GripEvents.Action.FocusRelease -> key(KeyEvent.KEYCODE_FOCUS, false)
            GripEvents.Action.Shutter -> key(KeyEvent.KEYCODE_CAMERA, true)
            GripEvents.Action.ShutterRelease -> key(KeyEvent.KEYCODE_CAMERA, false)
            GripEvents.Action.Record -> press(KeyEvent.KEYCODE_MEDIA_RECORD)
            GripEvents.Action.RecordRelease -> Unit
        }
    }

    private fun press(code: Int) {
        key(code, true)
        key(code, false)
    }

    private fun key(code: Int, down: Boolean) {
        val event = KeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code)
        if (down) onKeyDown(code, event) else onKeyUp(code, event)
    }

    companion object {
        /** The camera was reading the grip when the game was started. */
        const val EXTRA_GRIP = "grip_usb"
        private const val TRIES = 30
        private const val RETRY_MS = 400L
    }
}
