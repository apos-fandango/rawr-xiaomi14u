package com.rawr.camera.integration

/**
 * X14U (Dec 28, user): a press of the grip's shutter brings the shooting screen back from the gallery, when the photo
 * was opened with Rawr's thumbnail. Rawr goes on reading the grip meanwhile; a half press is enough, as on a camera.
 * That press only comes back: nothing focuses or shoots until the button has been let go.
 */
internal class GripReview {
    @Volatile private var onPress: (() -> Unit)? = null
    @Volatile private var held = false
    /** The grip isn't the shooting screen's now. */
    val away: Boolean get() = onPress != null || held

    fun start(onPress: () -> Unit) {
        held = false
        this.onPress = onPress
    }

    fun clear() {
        onPress = null
        held = false
    }

    /** The shooting screen is back by another way: the grip is its own again. A press still held stays taken. */
    fun returned() {
        onPress = null
    }

    /** New state of the shutter's two stages ([HALF], [FULL]); true = taken, not for the shooting screen. */
    fun take(before: Set<Int>, now: Set<Int>): Boolean {
        val press = onPress
        val down = HALF in now || FULL in now
        if (press != null) {
            if (down && HALF !in before && FULL !in before) {
                held = true
                onPress = null
                press()
            }
            return true
        }
        if (!held) return false
        if (!down) held = false
        return true
    }

    companion object {
        const val HALF = 528
        const val FULL = 212
    }
}
