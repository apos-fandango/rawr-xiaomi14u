package com.rawr.camera.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.rawr.camera.architecture.ToggleFilmSim
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.night.NightPlan
import com.rawr.camera.night.NightSettings
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.MovieFilter
import com.rawr.camera.ui.icons.outlined.Timer

/**
 * X14U Night (Dec 4, mockup v2): the plan button left of the shutter, in the camera switch's place (Night is the
 * back 1x): AUTO / LOW LIGHT / ASTRO. Inert while a run is going.
 */
@Composable
internal fun X14uNightPlanPill(enabled: Boolean, pillModifier: Modifier) {
    val plan by NightSettings.plan.collectAsState()
    CompactSidePill(
        icon = X14uIcons.Moon,
        label = plan.label,
        active = plan != NightPlan.Auto,
        testTag = "capture_x14u_night_plan",
        contentDescription = "Night plan ${plan.label.lowercase()}. Tap to change.",
        onClick = { if (enabled) NightSettings.cyclePlan() },
        minWidth = SidePillWidth,
        modifier = pillModifier
    )
}

/** Night: right of the shutter, the TIME (AUTO, 30 S … 6 MIN) and FILM, as Burst's FPS / PRE sit there. */
@Composable
internal fun X14uNightToggles(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    onOpenFilmSimSettings: () -> Unit,
    enabled: Boolean,
    pillModifier: Modifier
) {
    val time by NightSettings.timeS.collectAsState()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        val timeLabel = NightSettings.timeLabel(time)
        CompactSidePill(
            icon = Icons.Outlined.Timer,
            label = timeLabel,
            active = time > 0,
            testTag = "capture_x14u_night_time",
            contentDescription = "Night time ${timeLabel.lowercase()}. Tap to change.",
            onClick = { if (enabled) NightSettings.cycleTime() },
            minWidth = SidePillWidth,
            modifier = pillModifier
        )
        CompactSidePill(
            icon = Icons.Outlined.MovieFilter,
            label = "FILM",
            active = state.filmSimEnabled,
            testTag = "capture_x14u_night_film",
            contentDescription = if (state.filmSimEnabled) "Film simulation on. Tap to turn off. Long press for settings."
            else "Film simulation off. Tap to turn on. Long press for settings.",
            onClick = { if (enabled) dispatch(ToggleFilmSim) },
            onLongClick = onOpenFilmSimSettings,
            onLongClickLabel = "Film simulation settings",
            minWidth = SidePillWidth,
            modifier = pillModifier
        )
    }
}
