package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.AspectRatio
import com.rawr.camera.ui.icons.outlined.Crop
import com.rawr.camera.ui.icons.outlined.Hd
import com.rawr.camera.ui.icons.outlined.HighQuality
import com.rawr.camera.ui.icons.outlined.Settings
import com.rawr.camera.ui.icons.outlined.SlowMotionVideo
import com.rawr.camera.ui.icons.outlined.Thermostat
import com.rawr.camera.ui.icons.outlined.Timer
import com.rawr.camera.ui.icons.outlined.TimerOff
import com.rawr.camera.ui.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawr.camera.architecture.CancelSelfTimer
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.CycleOutputFormat
import com.rawr.camera.architecture.CycleSelfTimer
import com.rawr.camera.architecture.CycleVideoFps
import com.rawr.camera.architecture.CycleVideoResolution
import com.rawr.camera.architecture.ToggleMonitorPanel
import com.rawr.camera.architecture.ToggleWhiteBalancePanel
import com.rawr.camera.model.CaptureMode
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.WhiteBalanceMode
import com.rawr.camera.settings.model.SelfTimer
import com.rawr.camera.video.VideoResolutionMode

@Composable
internal fun CaptureTopBar(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    onOpenSettings: () -> Unit,
    videoLocked: Boolean = false,
    /** X14U: LOG lives in the shutter row of the new capture screen. */
    showLog: Boolean = true,
    /** X14U: lens option toggles (DCG, 50 MP), before Settings. */
    toggles: @Composable RowScope.() -> Unit = {},
    /** How many slots [toggles] fills, so the video chevron can be centred. */
    toggleCount: Int = 0,
    /**
     * X14U tools panel: non-null shows its arrow in the eye's place (accent, pointing up, while open) and drops the
     * WB and Settings buttons, which live in the panel.
     */
    toolsOpen: Boolean? = null,
    onToggleTools: () -> Unit = {},
    /** X14U: the crop chip opens the video crop panel (null: the chip cycles 1080p / 4K / Open Gate). */
    onVideoCrop: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** X14U video: over the picture, so only a light shade. */
    transparent: Boolean = false,
    /** X14U Burst (Dec 2): its file format in the format button's place; null outside Burst. */
    burstFormat: com.rawr.camera.burst.BurstFormat? = null,
    onBurstFormat: () -> Unit = {},
    /** X14U Burst and Pano (Dec 3): the lens toggle (DCG) at the far right, empty slots before it. */
    togglesFarRight: Boolean = false,
    /** X14U video (Nov 19): the items step in by this much a side, clear of the picture's top corner marks. */
    sideInset: androidx.compose.ui.unit.Dp = 0.dp,
    /** X14U flash (Dec 5): the flash (stills) or torch (video) button beside the timer; null: none (Night, Burst, Pano). */
    flash: TopBarFlash? = null,
    /** X14U Burst (Dec 11): the intervalometer button in the timer's place; null outside Burst. */
    interval: TopBarInterval? = null,
    /** X14U Burst (Dec 13): exposure bracketing on / off, right of the chevron in a free slot; null outside Burst. */
    bracket: TopBarBracket? = null
) {
    val haptics = LocalCaptureHaptics.current
    // Dec 13: in Burst the right side holds BKT plus the toggles (at least one slot): 1 + max(1, toggles). The left
    // has format and timer, plus the bar's own padding past two toggles (below); BKT needs one more when there are
    // two or more toggles, so the chevron stays centred.
    val burstLeftPad = if (burstFormat != null && bracket != null && toggleCount >= 2) 1 else 0
    Row(
        modifier
            .fillMaxWidth()
            // Classic: the body draws the metal plate under the bar.
            .background(if (isClassicStyle()) Color.Transparent else if (transparent) Color.Black.copy(alpha = .18f) else CaptureColors.Surface)
            .height(CaptureDimens.TopBarHeight)
            .padding(horizontal = sideInset),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // X14U video: the chevron is centred, so both sides get the same number of slots (empty ones fill the
        // shorter side): left resolution, fps (and LOG), right the timer and the lens toggles.
        // Dec 5 (user): left the timer (and the torch), right resolution, fps (LOG) and the toggles.
        val videoLeftSlots = 1 + (if (flash != null) 1 else 0)
        val videoRightSlots = 2 + (if (showLog) 1 else 0) + toggleCount
        val videoRes: @Composable () -> Unit = {
                VideoTopBarChoice(
                    icon = if (onVideoCrop != null) Icons.Outlined.Crop else state.videoCrop.bitrateClass().topBarIcon(),
                    label = if (onVideoCrop != null) state.videoCrop.chipLabel else state.videoCrop.bitrateClass().topBarLabel(),
                    testTag = CaptureTestTags.TOPBAR_VIDEO_RESOLUTION,
                    description = "Video crop ${state.videoCrop.chipLabel.replace('\n', ' ')}. Tap to change.",
                    enabled = !videoLocked,
                    orientation = state.orientation,
                    // X14U: crop and frame rate turn as one piece (icon and label) in landscape.
                    rotateLabel = false,
                    rotateIcon = false,
                    rotateWhole = true,
                    onClick = {
                        haptics.selection()
                        if (onVideoCrop != null) onVideoCrop() else dispatch(CycleVideoResolution)
                    }
                )
        }
        val videoFpsButton: @Composable () -> Unit = {
                VideoTopBarChoice(
                    icon = Icons.Outlined.SlowMotionVideo,
                    label = "${state.videoFps}",
                    testTag = CaptureTestTags.TOPBAR_VIDEO_FPS,
                    description = "Video frame rate ${state.videoFps} fps. Tap to change.",
                    enabled = !videoLocked,
                    orientation = state.orientation,
                    rotateLabel = false,
                    rotateIcon = false,
                    rotateWhole = true,
                    onClick = {
                        haptics.selection()
                        dispatch(CycleVideoFps)
                    }
                )
        }
        val videoSettings: @Composable RowScope.() -> Unit = {
            TopBarSlot { videoRes() }
            TopBarSlot { videoFpsButton() }
            if (showLog) TopBarSlot {
                TextButton(
                    onClick = { haptics.selection(); dispatch(com.rawr.camera.architecture.ToggleVideoLog) },
                    enabled = !videoLocked,
                    modifier = Modifier.size(48.dp).testTag(CaptureTestTags.TOPBAR_VIDEO_LOG)
                        .semantics {
                            contentDescription = "LOG recording"
                            role = Role.Switch
                            toggleableState = ToggleableState(state.videoLogEnabled)
                        },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("LOG", fontFamily = CaptureMono, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        color = if (state.videoLogEnabled) CaptureColors.Accent else topBarMuted,
                        modifier = Modifier.uprightInLandscape(state.orientation))
                }
            }
        }
        // Photo, Burst and Pano (Nov 19): two slots left of the chevron, the lens toggles right of it; empty slots
        // fill the shorter side (Burst / Pano hide 50 MP, some lenses have no toggles), so the chevron stays centred.
        val stills = state.captureMode != CaptureMode.Video && toolsOpen != null
        if (stills) repeat((toggleCount - 2).coerceAtLeast(0)) { TopBarSlot {} }
        if (state.captureMode == CaptureMode.Video) {
            if (toolsOpen != null) {
                // X14U (Dec 5, user): laid out as Photo's bar: timer and torch where Photo's timer and flash sit
                // (left of the centred chevron), resolution and frame rate right of it, the lens toggle (DCG) where
                // Photo's DCG sits.
                // Dec 5 (user, second pass): spread across the left half, the timer where Photo's format sits and the
                // torch midway to the chevron, not bunched by the chevron.
                BoxWithConstraints(Modifier.weight(2f).fillMaxHeight()) {
                    Box(placedAt(maxWidth, if (flash != null) .25f else .75f)) {
                        SelfTimerTopBarChoice(state = state, dispatch = dispatch, orientation = state.orientation)
                    }
                    if (flash != null) Box(placedAt(maxWidth, .75f)) { TopBarFlashButton(flash, state.orientation) }
                }
            } else {
                videoSettings()
                TopBarSlot {
                    SelfTimerTopBarChoice(
                        state = state,
                        dispatch = dispatch,
                        orientation = state.orientation
                    )
                }
            }
        } else if (burstFormat != null && interval?.on == true) {
            // X14U Burst with the intervalometer on (Dec 11): its photos are Photo's, so Photo's format (DNG / JPEG).
            TopBarSlot { PhotoFormatButton(state, dispatch) }
            TopBarSlot { IntervalTopBarButton(interval, state.orientation) }
            repeat(burstLeftPad) { TopBarSlot {} }
        } else if (burstFormat != null) {
            // X14U Burst (Dec 2): its file format in the photo format's place, styled the same; speed and PRE are
            // buttons beside the shutter.
            TopBarSlot {
                TextButton(
                    onClick = {
                        haptics.selection()
                        onBurstFormat()
                    },
                    modifier = Modifier.size(48.dp).testTag("capture_x14u_burst_format")
                        .semantics {
                            contentDescription = when (burstFormat) {
                                com.rawr.camera.burst.BurstFormat.Jpeg -> "Burst saves JPEG (RAW kept privately for 7 days). Tap for JPEG and DNG."
                                com.rawr.camera.burst.BurstFormat.JpegDng -> "Burst saves JPEG and DNG. Tap for RAW only."
                                com.rawr.camera.burst.BurstFormat.Raw -> "Burst saves RAW only, developed later. Tap for JPEG."
                            }
                        },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        when (burstFormat) {
                            com.rawr.camera.burst.BurstFormat.Jpeg -> "JPEG"
                            com.rawr.camera.burst.BurstFormat.JpegDng -> "DNG +\nJPEG"
                            com.rawr.camera.burst.BurstFormat.Raw -> "RAW"
                        },
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        lineHeight = 13.sp,
                        color = CaptureColors.Accent,
                        fontFamily = CaptureMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.uprightInLandscape(state.orientation)
                    )
                }
            }
            // The timer's place: the intervalometer (Dec 11; Burst itself is hold-to-shoot, no self-timer).
            TopBarSlot { if (interval != null) IntervalTopBarButton(interval, state.orientation) }
            repeat(burstLeftPad) { TopBarSlot {} }
        } else if (toolsOpen != null) {
            // X14U (Dec 5, user): the format and the timer (and the flash) share the two slots left of the centred
            // chevron, spaced evenly from the format to the chevron; without a flash the timer sits midway as before.
            BoxWithConstraints(Modifier.weight(2f).fillMaxHeight()) {
                // Centres at 1/4 of the region (the format), then evenly to the chevron's centre (1/4 slot past it).
                // Each item is centred on its point whatever its width.
                val regionW = maxWidth
                fun at(f: Float) = placedAt(regionW, f)
                Box(at(.25f)) {
                    // A DNG-only (200 MP) lens pins the button to DNG; the saved choice returns on other lenses.
                    val dngOnly = state.capabilities.dngOnly
                    val format = com.rawr.camera.model.CaptureOutputFormat.from(state.dngEnabled, state.jpegEnabled, dngOnly)
                    TextButton(
                        onClick = {
                            haptics.selection()
                            dispatch(CycleOutputFormat)
                        },
                        enabled = !dngOnly,
                        modifier = Modifier.size(48.dp).testTag(CaptureTestTags.TOPBAR_JPEG)
                            .semantics {
                                contentDescription = if (dngOnly) "Output format: RAW only on this lens"
                                else "Output format: ${format.label}. Tap to cycle formats"
                            },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(
                            when (format) {
                                // Dec 14 (user): "RAW", as Burst's button says it.
                                com.rawr.camera.model.CaptureOutputFormat.Dng -> "RAW"
                                com.rawr.camera.model.CaptureOutputFormat.DngAndJpeg -> "DNG +\nJPEG"
                                com.rawr.camera.model.CaptureOutputFormat.Jpeg -> "JPEG"
                            },
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            lineHeight = 13.sp,
                            color = CaptureColors.Accent,
                            fontFamily = CaptureMono,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.uprightInLandscape(state.orientation)
                        )
                    }

                }
                if (flash == null) {
                    Box(at(.75f)) {
                        SelfTimerTopBarChoice(state = state, dispatch = dispatch, orientation = state.orientation)
                    }
                } else {
                    Box(at(7f / 12f)) {
                        SelfTimerTopBarChoice(state = state, dispatch = dispatch, orientation = state.orientation)
                    }
                    Box(at(11f / 12f)) { TopBarFlashButton(flash, state.orientation) }
                }
            }
        } else {
            TopBarSlot {
                // A DNG-only (200 MP) lens pins the button to DNG; the saved choice returns on other lenses.
                val dngOnly = state.capabilities.dngOnly
                val format = com.rawr.camera.model.CaptureOutputFormat.from(state.dngEnabled, state.jpegEnabled, dngOnly)
                TextButton(
                    onClick = {
                        haptics.selection()
                        dispatch(CycleOutputFormat)
                    },
                    enabled = !dngOnly,
                    modifier = Modifier.size(48.dp).testTag(CaptureTestTags.TOPBAR_JPEG)
                        .semantics {
                            contentDescription = if (dngOnly) "Output format: RAW only on this lens"
                            else "Output format: ${format.label}. Tap to cycle formats"
                        },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        when (format) {
                            // Dec 14 (user): "RAW", as Burst's button says it.
                                com.rawr.camera.model.CaptureOutputFormat.Dng -> "RAW"
                            com.rawr.camera.model.CaptureOutputFormat.DngAndJpeg -> "DNG +\nJPEG"
                            com.rawr.camera.model.CaptureOutputFormat.Jpeg -> "JPEG"
                        },
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        lineHeight = 13.sp,
                        color = CaptureColors.Accent,
                        fontFamily = CaptureMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.uprightInLandscape(state.orientation)
                    )
                }
            }
            TopBarSlot {
                SelfTimerTopBarChoice(state = state, dispatch = dispatch, orientation = state.orientation)
            }
        }
        if (toolsOpen == null) TopBarSlot {
            IconToggleButton(
                checked =
                    state.whiteBalancePanelOpen ||
                        state.whiteBalanceMode != WhiteBalanceMode.Auto,
                onCheckedChange = {
                    haptics.selection()
                    dispatch(ToggleWhiteBalancePanel)
                },
                modifier = Modifier.testTag(CaptureTestTags.TOPBAR_WHITE_BALANCE)
                    .semantics { contentDescription = "White balance" },
                colors =
                    IconButtonDefaults.iconToggleButtonColors(
                        contentColor = topBarMuted,
                        checkedContentColor = CaptureColors.Accent
                    )
            ) {
                Icon(
                    Icons.Outlined.Thermostat,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp).uprightInLandscape(state.orientation)
                )
            }
        }
        if (toolsOpen != null) {
          TopBarSlot {
            Box(
                Modifier
                    .size(44.dp, 26.dp)
                    .background(androidx.compose.ui.graphics.Color.White.copy(alpha = .1f), androidx.compose.foundation.shape.RoundedCornerShape(13.dp))
                    .captureClickable(shape = androidx.compose.foundation.shape.RoundedCornerShape(13.dp), enabled = !videoLocked) {
                        haptics.selection()
                        onToggleTools()
                    }
                    .testTag("capture_topbar_tools")
                    .semantics { contentDescription = if (toolsOpen) "Close tools" else "Open tools" },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (toolsOpen) X14uIcons.ChevronUp else X14uIcons.ChevronDown,
                    contentDescription = null,
                    tint = if (toolsOpen) CaptureColors.Accent else topBarMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
          }
            // Video (Dec 5, user): resolution, frame rate and the lens toggles (DCG) spread evenly across the right
            // half, each in an equal share of it, as the timer and torch are on the left.
            if (state.captureMode == CaptureMode.Video) BoxWithConstraints(Modifier.weight(2f).fillMaxHeight()) {
                val regionW = maxWidth
                val n = 2 + toggleCount
                fun share(i: Int) = (2f * i + 1f) / (2f * n)
                Box(placedAt(regionW, share(0))) { videoRes() }
                Box(placedAt(regionW, share(1))) { videoFpsButton() }
                if (toggleCount > 0) Box(placedAt(regionW, (2f + toggleCount / 2f) / n)) {
                    Row(Modifier.width(regionW * toggleCount / n).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) { toggles() }
                }
            }
        } else TopBarSlot {
            IconToggleButton(
                checked = state.monitorPanelOpen || state.armedOverlays.isNotEmpty() ||
                    state.falseColorManual || state.activeScopes.isNotEmpty(),
                onCheckedChange = {
                    haptics.selection()
                    dispatch(ToggleMonitorPanel)
                },
                modifier = Modifier.testTag(CaptureTestTags.TOPBAR_MONITOR)
                    .semantics { contentDescription = "Monitoring and overlays" },
                colors =
                    IconButtonDefaults.iconToggleButtonColors(
                        contentColor = topBarMuted,
                        checkedContentColor = CaptureColors.Accent
                    )
            ) {
                Icon(
                    Icons.Outlined.Visibility,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp).uprightInLandscape(state.orientation)
                )
            }
        }
        // X14U (Dec 2): in Burst the empty slots come first, so its toggle (DCG) sits at the far right, mirroring the
        // format button at the far left. Dec 3: Pano too.
        if (stills && (burstFormat != null || togglesFarRight)) {
            // Dec 13 (user: on 120 mm the 50MP toggle took BKT's slot, so bracketing couldn't be turned off): BKT always
            // right of the chevron; the toggles after it (empty slots before them as before).
            if (bracket != null) TopBarSlot { BracketTopBarButton(bracket, state.orientation) }
            repeat(((if (bracket != null) 1 else 2) - toggleCount).coerceAtLeast(0)) { TopBarSlot {} }
            toggles()
        } else if (!(state.captureMode == CaptureMode.Video && toolsOpen != null)) {
            toggles()
            if (stills) repeat((2 - toggleCount).coerceAtLeast(0)) { TopBarSlot {} }
        }
        if (toolsOpen == null) TopBarSlot {
            IconButton(
                enabled = !videoLocked,
                onClick = {
                    haptics.selection()
                    onOpenSettings()
                },
                modifier = Modifier.testTag(CaptureTestTags.TOPBAR_SETTINGS)
                    .semantics { contentDescription = "Open Settings" },
                colors = IconButtonDefaults.iconButtonColors(contentColor = topBarMuted.copy(alpha = .82f))
            ) {
                Icon(
                    Icons.Outlined.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(21.dp).uprightInLandscape(state.orientation)
                )
            }
        }
    }
}

