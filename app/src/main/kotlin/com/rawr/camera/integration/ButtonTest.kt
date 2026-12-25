package com.rawr.camera.integration

import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Xiaomi 14 Ultra Photography Kit: what its controls ask the capture screen to do. */
object GripEvents {
    /** Zoom lever: the lens pill one step (+1 longer, -1 wider). */
    val lensSteps = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** Zoom lever held: +1 tele, -1 wide, 0 let go (smooth zoom). */
    val zoomHeld = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Set by the capture screen while the lever zooms smoothly (Photo / Pro with Smooth zoom): no lens steps then. */
    @Volatile var leverZooms: Boolean = false

    /**
     * Set by the capture screen (Nov 29): a new lever press (+1 / -1) it handles itself (menu navigation, a control
     * the lever is set to). Called on the main thread; true = handled, no lens step and no smooth zoom for that press.
     */
    @Volatile var leverRouter: ((Int) -> Boolean)? = null
    /** Set by the capture screen (Nov 29): a grip action it handles itself (main thread); true = handled. */
    @Volatile var router: ((Action) -> Boolean)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var leverTaken = false

    /** The lever pressed (+1 / -1) or let go (0): a lens step on a new press unless it zooms smoothly. */
    fun lever(direction: Int) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            main.post { lever(direction) }
            return
        }
        if (direction == 0) {
            leverTaken = false
            zoomHeld.value = 0
            return
        }
        if (zoomHeld.value == direction || (leverTaken && zoomHeld.value == 0)) return
        if (leverRouter?.invoke(direction) == true) {
            leverTaken = true
            zoomHeld.value = 0
            return
        }
        if (!leverZooms) lensSteps.tryEmit(direction)
        zoomHeld.value = direction
    }
    /** Dial: clicks (+ / -) for the control chosen in Settings. */
    val dialSteps = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 16)
    /**
     * ShutterRelease: the full press let go (ends a burst). RecordRelease: the red button let go (hold-to-lock).
     * FocusRelease (Dec 25): the half press let go (its focus and exposure hold ends).
     */
    enum class Action { Focus, FocusRelease, Shutter, ShutterRelease, Record, RecordRelease }
    val actions = kotlinx.coroutines.flow.MutableSharedFlow<Action>(extraBufferCapacity = 16)
    /** Set by the capture screen while the shutter does something else (a Pano set, a timed burst): the grip's full press does that too. */
    @Volatile var shutterOverride: (() -> Boolean)? = null
}

/**
 * X14U button test (Tools → Button test): shows every key press and every dial / wheel event that reaches the app,
 * with its code, scan code and device, so the Photography Kit's controls can be mapped. While on, nothing else acts on
 * those events (Back still works). Each line also goes to the log ("RawrButtons").
 */
object ButtonTest {
    private const val MAX_LINES = 16
    private val enabledFlow = MutableStateFlow(false)
    private val linesFlow = MutableStateFlow<List<String>>(emptyList())
    val enabled: StateFlow<Boolean> = enabledFlow.asStateFlow()
    val lines: StateFlow<List<String>> = linesFlow.asStateFlow()

    fun setEnabled(on: Boolean) {
        enabledFlow.value = on
        if (on) linesFlow.value = emptyList() else GripUsbReader.stop()
    }

    /** A line from elsewhere (the raw USB reader); thread-safe. */
    fun note(line: String) = add(line)

    /** True when the event was recorded (and must not act). */
    fun onKey(event: KeyEvent): Boolean {
        if (!enabledFlow.value || event.keyCode == KeyEvent.KEYCODE_BACK) return false
        val action = when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount > 0) "repeat ${event.repeatCount}" else "down"
            KeyEvent.ACTION_UP -> "up"
            else -> "action ${event.action}"
        }
        // Repeats only once in a while, so a held key doesn't flood the list.
        if (event.repeatCount > 0 && event.repeatCount % 10 != 0) return true
        // Flags and meta state too: the grip's dial sends the same key both ways, so any difference counts.
        add("${KeyEvent.keyCodeToString(event.keyCode)} (${event.keyCode}) $action · scan ${event.scanCode} · " +
            "flags 0x${Integer.toHexString(event.flags)} · meta 0x${Integer.toHexString(event.metaState)} · " +
            "source 0x${Integer.toHexString(event.source)} · ${device(event.device)}")
        return true
    }

    fun onMotion(event: MotionEvent): Boolean {
        if (!enabledFlow.value) return false
        // Touches on the screen are not buttons.
        if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return false
        val axes = mutableListOf<String>()
        event.device?.motionRanges?.forEach { range ->
            val v = event.getAxisValue(range.axis)
            if (v != 0f) axes += "${MotionEvent.axisToString(range.axis)}=${"%.2f".format(v)}"
        }
        for (axis in intArrayOf(MotionEvent.AXIS_SCROLL, MotionEvent.AXIS_VSCROLL, MotionEvent.AXIS_HSCROLL, MotionEvent.AXIS_WHEEL)) {
            val v = event.getAxisValue(axis)
            val name = MotionEvent.axisToString(axis)
            if (v != 0f && axes.none { it.startsWith("$name=") }) axes += "$name=${"%.2f".format(v)}"
        }
        add("${MotionEvent.actionToString(event.actionMasked)} ${axes.joinToString(" ").ifEmpty { "no axis" }} · " +
            "source 0x${Integer.toHexString(event.source)} · ${device(event.device)}")
        return true
    }

    private fun device(device: InputDevice?): String =
        if (device == null) "no device" else "${device.name} (id ${device.id}, vendor ${device.vendorId}, product ${device.productId})"

    private fun add(line: String) {
        Log.i("RawrButtons", line)
        linesFlow.update { (listOf(line) + it).take(MAX_LINES) }
    }
}
