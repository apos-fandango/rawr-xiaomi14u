package com.rawr.camera.integration

/**
 * When Video may open after a photo (Dec 30): once nothing of the photo needs the camera or the GPU any more. The wait
 * for a photo's frames ("Hold still") counts for [holdLimitMs] at most when nothing else is going on: a hold that never
 * ends must not keep Video away.
 */
internal class PhotoWait(private val holdLimitMs: Long) {
    private var holdingSince = -1L

    /** [working]: a press, an exposure or GPU work; [holding]: frames still due. */
    fun over(working: Boolean, holding: Boolean, nowMs: Long): Boolean {
        if (working || !holding) {
            holdingSince = -1L
            return !working
        }
        if (holdingSince < 0L) holdingSince = nowMs
        return nowMs - holdingSince >= holdLimitMs
    }
}