private fun VideoResolutionMode.topBarIcon(): ImageVector = when (this) {
    VideoResolutionMode.HD1080 -> Icons.Outlined.Hd
    VideoResolutionMode.UHD4K -> Icons.Outlined.HighQuality
    VideoResolutionMode.OPEN_GATE -> Icons.Outlined.AspectRatio
}

private fun VideoResolutionMode.topBarLabel(): String = when (this) {
    VideoResolutionMode.HD1080 -> "1080p"
    VideoResolutionMode.UHD4K -> "4K"
    VideoResolutionMode.OPEN_GATE -> "OPEN"
}

@Composable
private fun VideoTopBarChoice(
    icon: ImageVector,
    label: String,
    testTag: String,
    description: String,
    enabled: Boolean,
    orientation: com.rawr.camera.model.Orientation,
    rotateLabel: Boolean = true,
    rotateIcon: Boolean = true,
    /** Icon and label turn together (X14U crop and frame rate). */
    rotateWhole: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).testTag(testTag)
            .semantics { contentDescription = description },
        contentPadding = PaddingValues(0.dp)
    ) {
        Column(
            if (rotateWhole) Modifier.uprightInLandscape(orientation) else Modifier,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) topBarLabel else topBarMuted,
                modifier = Modifier.size(20.dp).then(if (rotateIcon) Modifier.uprightInLandscape(orientation) else Modifier)
            )
            Text(
                label,
                color = if (enabled) topBarLabel else topBarMuted,
                fontFamily = CaptureMono,
                fontSize = 8.sp,
                lineHeight = 9.sp,
                fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                // Two lines when the label asks for it (crop: size over shape).
                maxLines = if ('\n' in label) 2 else 1,
                modifier = if (rotateLabel) Modifier.uprightInLandscape(orientation) else Modifier
            )
        }
    }
}

