package com.rawr.camera.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

internal object CaptureColors {
    val Background = Color(0xFF020202)
    val Surface = Color(0xFF080808)
    val Panel = Color(0xFF101010)
    /** X14U: the Classic style is on (Bronze too); state, so what reads the accent recomposes. Set by [follow]. */
    var classic by androidx.compose.runtime.mutableStateOf(false)
        private set

    /** The capture screen's style, whose own colours are in use there. */
    fun follow(style: com.rawr.camera.model.ControlSurfaceStyle) {
        ClassicColors.bronze = style == com.rawr.camera.model.ControlSurfaceStyle.Bronze
        classic = ClassicColors.bronze || style == com.rawr.camera.model.ControlSurfaceStyle.Classic
    }

    private val Coral = Color(0xFFE06A61)
    /** The accent chosen in Settings (Control Style → Accent), else the style's own: coral, Classic orange, Bronze amber. */
    val Accent: Color get() = com.rawr.camera.settings.model.AccentSettings.choice.argb?.let { Color(it) }
        ?: if (classic) ClassicColors.Accent else Coral

    /**
     * The same accent for a [style] read from the settings. The menu uses this: the capture screen, which sets
     * [classic], rests behind it, so "Style default" kept the previous style's accent there (user, Dec 27).
     */
    fun accentOf(style: com.rawr.camera.model.ControlSurfaceStyle): Color =
        com.rawr.camera.settings.model.AccentSettings.choice.argb?.let { Color(it) } ?: when (style) {
            com.rawr.camera.model.ControlSurfaceStyle.Bronze -> ClassicColors.BronzeAccent
            com.rawr.camera.model.ControlSurfaceStyle.Classic -> ClassicColors.ClassicAccent
            else -> Coral
        }
    val AccentSoft = Color(0xFFF2C7AA)
    val Danger = Color(0xFFFF6961)
    val Success = Color(0xFF65D17A)

    val GlassTop = Color(0xFF171A1C).copy(alpha = .42f)
    val GlassMiddle = Color(0xFF090B0D).copy(alpha = .76f)
    val GlassBottom = Color(0xFF020304).copy(alpha = .88f)
    val GlassBorderActive: Color get() = Accent.copy(alpha = .30f)
    val ViewfinderPanel = Color(0xFF07090B).copy(alpha = .66f)

    val Line = Color.White.copy(alpha = .085f)
    val StrongLine = Color.White.copy(alpha = .14f)
    val Muted = Color.White.copy(alpha = .46f)
}

internal object CaptureDimens {
    val TopBarHeight = 48.dp
    val MonitorHeight = 22.dp
    // X14U build: +42dp for the second lens row (option chips), +20dp shutter row drop.
    val VideoControlsClassicHeight = 236.dp
    // Lens 30 + compact shutter row 78 + video record row 62.
    val CompactVideoControlsMinimumHeight = 170.dp
    val VideoRecordRowHeight = 62.dp
    val VideoMonitorBottomInset = 6.dp
    val QuickRowHeight = 38.dp
    val ExposureControlHeight = QuickRowHeight
    val ViewfinderHorizontalPadding = 12.dp
    val ViewfinderBottomPadding = 10.dp
    val ControlGap = 6.dp
    val ShutterOuter = 70.dp
    val ShutterInner = 60.dp
    /** White STOP square inside the record ring while recording. */
    val VideoStopInner = 30.dp
    val Thumbnail = 48.dp
    val ScopeCompactWidth = 112.dp
    val ScopeCompactHeight = 84.dp

    // Shared compact top-bar palette geometry. COLOR RENDER and MONITORING use
    // the same shell so tuning one does not silently diverge from the other.
    val TopBarPalettePortraitWidth = 300.dp
    val TopBarPaletteLandscapeWidth = 250.dp
    val TopBarPaletteBodyHeight = 128.dp
    val TopBarPaletteProfileViewportHeight = 108.dp
    val TopBarPaletteTabHeight = 20.dp
    val TopBarPaletteMajorChoiceHeight = 32.dp
    val TopBarPaletteMinorChoiceHeight = 27.dp
    val TopBarPaletteSplitGap = 8.dp
    val TopBarPaletteInnerGap = 4.dp

    // Placement belongs to the viewfinder composition because it is relative to
    // scopes and exposure controls, not to the palette content itself.
    val TopBarPalettePortraitBottomPadding = 88.dp
    val TopBarPaletteLandscapeStartOffset = (-21).dp
    val TopBarPaletteLandscapeCrossOffset = 12.dp

    val ExposureMinorTickHeight = 6.dp
    val ExposureMajorTickHeight = 10.dp
    val ExposureHorizontalInset = 12.dp
    val ExposureCornerRadius = 11.dp
    val ExposureCenterGap = 62.dp
    val ExposureRailCenterY = 19.dp
    val ExposureIndexTop = 2.dp
    val ExposureIndexTopEnd = 6.dp
    val ExposureIndexBottomStart = 32.dp
    val ExposureIndexBottom = 36.dp
    val ExposureDetentSpacing = 24.dp
    val GlassControlRadius = 11.dp

    // V2 compact button strip between ExposureMonitor and the shutter row.
    // Two-line stacked height: value above, icon + label below.
    val CompactParamRowHeight = 30.dp
    val CompactParamTwoLineHeight = 46.dp
    val CompactParamRowEdgeInset = 8.dp
    val CompactParamColumnWeights = listOf(1f, 1f, 1f, 1.15f, 1f)
    val CompactParamRadius = 12.dp
    val CompactPillHeight = 48.dp
    val CompactPillMinWidth = 56.dp
}

internal val CaptureMono = FontFamily.Monospace
