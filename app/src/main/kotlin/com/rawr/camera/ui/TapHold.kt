package com.rawr.camera.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.rawr.camera.model.FocusMode
import com.rawr.camera.model.FocusUiState
import com.rawr.camera.model.TargetStatus
import kotlinx.coroutines.delay

/**
 * X14U (user, Dec 29: "add a countdown timer for the hold focus for in the focus pill"): until when a tap holds focus, as
 * [FocusUiState.holdEndMs]; 0 when nothing is held, in AF-L and MF, and as soon as the box is let go.
 */
internal fun heldUntil(focus: FocusUiState): Long =
    if (focus.mode == FocusMode.Af && focus.status != TargetStatus.Hidden) focus.holdEndMs else 0L

/** Whole seconds left, rounded up; 1 until the camera itself ends the hold. */
internal fun tapHoldSeconds(endMs: Long, nowMs: Long): Long = ((endMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)

/** "10s" … "1s", "TAP" for a hold until the next tap, null when nothing is held. */
internal fun tapHoldText(endMs: Long, nowMs: Long): String? = when {
    endMs == 0L -> null
    endMs < 0L -> "TAP"
    else -> "${tapHoldSeconds(endMs, nowMs)}s"
}

/** [tapHoldText] now, renewed each time a second is over. Read in the cell itself, so only that is drawn again. */
@Composable
internal fun rememberTapHoldText(endMs: Long): String? {
    var now by remember(endMs) { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(endMs) {
        while (endMs > 0L) {
            now = SystemClock.uptimeMillis()
            val left = endMs - now
            if (left <= 1000L) break
            delay(left - (tapHoldSeconds(endMs, now) - 1L) * 1000L)
        }
    }
    return tapHoldText(endMs, now)
}