/** X14U Burst (Dec 11): the intervalometer button; [on] lights it, a tap opens its panel. */
internal data class TopBarInterval(val on: Boolean, val running: Boolean, val onClick: () -> Unit)

@Composable
private fun IntervalTopBarButton(interval: TopBarInterval, orientation: com.rawr.camera.model.Orientation) {
    val haptics = LocalCaptureHaptics.current
    TextButton(
        onClick = { haptics.selection(); interval.onClick() },
        enabled = !interval.running,
        modifier = Modifier.size(48.dp).testTag("capture_x14u_intervalometer")
            .semantics { contentDescription = if (interval.on) "Intervalometer on. Tap for its settings." else "Intervalometer off. Tap to set it up." },
        contentPadding = PaddingValues(0.dp)
    ) {
        Icon(
            X14uIcons.Intervalometer, contentDescription = null,
            tint = if (interval.on) CaptureColors.Accent else topBarMuted,
            modifier = Modifier.size(22.dp).uprightInLandscape(orientation)
        )
    }
}

/** X14U Burst (Dec 13): exposure bracketing; [on] lights it, a tap opens the bracket panel (On / Off is in it). */
internal data class TopBarBracket(val on: Boolean, val running: Boolean, val onClick: () -> Unit)

@Composable
private fun BracketTopBarButton(bracket: TopBarBracket, orientation: com.rawr.camera.model.Orientation) {
    val haptics = LocalCaptureHaptics.current
    TextButton(
        onClick = { haptics.selection(); bracket.onClick() },
        enabled = !bracket.running,
        modifier = Modifier.size(48.dp).testTag("capture_x14u_bracket")
            .semantics { contentDescription = if (bracket.on) "Exposure bracketing on. Tap for its settings." else "Exposure bracketing off. Tap to set it up." },
        contentPadding = PaddingValues(0.dp)
    ) {
        // Dec 13 (user's mockup): an icon like the timed burst clock.
        Icon(
            X14uIcons.Bracket, contentDescription = null,
            tint = if (bracket.on) CaptureColors.Accent else topBarMuted,
            modifier = Modifier.size(22.dp).uprightInLandscape(orientation)
        )
    }
}

