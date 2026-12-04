package com.rawr.camera.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.rawr.camera.night.NightPlan
import com.rawr.camera.night.NightSettings
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.Timer

/**
 * X14U Night (Dec 4): the buttons right of the shutter, like Burst's FPS / PRE: the TIME (AUTO, 30 S … 6 MIN), then
 * the plan (moon; AUTO / LOW LIGHT / ASTRO) in the FILM button's place (user, Dec 4: film stays on its plate as in
 * Photo; the camera switch stays left). What the plan will take shows in the viewfinder. Inert while a run goes.
 */
@Composable
internal fun X14uNightToggles(enabled: Boolean, pillModifier: Modifier) {
    val plan by NightSettings.plan.collectAsState()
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
}
