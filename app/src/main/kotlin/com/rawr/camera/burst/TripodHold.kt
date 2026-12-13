package com.rawr.camera.burst

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * X14U (Dec 13): OIS off while a tripod sequence runs: a timed burst run or an exposure bracket set. The user's tests
 * on a tripod: with OIS on the picture jumped up to ~4 px between shots (the stabilised lens settled differently each
 * time), ~0.8 px with it off. The settings sync (CaptureSettingsSync) turns OIS off while [active] and gives the
 * user's setting back after. Counted, so two holders can overlap.
 */
object TripodHold {
    private var holders = 0
    private val flow = MutableStateFlow(false)
    val active: StateFlow<Boolean> = flow.asStateFlow()

    @Synchronized fun acquire() {
        holders++
        flow.value = true
    }

    @Synchronized fun release() {
        holders = (holders - 1).coerceAtLeast(0)
        flow.value = holders > 0
    }
}