/** Photo's output format button (DNG / JPEG / both), also Burst's while the intervalometer is on. */
@Composable
private fun PhotoFormatButton(state: CaptureUiState, dispatch: CaptureDispatch) {
    val haptics = LocalCaptureHaptics.current
    val dngOnly = state.capabilities.dngOnly
    val format = com.rawr.camera.model.CaptureOutputFormat.from(state.dngEnabled, state.jpegEnabled, dngOnly)
    TextButton(
        onClick = { haptics.selection(); dispatch(CycleOutputFormat) },
        enabled = !dngOnly,
        modifier = Modifier.size(48.dp).testTag(CaptureTestTags.TOPBAR_JPEG)
            .semantics {
                contentDescription = if (dngOnly) "Output format: RAW only on this lens"
                else "Output format: ${format.label}. Tap to cycle formats"
            },
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(
            when (format) {
                // Dec 14 (user): "RAW", as Burst's button says it.
                                com.rawr.camera.model.CaptureOutputFormat.Dng -> "RAW"
                com.rawr.camera.model.CaptureOutputFormat.DngAndJpeg -> "DNG +\nJPEG"
                com.rawr.camera.model.CaptureOutputFormat.Jpeg -> "JPEG"
            },
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            lineHeight = 13.sp,
            color = CaptureColors.Accent,
            fontFamily = CaptureMono,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.uprightInLandscape(state.orientation)
        )
    }
}

