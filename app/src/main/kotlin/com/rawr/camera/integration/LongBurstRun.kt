package com.rawr.camera.integration

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Dec 14 (user: a 30-frame Rexture at 30 s on 3.2x couldn't be stopped): true while a long-exposure merge (shutter
 * past the viewfinder cap, several frames taken after the press) is taking its frames. The shutter then shows a
 * stop square, and a press stops it; the frames already in are merged.
 */
object LongBurstRun {
    val active = MutableStateFlow(false)
}
