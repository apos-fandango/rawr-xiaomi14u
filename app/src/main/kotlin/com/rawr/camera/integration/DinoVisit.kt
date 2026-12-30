package com.rawr.camera.integration

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.rawr.camera.MainActivity
import com.rawr.doom.DinoScene
import com.rawr.doom.Progress
import com.rawr.doom.Sounds

/** Five taps in a row: true on the fifth, then from the start again. */
internal class FiveTaps(private val gapMs: Long = 1_200L) {
    private var count = 0
    private var last = 0L

    fun tap(nowMs: Long): Boolean {
        count = if (count > 0 && nowMs - last <= gapMs) count + 1 else 1
        last = nowMs
        if (count < 5) return false
        count = 0
        return true
    }
}

/**
 * The hidden game (user, Dec 30: "Tap 5 times on the rawr version in about. Camera starts again and 2 sec later a cute
 * dino enters the vf to start the game"). The camera runs on as always; the dinosaur is a view over the whole screen that
 * takes every touch and key while it is there. Photographed, it starts the game (module doom, a process of its own);
 * otherwise it leaves by itself, or with Back. Main thread only.
 */
object DinoVisit {
    private val taps = FiveTaps()
    private var asked = false
    private var visit: Visit? = null

    private class Visit(val scene: DinoScene, val sounds: Sounds, val back: OnBackPressedCallback)

    /** A tap on the version row; the fifth goes back to the camera, where the dinosaur comes in. */
    fun versionTapped(activity: Activity?, nowMs: Long) {
        if (activity == null || !taps.tap(nowMs)) return
        asked = true
        activity.startActivity(
            Intent(activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        activity.finish()
    }

    /** From the capture screen's onResume. */
    fun showIfAsked(activity: ComponentActivity) {
        if (!asked) return
        asked = false
        hide()
        val sounds = Sounds(activity.applicationContext, Progress(activity).sound)
        val scene = DinoScene(
            activity, sounds, ownShutter = false, backdrop = null,
            grab = { done -> grab(activity, done) },
            play = {
                activity.startActivity(
                    Intent(activity, RawrGameActivity::class.java)
                        .putExtra(RawrGameActivity.EXTRA_GRIP, GripUsbReader.running.value),
                    ActivityOptions.makeCustomAnimation(activity, android.R.anim.fade_in, android.R.anim.fade_out).toBundle()
                )
            },
            onLeft = ::hide
        )
        scene.live = true
        val back = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = hide()
        }
        visit = Visit(scene, sounds, back)
        activity.addContentView(
            scene, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        activity.onBackPressedDispatcher.addCallback(back)
        place(activity, scene)
        scene.restart()
        android.util.Log.i("RawrDoom", "DINO_VISIT begins")
    }

    /** From onStop: gone when another screen has covered the camera, not before, so nothing flashes on the way. */
    fun hide() {
        val v = visit ?: return
        visit = null
        v.back.remove()
        (v.scene.parent as? ViewGroup)?.removeView(v.scene)
        v.sounds.release()
    }

    /** True when the dinosaur took the key: the shutter keys photograph it, the grip's others wait. */
    fun onKey(event: KeyEvent): Boolean {
        val scene = visit?.scene ?: return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_VOLUME_DOWN ->
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) scene.shoot()
            KeyEvent.KEYCODE_FOCUS, KeyEvent.KEYCODE_ZOOM_IN, KeyEvent.KEYCODE_ZOOM_OUT -> Unit
            else -> return false
        }
        return true
    }

    /** The same for the grip read over USB. */
    fun onGrip(action: GripEvents.Action): Boolean {
        val scene = visit?.scene ?: return false
        if (action == GripEvents.Action.Shutter) scene.shoot()
        return true
    }

    /** The dinosaur stands in the viewfinder's own picture; looked up again while it is there (the camera restarts). */
    private fun place(activity: Activity, scene: DinoScene) {
        if (visit?.scene !== scene) return
        val density = activity.resources.displayMetrics.density
        val w = scene.width.toFloat()
        val h = scene.height.toFloat()
        val surface = viewfinder(activity.window.decorView)
        if (w > 0f && h > 0f) {
            val picture = RectF(0f, h * .12f, w, h * .12f + w * 4f / 3f)
            if (surface != null && surface.width > w / 2) {
                val at = IntArray(2)
                val own = IntArray(2)
                surface.getLocationInWindow(at)
                scene.getLocationInWindow(own)
                val x = (at[0] - own[0]).toFloat()
                val y = (at[1] - own[1]).toFloat()
                picture.set(maxOf(x, 0f), maxOf(y, 0f), minOf(x + surface.width, w), minOf(y + surface.height, h))
            }
            // The shutter's middle: 170 dp under a photo's picture, 50 dp under a tall video's (X14uCaptureLayout).
            val under = if (picture.height() > picture.width() * 1.5f) 50f else 170f * (h / density / 841f).coerceIn(.8f, 1.25f)
            scene.place(picture, w / 2, minOf(picture.bottom + under * density, h - 50f * density), 45f * density)
        }
        scene.postDelayed({ place(activity, scene) }, if (w > 0f) 250L else 16L)
    }

    private fun viewfinder(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).mapNotNull { viewfinder(view.getChildAt(it)) }
            .maxByOrNull { it.width * it.height }
        else -> null
    }

    /** The picture at the moment of the photo; without one the scene only darkens. */
    private fun grab(activity: Activity, done: (Bitmap?) -> Unit) {
        val surface = viewfinder(activity.window.decorView)
        if (surface == null || !surface.holder.surface.isValid) return done(null)
        val picture = Bitmap.createBitmap(330, 440, Bitmap.Config.ARGB_8888)
        runCatching {
            PixelCopy.request(surface, picture, { result ->
                done(if (result == PixelCopy.SUCCESS) picture else null)
            }, Handler(Looper.getMainLooper()))
        }.onFailure { done(null) }
    }
}