/**
 * Self-timer slot, immediately left of white balance in both modes. Cycles
 * Off → 3s → 5s → 10s; while a countdown runs it shows the remaining whole
 * seconds and a tap cancels instead of cycling.
 */
@Composable
private fun SelfTimerTopBarChoice(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    orientation: com.rawr.camera.model.Orientation
) {
    val haptics = LocalCaptureHaptics.current
    val remaining = state.selfTimerRemainingMs
    val counting = remaining != null
    val label = if (counting) {
        "${((remaining + 999) / 1000).toInt().coerceAtLeast(1)}s"
    } else {
        state.selfTimer.shortLabel
    }
    val armed = counting || state.selfTimer != SelfTimer.Off
    val description = if (counting) {
        "Self timer counting down $label. Tap to cancel."
    } else {
        "Self timer ${state.selfTimer.label}. Tap to change."
    }
    TextButton(
        onClick = {
            haptics.selection()
            dispatch(if (counting) CancelSelfTimer else CycleSelfTimer)
        },
        modifier = Modifier.size(48.dp).testTag(CaptureTestTags.TOPBAR_SELF_TIMER)
            .semantics { contentDescription = description },
        contentPadding = PaddingValues(0.dp)
    ) {
        // X14U: the icon alone, centred and the same size in both states; the seconds are a badge when armed.
        Box(Modifier.size(48.dp).uprightInLandscape(orientation), contentAlignment = Alignment.Center) {
            // Off is just greyed (the plain timer, no slash).
            Icon(
                Icons.Outlined.Timer,
                contentDescription = null,
                tint = if (armed) CaptureColors.Accent else topBarMuted,
                modifier = Modifier.size(22.dp)
            )
            if (armed) {
                Text(
                    label.removeSuffix("s"),
                    color = CaptureColors.Accent,
                    fontSize = 9.sp,
                    lineHeight = 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.Center).offset(x = 12.dp, y = 10.dp)
                )
            }
        }
    }
}

