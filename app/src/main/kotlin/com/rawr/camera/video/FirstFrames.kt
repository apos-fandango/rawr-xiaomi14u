package com.rawr.camera.video

/** Frames a take has at least; without any the encoder gives no file ("missing csd-0"). */
internal const val MIN_TAKE_FRAMES = 5L

/** Waits until [submitted] frames reached the encoder, at most [timeoutMs]. Returns how long it waited (ms). */
internal fun waitForFirstFrames(
    submitted: () -> Long,
    timeoutMs: Long = 1_500,
    stepMs: Long = 20,
    sleep: (Long) -> Unit = { Thread.sleep(it) }
): Long {
    var waited = 0L
    while (waited < timeoutMs && submitted() < MIN_TAKE_FRAMES) {
        sleep(stepMs)
        waited += stepMs
    }
    return waited
}
