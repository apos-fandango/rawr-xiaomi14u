package com.rawr.doom

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Toast
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The game screen: the 320x200 picture in the middle, the controls in the black bars beside it.
 * Left thumb moves, right thumb turns, the shutter focuses while held and takes the photo when let go.
 */
@SuppressLint("ViewConstructor")
class GameView(context: Context, private val quit: () -> Unit) : SurfaceView(context), SurfaceHolder.Callback {
    private val progress = Progress(context)
    private val sounds = Sounds(context, progress.sound, progress.music)
    private val vibrator = @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
    private val density = resources.displayMetrics.density
    private var thread: Thread? = null
    @Volatile private var running = false

    private enum class Menu { NONE, PAUSE, LEVELS, SHEET, WON, DEAD }
    /** With PAUSE, LEVELS and SHEET the game stands still. */
    @Volatile private var menu = if (progress.unlocked > 1) Menu.LEVELS else Menu.NONE
    private val still get() = menu == Menu.PAUSE || menu == Menu.LEVELS || menu == Menu.SHEET

    // ------------------------------------------------------------ layout, in pixels
    private var w = 0f; private var h = 0f; private var bar = 0f
    private val picture = RectF()
    private var stickX = 0f; private var stickY = 0f; private var stickR = 0f
    private var topY = 0f; private var mapY = 0f; private var smallR = 0f; private var shutterX = 0f; private var shutterY = 0f; private var shutterR = 0f

    // ------------------------------------------------------------ input, shared with the game thread
    private val lock = Any()
    private var forward = 0f; private var side = 0f; private var turn = 0f
    @Volatile private var touchFocus = false; @Volatile private var touchHold = false
    @Volatile private var keyHold = false; @Volatile private var halfPress = false
    private val commands = ConcurrentLinkedQueue<() -> Unit>()
    private val state = IntArray(15)
    @Volatile private var camera = 2; @Volatile private var owned = 5; @Volatile private var phase = 0; @Volatile private var level = 1
    @Volatile private var mapOpen = false; @Volatile private var grip = false; @Volatile private var picker = false
    @Volatile private var fresh = 0L                            // a level was just started: its old result no longer counts
    @Volatile private var sheet: Bitmap? = null
    private var stars = 0; private var battery = 100

    private enum class Role { STICK, TURN, SHUTTER, PAUSE, CAMERA, MAP, CLOSE_MAP, PICK, MENU }
    private class Finger(val role: Role, var x: Float, var y: Float, val downX: Float, val downY: Float, val time: Long)
    private val fingers = ConcurrentHashMap<Int, Finger>()
    @Volatile private var baseX = 0f; @Volatile private var baseY = 0f; @Volatile private var knobX = 0f; @Volatile private var knobY = 0f
    @Volatile private var shutterDown = false
    @Volatile private var hintFrom = SystemClock.uptimeMillis()

    init { holder.addCallback(this); isFocusable = true; isFocusableInTouchMode = true; requestFocus() }

    // ------------------------------------------------------------ life cycle
    override fun surfaceCreated(holder: SurfaceHolder) {
        running = true
        thread = Thread(null, ::loop, "game", 8L shl 20).also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        w = width.toFloat(); h = height.toFloat()
        val pw = min(h * 1.6f, w * .74f); val ph = pw / 1.6f
        bar = (w - pw) / 2
        picture.set(bar, (h - ph) / 2, bar + pw, (h + ph) / 2)
        stickR = min(bar * .43f, h * .15f); stickX = bar / 2; stickY = h * .72f
        shutterR = stickR; shutterX = w - bar / 2; shutterY = stickY
        smallR = stickR * .5f; topY = h * .14f; mapY = h * .385f
        baseX = stickX; baseY = stickY; knobX = 0f; knobY = 0f
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        running = false
        thread?.join(2000); thread = null
        sounds.ambience(0); letGo()
    }

    fun pause() { if (menu == Menu.NONE) menu = Menu.PAUSE; letGo() }
    fun release() = sounds.release()