/** X14U flash (Dec 5): the top-bar flash / torch button. */
internal data class TopBarFlash(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val badge: String?,
    val active: Boolean,
    val description: String,
    val enabled: Boolean,
    val onClick: () -> Unit
)

/** The top-bar flash / torch button (Dec 5, user: an icon in every style). */
@Composable
private fun TopBarFlashButton(flash: TopBarFlash, orientation: com.rawr.camera.model.Orientation) {
    val haptics = LocalCaptureHaptics.current
    Box(
        Modifier
            .size(44.dp, 48.dp)
            .captureClickable(shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp), enabled = flash.enabled) {
                haptics.selection()
                flash.onClick()
            }
            .testTag("capture_topbar_flash")
            .semantics { contentDescription = flash.description },
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.uprightInLandscape(orientation), contentAlignment = Alignment.Center) {
            Icon(
                flash.icon,
                contentDescription = null,
                tint = if (flash.active) CaptureColors.Accent else topBarMuted,
                modifier = Modifier.size(22.dp).alpha(if (flash.enabled) 1f else .4f)
            )
            flash.badge?.let {
                Text(
                    it,
                    color = if (flash.active) CaptureColors.Accent else topBarMuted,
                    fontSize = 7.sp,
                    lineHeight = 7.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = CaptureMono,
                    maxLines = 1,
                    modifier = Modifier.offset(x = 9.dp, y = 9.dp)
                )
            }
        }
    }
}

/** X14U top bar (Dec 5): centred on the point [f] of the region's width, whatever the item's width. */
private fun BoxScope.placedAt(regionW: androidx.compose.ui.unit.Dp, f: Float): Modifier =
    Modifier.align(Alignment.CenterStart).layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, placeable.height) {
            placeable.place((regionW.toPx() * f - placeable.width / 2f).toInt(), 0)
        }
    }

@Composable
internal fun RowScope.TopBarSlot(content: @Composable () -> Unit) {    Box(
        Modifier.weight(1f).fillMaxHeight(),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** X14U Classic: the top bar's idle labels copper (engraving filled with paint), as in the user's mockup. */
private val topBarMuted: Color
    @Composable get() = if (isClassicStyle()) ClassicColors.Copper.copy(alpha = .7f) else CaptureColors.Muted

/** The chips that always show a value (format, video crop and fps): accent in Minimal, copper in Classic. */
private val topBarLabel: Color
    @Composable get() = if (isClassicStyle()) ClassicColors.Copper else CaptureColors.Accent