    /** Back: closes what is open, then pauses, then leaves. */
    fun back(): Boolean {
        when {
            mapOpen -> closeMap()
            picker -> picker = false
            menu == Menu.SHEET -> closeSheet()
            menu == Menu.LEVELS && phase == 0 -> menu = Menu.PAUSE
            menu == Menu.LEVELS -> menu = if (phase == 2) Menu.WON else Menu.DEAD
            menu == Menu.NONE -> pause()
            else -> return true
        }
        return false
    }

    private fun closeMap() { commands += { Engine.map(0) } }
    private fun closeSheet() { menu = if (phase == 2) Menu.WON else Menu.PAUSE; sheet = null }

    private fun letGo() {
        synchronized(lock) { forward = 0f; side = 0f; turn = 0f }
        fingers.clear(); touchFocus = false; touchHold = false; keyHold = false; halfPress = false; shutterDown = false
        baseX = stickX; baseY = stickY; knobX = 0f; knobY = 0f
    }

    // ------------------------------------------------------------ the game thread
    private fun loop() {
        val pictures = Array(2) { Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888) }
        var n = 0; var last = -1
        Engine.ensureStarted(context.applicationContext); Engine.setDifficulty(progress.difficulty)
        Log.i("RawrDoom", "game loop running")
        while (running) {
            val began = SystemClock.uptimeMillis()
            while (true) { (commands.poll() ?: break)() }
            if (!still || last < 0) {
                val f: Float; val s: Float; val t: Float
                synchronized(lock) { f = forward; s = side; t = turn; turn = 0f }
                Engine.input(f, s, t, touchFocus || halfPress, touchHold || keyHold)
                val step = Engine.step()
                read(began)
                while (true) { val p = Engine.sound(); if (p == 0) break; sounds.playPacked(p); if (p and 255 == Sounds.BUMP) buzz(70) }
                fingers.values.toList().firstOrNull { it.role == Role.CAMERA && began - it.time > 350 }?.let { picker = true }
                sounds.ambience(if (still) 0 else level)
                if (step == last) continue
                last = step; n = 1 - n
                Engine.draw(pictures[n])
            } else sounds.ambience(0)
            val c = try { holder.lockHardwareCanvas() } catch (e: IllegalStateException) { null }
            if (c != null) try { paint(c, pictures[n]) } finally { holder.unlockCanvasAndPost(c) }
            if (still) Thread.sleep(40)
        }
    }

    private fun read(now: Long) {
        Engine.state(state)
        camera = state[4]; owned = state[5]; mapOpen = state[10] != 0; level = state[11].coerceIn(1, 3); battery = state[2]
        phase = if (now - fresh < 500) 0 else state[6]
        if (phase == 2 && menu == Menu.NONE) {
            stars = 1 + (if (state[0] >= state[1]) 1 else 0) + (if (state[9] > 0 && state[14] * 4 >= state[9] * 3) 1 else 0)
            progress.finished(level, stars); menu = Menu.WON; post { letGo() }
        }
        if (phase == 1 && menu == Menu.NONE) { menu = Menu.DEAD; post { letGo() } }
    }

    private fun buzz(ms: Long) { try { vibrator.vibrate(VibrationEffect.createOneShot(ms, 160)) } catch (e: Exception) { Log.w("RawrDoom", "buzz", e) } }

    // ------------------------------------------------------------ drawing
    private val pixels = Paint().apply { isFilterBitmap = false; isDither = false }
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val accent = Color.rgb(255, 122, 80); private val light = Color.rgb(240, 236, 228); private val dark = Color.rgb(38, 38, 42); private val grey = Color.rgb(200, 196, 188)
    private val dim = Color.rgb(120, 118, 114); private val gold = Color.rgb(255, 206, 96); private val sand = Color.rgb(255, 214, 150)
    private val tri = Path()

    private fun ring(c: Canvas, x: Float, y: Float, r: Float, fill: Int, line: Int, width: Float) {
        p.style = Paint.Style.FILL; p.color = fill; c.drawCircle(x, y, r, p)
        p.style = Paint.Style.STROKE; p.color = line; p.strokeWidth = width; c.drawCircle(x, y, r, p); p.style = Paint.Style.FILL
    }
    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = light, alpha: Int = 255) { text.textSize = size; text.color = color; text.alpha = alpha; c.drawText(s, x, y + size * .36f, text) }
    private fun star(c: Canvas, x: Float, y: Float, r: Float, full: Boolean) {
        tri.rewind(); for (i in 0..9) { val a = -Math.PI / 2 + i * Math.PI / 5; val q = if (i % 2 == 0) r else r * .44f; val px = x + (cos(a) * q).toFloat(); val py = y + (sin(a) * q).toFloat(); if (i == 0) tri.moveTo(px, py) else tri.lineTo(px, py) }
        tri.close(); p.style = if (full) Paint.Style.FILL else Paint.Style.STROKE; p.strokeWidth = r * .12f; p.color = if (full) gold else dim; c.drawPath(tri, p); p.style = Paint.Style.FILL
    }

    private fun paint(c: Canvas, pic: Bitmap) {
        c.drawColor(Color.BLACK)
        c.drawBitmap(pic, null, picture, pixels)
        if (menu != Menu.NONE) { paintMenu(c); return }            // no controls behind a menu
        val small = h * .03f; val line = h * .005f
        ring(c, stickX, topY, smallR, dark, grey, line)
        p.color = light; val b = smallR * .13f; val bh = smallR * .42f
        c.drawRect(stickX - b * 2.4f, topY - bh, stickX - b * .7f, topY + bh, p); c.drawRect(stickX + b * .7f, topY - bh, stickX + b * 2.4f, topY + bh, p)
        ring(c, stickX, mapY, smallR, dark, if (mapOpen) accent else grey, line)
        p.style = Paint.Style.STROKE; p.strokeWidth = line * .9f; p.color = if (mapOpen) accent else light; tri.rewind()      // a folded map
        val mw = smallR * .5f; val mh = smallR * .36f; val fold = smallR * .14f
        for (i in 0..3) { val x = stickX - mw + i * mw * 2 / 3; val d = if (i % 2 == 0) -fold / 2 else fold / 2; if (i == 0) tri.moveTo(x, mapY - mh + d) else tri.lineTo(x, mapY - mh + d) }
        for (i in 3 downTo 0) tri.lineTo(stickX - mw + i * mw * 2 / 3, mapY + mh + (if (i % 2 == 0) -fold / 2 else fold / 2)); tri.close(); c.drawPath(tri, p)
        for (i in 1..2) { val x = stickX - mw + i * mw * 2 / 3; val d = if (i % 2 == 0) -fold / 2 else fold / 2; c.drawLine(x, mapY - mh + d, x, mapY + mh + d, p) }
        p.style = Paint.Style.FILL
        ring(c, baseX, baseY, stickR, dark, grey, line)
        for (i in 0..3) { c.save(); c.rotate(i * 90f, baseX, baseY); tri.rewind(); val y = baseY - stickR * .84f; val a = stickR * .1f; tri.moveTo(baseX, y - a); tri.lineTo(baseX - a, y + a * .6f); tri.lineTo(baseX + a, y + a * .6f); tri.close(); p.color = grey; c.drawPath(tri, p); c.restore() }
        ring(c, baseX + knobX, baseY + knobY, stickR * .47f, Color.rgb(120, 60, 42), accent, line)
        val name = NAMES[camera]
        if (grip) { label(c, name, shutterX, topY, h * .045f, accent) } else {
            ring(c, shutterX, topY, smallR, dark, grey, line); label(c, name, shutterX, topY, h * (if (name.length > 4) .024f else .034f), accent)
            val lit = state[8] != 0
            ring(c, shutterX, shutterY, shutterR, dark, if (lit) Color.rgb(110, 236, 120) else light, line * 1.6f)
            p.color = if (shutterDown) Color.rgb(190, 186, 178) else light; c.drawCircle(shutterX, shutterY, shutterR * (if (shutterDown) .7f else .78f), p)
        }
        val age = SystemClock.uptimeMillis() - hintFrom
        if (age < 12000 && menu == Menu.NONE && !mapOpen && !picker) {
            val a = (255 * min(1f, (12000 - age) / 1500f)).toInt()
            label(c, "MOVE", stickX, stickY + stickR * 1.25f, small, light, a)
            label(c, "PAUSE", stickX, topY + smallR * 1.5f, small * .8f, light, a); label(c, "MAP", stickX, mapY + smallR * 1.5f, small * .8f, light, a)
            if (!grip) { label(c, "SHUTTER", shutterX, shutterY + shutterR * 1.25f, small, light, a); label(c, "CAMERA", shutterX, topY + smallR * 1.5f, small * .8f, light, a); label(c, "hold: all", shutterX, topY + smallR * 1.95f, small * .7f, grey, a) }
            p.color = Color.argb(a * 120 / 255, 0, 0, 0); val cy = picture.top + picture.height() * .2f
            c.drawRoundRect(picture.centerX() - h * .62f, cy - h * .075f, picture.centerX() + h * .62f, cy + h * .075f, h * .03f, h * .03f, p)
            label(c, GOALS[level - 1], picture.centerX(), cy - h * .028f, h * .038f, light, a)
            label(c, if (grip) "Half press until it beeps, then full press. No frame = too far" else "Drag to turn. Hold to focus, let go when it beeps. No frame = too far", picture.centerX(), cy + h * .03f, h * .03f, sand, a)
        }
        buttons = emptyList()
        if (picker) paintPicker(c)
    }

    // the cameras, four and three
    private fun tile(i: Int, r: RectF) { val top = i < 4; val n = if (top) 4 else 3; val k = if (top) i else i - 4; val tw = h * .3f; val th = h * .2f; val gap = h * .03f; val x = picture.centerX() + (k - (n - 1) / 2f) * (tw + gap); val y = h * (if (top) .32f else .32f) + (if (top) 0f else th + gap); r.set(x - tw / 2, y - th / 2, x + tw / 2, y + th / 2) }
    private val r1 = RectF()
    private fun paintPicker(c: Canvas) {
        p.color = Color.argb(150, 0, 0, 0); c.drawRect(picture, p)
        for (i in NAMES.indices) {
            tile(i, r1); val has = owned shr i and 1 == 1
            p.color = if (i == camera) accent else dark; c.drawRoundRect(r1, h * .03f, h * .03f, p)
            label(c, if (has) NAMES[i] else "?", r1.centerX(), r1.centerY() - h * .022f, h * .05f, if (!has) dim else if (i == camera) Color.BLACK else light)
            label(c, if (has) ABOUT[i] else "not found yet", r1.centerX(), r1.centerY() + h * .042f, h * .025f, if (!has) dim else if (i == camera) Color.BLACK else grey)
        }
    }

    // ------------------------------------------------------------ menus: a title, a line and rows of buttons
    private class Button(val r: RectF, val text: String, val main: Boolean, val stars: Int, val act: (() -> Unit)?)
    @Volatile private var buttons: List<Button> = emptyList()

    private fun paintMenu(c: Canvas) {
        if (menu == Menu.NONE) { buttons = emptyList(); return }
        val list = ArrayList<Button>(); val x = picture.centerX()
        fun button(cx: Float, y: Float, wide: Float, s: String, main: Boolean = false, stars: Int = -1, act: (() -> Unit)?) { list += Button(RectF(cx - wide, y - h * .055f, cx + wide, y + h * .055f), s, main, stars, act) }
        p.color = Color.argb(if (menu == Menu.SHEET) 235 else 165, 0, 0, 0); c.drawRect(picture, p)
        val total = state[1]; val time = "${state[7] / 60}:${"%02d".format(state[7] % 60)}"; val half = h * .27f; val off = h * .3f
        when (menu) {
            Menu.PAUSE -> {
                label(c, "Paused", x, h * .16f, h * .08f, sand); label(c, "${Progress.LEVELS[level - 1]}  ·  ${state[0]} of $total caught, ${state[12]} open the last gate", x, h * .26f, h * .034f)
                button(x, h * .37f, half * 1.1f, "Continue", true) { menu = Menu.NONE }
                button(x - off, h * .5f, half, "Restart level") { again() }
                button(x + off, h * .5f, half, "Levels") { menu = Menu.LEVELS }
                button(x - off, h * .63f, half, "Photos (${state[13]})", act = if (state[13] > 0) ({ openSheet() }) else null)
                button(x + off, h * .63f, half, "Difficulty: ${Progress.DIFFICULTY[progress.difficulty]}") { val d = (progress.difficulty + 1) % 3; progress.difficulty = d; commands += { Engine.setDifficulty(d) } }
                button(x - off, h * .76f, half, if (sounds.music) "Music: on" else "Music: off") { sounds.music = !sounds.music; progress.music = sounds.music }
                button(x + off, h * .76f, half, if (sounds.on) "Sounds: on" else "Sounds: off") { sounds.on = !sounds.on; progress.sound = sounds.on; if (sounds.on) sounds.play(Sounds.SHUTTER) }
                button(x, h * .89f, half, "Leave") { quit() }
            }
            Menu.LEVELS -> {
                label(c, "Where to?", x, h * .16f, h * .08f, sand)
                for (i in 1..3) { val open = i <= progress.unlocked; button(x, h * (.18f + i * .15f), h * .5f, if (open) "$i  ${Progress.LEVELS[i - 1]}" else "$i  ${Progress.LEVELS[i - 1]}  (finish level ${i - 1} first)", i == progress.unlocked, if (open) progress.stars(i) else -1, if (open) ({ go(i, false) }) else null) }
                button(x, h * .82f, half, "Difficulty: ${Progress.DIFFICULTY[progress.difficulty]}") { val d = (progress.difficulty + 1) % 3; progress.difficulty = d; commands += { Engine.setDifficulty(d) } }
            }
            Menu.WON -> {
                label(c, if (level < 3) "${Progress.LEVELS[level - 1]} is done!" else "You did it! All three levels!", x, h * .14f, h * .07f, sand)
                for (i in 0..2) star(c, x + (i - 1) * h * .15f, h * .29f, h * .055f, i < stars)
                label(c, "${state[0]} of $total caught  ·  $time  ·  ${state[14]} of ${state[9]} photos hit", x, h * .41f, h * .036f)
                label(c, "Stars: get out, catch everyone, hit with 3 of 4 photos", x, h * .475f, h * .028f, grey)
                if (level < 3) button(x, h * .6f, half * 1.1f, "Next: ${Progress.LEVELS[level]}", true) { go(level + 1, true) } else button(x, h * .6f, half * 1.1f, "Levels", true) { menu = Menu.LEVELS }
                button(x - off, h * .75f, half, "Photos (${state[13]})", act = if (state[13] > 0) ({ openSheet() }) else null)
                button(x + off, h * .75f, half, "Play again") { again() }
                button(x, h * .88f, half, "Leave") { quit() }
            }
            Menu.DEAD -> {
                label(c, "Battery empty", x, h * .2f, h * .085f, sand); label(c, "${state[0]} of $total caught", x, h * .31f, h * .04f)
                button(x, h * .46f, half * 1.1f, "Try again", true) { again() }
                button(x, h * .61f, half, "Difficulty: ${Progress.DIFFICULTY[progress.difficulty]}") { val d = (progress.difficulty + 1) % 3; progress.difficulty = d; commands += { Engine.setDifficulty(d) } }
                button(x - off, h * .76f, half, "Levels") { menu = Menu.LEVELS }
                button(x + off, h * .76f, half, "Leave") { quit() }
            }
            Menu.SHEET -> {
                sheet?.let { s ->
                    val room = RectF(h * .15f, h * .03f, w - h * .15f, h * .83f); val k = min(room.width() / s.width, room.height() / s.height)
                    r1.set(x - s.width * k / 2, room.centerY() - s.height * k / 2, x + s.width * k / 2, room.centerY() + s.height * k / 2); c.drawBitmap(s, null, r1, smooth)
                } ?: label(c, "Developing...", x, h * .45f, h * .05f, sand)
                button(x - off, h * .915f, half, "Save to gallery", true) { saveSheet() }
                button(x + off, h * .915f, half, "Close") { closeSheet() }
            }
            Menu.NONE -> {}
        }
        for (b in list) {
            p.color = if (b.act == null) Color.rgb(28, 28, 31) else if (b.main) accent else dark; c.drawRoundRect(b.r, h * .055f, h * .055f, p)
            val shift = if (b.stars >= 0) -h * .1f else 0f
            label(c, b.text, b.r.centerX() + shift, b.r.centerY(), h * .038f, if (b.act == null) dim else if (b.main) Color.BLACK else light)
            if (b.stars >= 0) for (i in 0..2) { star(c, b.r.right - h * (.21f - i * .07f), b.r.centerY(), h * .026f, i < b.stars) }
        }
        buttons = list
    }

    private fun openSheet() { sheet = null; menu = Menu.SHEET; commands += { sheet = ContactSheet.make(state[13], level, state[0], state[1], state[7]) } }
    private fun saveSheet() {
        val s = sheet ?: return; val l = level
        Thread { val ok = ContactSheet.save(context, s, l); post { Toast.makeText(context, if (ok) "Saved in Pictures/Rawr Doom" else "Could not save the photos", Toast.LENGTH_SHORT).show() } }.start()
    }
    private fun begin() { fresh = SystemClock.uptimeMillis(); hintFrom = fresh; phase = 0; picker = false; menu = Menu.NONE; letGo() }
    private fun again() { commands += { Engine.restart() }; begin() }
    private fun go(n: Int, keep: Boolean) { commands += { Engine.startLevel(n, keep) }; begin() }

    // ------------------------------------------------------------ touch
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> down(e.getPointerId(i), e.getX(i), e.getY(i))
            MotionEvent.ACTION_MOVE -> for (k in 0 until e.pointerCount) move(e.getPointerId(k), e.getX(k), e.getY(k))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> up(e.getPointerId(i), e.getX(i), e.getY(i))
            MotionEvent.ACTION_CANCEL -> letGo()
        }
        return true
    }

    private fun near(x: Float, y: Float, cx: Float, cy: Float, r: Float) = hypot(x - cx, y - cy) < r

    private fun down(id: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val role = when {
            menu != Menu.NONE -> Role.MENU
            picker -> Role.PICK
            near(x, y, stickX, mapY, smallR * 1.35f) -> Role.MAP
            near(x, y, stickX, topY, smallR * 1.35f) -> Role.PAUSE
            mapOpen -> Role.CLOSE_MAP
            !grip && near(x, y, shutterX, topY, smallR * 1.6f) -> Role.CAMERA
            grip && near(x, y, shutterX, topY, smallR * 1.6f) -> Role.CAMERA
            !grip && near(x, y, shutterX, shutterY, shutterR * 1.3f) -> Role.SHUTTER
            x < w * .42f -> Role.STICK
            else -> Role.TURN
        }
        fingers[id] = Finger(role, x, y, x, y, now)
        when (role) {
            Role.STICK -> { baseX = x.coerceAtLeast(stickR); baseY = y.coerceIn(stickR, h - stickR); knobX = 0f; knobY = 0f }
            Role.SHUTTER -> { shutterDown = true; touchFocus = true; touchHold = true; performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
            else -> {}
        }
    }

    private fun move(id: Int, x: Float, y: Float) {
        val f = fingers[id] ?: return
        when (f.role) {
            Role.STICK -> {
                var dx = x - baseX; var dy = y - baseY; val d = hypot(dx, dy); val m = stickR * .8f
                if (d > m) { dx *= m / d; dy *= m / d }
                knobX = dx; knobY = dy
                val dead = .12f; val k = min(1f, d / m); val g = if (k < dead) 0f else (k - dead) / (1 - dead) / k
                synchronized(lock) { forward = -dy / m * g; side = dx / m * g }
            }
            Role.TURN, Role.SHUTTER -> synchronized(lock) { turn += (x - f.x) / density * TURN }
            else -> {}
        }
        f.x = x; f.y = y
    }

    private fun up(id: Int, x: Float, y: Float) {
        val f = fingers.remove(id) ?: return
        val tap = hypot(x - f.downX, y - f.downY) < h * .06f
        when (f.role) {
            Role.STICK -> { baseX = stickX; baseY = stickY; knobX = 0f; knobY = 0f; synchronized(lock) { forward = 0f; side = 0f } }
            Role.SHUTTER -> { shutterDown = false; touchHold = false; photo { touchFocus = false } }
            Role.PAUSE -> if (near(x, y, stickX, topY, smallR * 2f)) pause()
            Role.MAP -> commands += { Engine.map(-1) }
            Role.CLOSE_MAP -> closeMap()
            Role.CAMERA -> if (!picker) commands += { Engine.nextCamera(1) }
            Role.PICK -> if (tap) {
                val r = RectF()
                for (i in NAMES.indices) { tile(i, r); if (r.contains(x, y) && owned shr i and 1 == 1) commands += { Engine.selectCamera(i) } }
                picker = false
            }
            Role.MENU -> if (tap) buttons.firstOrNull { it.r.contains(x, y) }?.act?.invoke()
            Role.TURN -> {}
        }
    }

    /** One photo; the focus is let go a moment later so the picture still counts as focused. */
    private fun photo(done: () -> Unit) {
        if (camera != BURST) { commands += { Engine.shoot() }; postDelayed({ done() }, 120) } else done()
    }

    /** The big button of the open menu: what the shutter does there. */
    private fun mainButton() { buttons.firstOrNull { it.main }?.act?.invoke() }

    // ------------------------------------------------------------ the Photography Kit grip (the volume keys stay volume)
    fun key(code: Int, down: Boolean, e: KeyEvent): Boolean {
        val first = down && e.repeatCount == 0
        when (code) {
            KeyEvent.KEYCODE_CAMERA -> {                                                   // full press
                grip = true
                if (mapOpen) { if (first) closeMap(); return true }
                if (menu != Menu.NONE) { if (first && menu != Menu.SHEET) mainButton() } else if (first) { keyHold = true; if (camera != BURST) commands += { Engine.shoot() } } else if (!down) keyHold = false
            }
            KeyEvent.KEYCODE_FOCUS -> { grip = true; halfPress = down }                     // half press
            KeyEvent.KEYCODE_ZOOM_IN -> { grip = true; if (first) commands += { Engine.nextCamera(1) } }
            KeyEvent.KEYCODE_ZOOM_OUT -> { grip = true; if (first) commands += { Engine.nextCamera(-1) } }
            KeyEvent.KEYCODE_MEDIA_RECORD -> { if (first && menu == Menu.NONE) { picker = false; commands += { Engine.map(-1) } } }     // the grip's red button, which only reaches Rawr
            KeyEvent.KEYCODE_F11, KeyEvent.KEYCODE_F12 -> if (first && context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) commands += { Engine.test(code - KeyEvent.KEYCODE_F11 + 1) }   // the automatic test
            else -> return false
        }
        return true
    }

    companion object {
        private const val TURN = .42f                       // degrees per dp of thumb movement
        private const val BURST = 4
        private val NAMES = arrayOf("PHONE", "0.5x", "1x", "5x", "BURST", "FLASH", "VIEW")
        private val ABOUT = arrayOf("close, no film", "the whole group", "all-round", "far away, zooms", "hold to shoot", "all around you", "slow, sees all")
        private val GOALS = arrayOf("Find the wide lens, catch 18, reach the boat", "Find the flash gun, catch 20, reach the lift", "Catch 24 and find the film lab")
    }
}
