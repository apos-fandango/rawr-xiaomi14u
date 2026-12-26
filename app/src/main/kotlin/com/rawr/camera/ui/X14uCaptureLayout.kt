package com.rawr.camera.ui

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.drawBehind
import com.rawr.camera.architecture.TriggerCapture
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.key
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.CaptureFilmEvent
import com.rawr.camera.architecture.CaptureQuickEvent
import com.rawr.camera.architecture.CaptureTransitions
import com.rawr.camera.architecture.LockWhiteBalance
import com.rawr.camera.architecture.ScrubRenderExposure
import com.rawr.camera.architecture.ScrubTone
import com.rawr.camera.architecture.SelectLens
import com.rawr.camera.architecture.SetVideoCrop
import com.rawr.camera.architecture.SetCaptureMode
import com.rawr.camera.architecture.SetExposureCandidate
import com.rawr.camera.architecture.SetExposureMode
import com.rawr.camera.architecture.SetFocusMode
import com.rawr.camera.architecture.CloseFocusSelector
import com.rawr.camera.architecture.SetManualFocus
import com.rawr.camera.architecture.SetRenderExposureTenths
import com.rawr.camera.architecture.SetWhiteBalanceMode
import com.rawr.camera.architecture.SetWhiteBalanceShift
import com.rawr.camera.architecture.SetWhiteBalanceTempTint
import com.rawr.camera.architecture.ToggleVideoLog
import com.rawr.camera.model.CaptureMode
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.DiscreteExposureCapability
import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.ExposureParameter
import com.rawr.camera.model.FilmSimQuickParam
import com.rawr.camera.model.FilmSimQuickSection
import com.rawr.camera.model.FilmSimQuickState
import com.rawr.camera.model.FilmSimQuickSubsection
import com.rawr.camera.model.FilmStripItem
import com.rawr.camera.model.FocusLadder
import com.rawr.camera.model.FocusMode
import com.rawr.camera.model.HighlightQuickMode
import com.rawr.camera.model.LensOptionsQuickState
import com.rawr.camera.model.Orientation
import com.rawr.camera.model.RenderProfileQuickState
import com.rawr.camera.model.TonemapCatalog
import com.rawr.camera.model.VideoHealth
import com.rawr.camera.model.VideoTakeSummary
import com.rawr.camera.model.ViewfinderQuickState
import com.rawr.camera.model.WhiteBalanceMode
import com.rawr.camera.model.agxStripState
import com.rawr.camera.model.capabilityFor
import com.rawr.camera.model.exposureOwners
import com.rawr.camera.model.focusDistanceLabel
import com.rawr.camera.model.formatFilmStripValue
import com.rawr.camera.model.mfNormalizedFromDiopters
import com.rawr.camera.model.requestedCandidateIdFor
import com.rawr.camera.model.zeroEvCandidateId
import com.rawr.camera.settings.model.LensOverrides
import com.rawr.camera.settings.model.RawrBalance
import com.rawr.camera.settings.model.RawrDigitalGain
import com.rawr.camera.settings.model.RawrMaxShutter
import com.rawr.camera.settings.model.labelOn
import com.rawr.camera.settings.model.photoDynamicRange
import com.rawr.camera.model.AGX_STRIP_EXPOSURE_KEY
import com.rawr.camera.settings.model.withMaster
import com.rawr.camera.settings.model.MyPanelItem
import com.rawr.camera.settings.model.MyPanelSettings
import com.rawr.camera.settings.model.RawrMetering
import com.rawr.camera.settings.model.RawrNightLook
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.Exposure
import com.rawr.camera.ui.icons.outlined.Layers
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * X14U capture screen, laid out like the stock camera (measured on its screenshots; design of 2026-11-10):
 * top bar · viewfinder (12–68% of the screen, corner brackets) with the lens row inside its bottom and the Look /
 * Exposure buttons at its edges · exposure row (value over label) · control area (Photo / Video when idle, a ruler
 * or chips for the tapped value) · shutter row. Text is sized in dp so the system font size can't clip it.
 * In landscape nothing moves; each element's content turns in place.
 */
internal enum class X14uPanel { Look, Exposure }

private val Amber = Color(0xFFFFB74D)
internal val X14uFont = FontFamily.Default

/** X14U Night: Astro runs on the 1x lens only (its largest sensor, f/1.63). */
private const val ASTRO_LENS = "1x"
/** Night sky fine focus (Dec 18): one − / + tap in the loupe, dioptres (the 1x's sharp zone is about ±0.07 D). */
/** Night sky's exposure row (Dec 18): the plan's frame shutter (locked) and the focusing viewfinder's speed. */
/** Night line icons (Dec 19, user: the text got cut off): tripod (steady / needed), until stopped, build-up video. */
private const val NIGHT_TRIPOD_STEADY = "icon:tripod-steady"
private const val NIGHT_TRIPOD_NEEDED = "icon:tripod-needed"
/** Astro (Dec 23): how long a press waits for a steady phone before it gives up. */
private const val NIGHT_STEADY_WAIT_S = 10
private const val NIGHT_UNTIL_STOP = "icon:until-stop"
private const val NIGHT_VIDEO_ON = "icon:video-on"
private const val NIGHT_VIDEO_OFF = "icon:video-off"
private val NIGHT_ICON_CHIPS = setOf(NIGHT_TRIPOD_STEADY, NIGHT_TRIPOD_NEEDED, NIGHT_UNTIL_STOP, NIGHT_VIDEO_ON, NIGHT_VIDEO_OFF)

/** One icon chip of the Night line, the same size as its text chips; the video one turns the build-up video on / off. */
@Composable
private fun NightIconChip(kind: String) {
    val haptics = LocalCaptureHaptics.current
    val videoOn = kind == NIGHT_VIDEO_ON
    val video = videoOn || kind == NIGHT_VIDEO_OFF
    val tint = when (kind) {
        NIGHT_TRIPOD_STEADY -> Color(0xFF5BD16A)
        NIGHT_TRIPOD_NEEDED -> Color(0xFFE08A3C)
        NIGHT_VIDEO_ON -> Color.Black
        NIGHT_VIDEO_OFF -> CaptureColors.Accent.copy(alpha = .7f)
        else -> CaptureColors.Accent
    }
    Box(
        Modifier
            .height(20.dp)
            .background(if (videoOn) CaptureColors.Accent else Color.Black.copy(alpha = .5f), RoundedCornerShape(6.dp))
            .then(if (kind == NIGHT_VIDEO_OFF) Modifier.border(1.dp, CaptureColors.Accent.copy(alpha = .55f), RoundedCornerShape(6.dp))
                else Modifier)
            .then(if (!video) Modifier else Modifier
                .clickable {
                    haptics.selection()
                    com.rawr.camera.night.NightSettings.chooseTrailsVideo(!videoOn)
                }
                .testTag("x14u_night_video_toggle"))
            .semantics {
                contentDescription = when (kind) {
                    NIGHT_TRIPOD_STEADY -> "Steady"
                    NIGHT_TRIPOD_NEEDED -> "Tripod needed"
                    NIGHT_UNTIL_STOP -> "Until stopped"
                    NIGHT_VIDEO_ON -> "Build-up video on. Tap to turn off."
                    else -> "Build-up video off. Tap to turn on."
                }
            }
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        if (kind == NIGHT_UNTIL_STOP) {
            Text("∞", fontFamily = CaptureMono, fontSize = dpText(13f), lineHeight = dpText(14f), color = tint, maxLines = 1)
        } else androidx.compose.foundation.Canvas(Modifier.size(14.dp)) {
            val w = size.width
            val h = size.height
            val stroke = 1.4.dp.toPx()
            if (video) {
                // A camera body and its lens cone.
                drawRoundRect(tint, Offset(0f, h * .25f), androidx.compose.ui.geometry.Size(w * .62f, h * .5f),
                    androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx()))
                val cone = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * .66f, h * .5f)
                    lineTo(w, h * .27f)
                    lineTo(w, h * .73f)
                    close()
                }
                drawPath(cone, tint)
            } else {
                // A tripod: the head, the centre column and two legs.
                drawRoundRect(tint, Offset(w * .25f, 0f), androidx.compose.ui.geometry.Size(w * .5f, h * .2f),
                    androidx.compose.ui.geometry.CornerRadius(1.dp.toPx()))
                val top = Offset(w * .5f, h * .2f)
                drawLine(tint, top, Offset(w * .5f, h * .8f), stroke)
                drawLine(tint, top, Offset(w * .12f, h), stroke)
                drawLine(tint, top, Offset(w * .88f, h), stroke)
            }
        }
    }
}
private const val NIGHT_SS_KEY = "night_ss"
private const val NIGHT_VF_KEY = "night_vf"
private fun nightShutterLabel(s: Double): String =
    if (s >= 1.0) "${s.roundToInt()}″" else "1/${(1.0 / s).roundToInt()}"
/** Night's near-side settle (Dec 18): centi-dioptres past the value, towards near (debug.rawr.night_settle). */
private const val NIGHT_SETTLE_CD = 10
/** Night's focus ruler: one step, dioptres (1 m … 5 m in 161 steps on the X14U's 1x). */
private const val NIGHT_RULER_STEP_D = .005f

/** "1.62 m" (the lens's own scale), "∞" at 0 D. */
private fun nightFocusLabel(d: Float): String =
    // Dec 19 (user: "★ 100.00 m" on the 3x): past 80 m reads as infinity.
    if (d <= .0125f) "∞" else "%.2f m".format(java.util.Locale.ROOT, 1f / d)

/** The locks in force (timed burst, video lock) as Pano's badges (Dec 11, user: one style): AE-L AF-L WB-L. */
@Composable
private fun lockChips(chips: List<String>) {
    chips.forEach { chip ->
        Text(
            "$chip-L", fontFamily = X14uFont, fontSize = dpText(11.5f), color = CaptureColors.Accent, maxLines = 1,
            modifier = Modifier.background(Color.Black.copy(alpha = .55f), RoundedCornerShape(6.dp))
                .padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

/** Readout values: the system's condensed face (narrow digits, like stock), so turned values fit the row in landscape. */
internal val X14uReadoutFont: FontFamily = FontFamily(
    androidx.compose.ui.text.font.Typeface(
        android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)
    )
)

/** Text size in dp (immune to the system font scale). */
@Composable
internal fun dpText(value: Float): TextUnit = with(LocalDensity.current) { value.dp.toSp() }

/** Dec 11: the viewfinder badge while a hot pixel teach is armed (tap: cancel). */
internal const val HOT_PIXEL_TEACH_LINE = "HOT PIXELS · COVER LENS · 1/2 s ISO 800 · ✕"

/**
 * The capture modes on the strip (Nov 19: Pro is a mode of its own next to Photo; the order is the user's). Dec 10:
 * Motion (long exposure: SMOOTH, LIGHT TRAILS) runs on Night's machinery (night = true, NightSettings.family Motion).
 */
internal enum class X14uMode(val label: String) {
    Night("Astro"), Motion("Long exp."), Photo("Photo"), Pro("Pro"), Video("Video"), Burst("Burst"), Pano("Pano")
}

internal fun currentX14uMode(
    state: CaptureUiState, proUi: Boolean, pano: Boolean = false, burst: Boolean = false, night: Boolean = false
): X14uMode = when {
    state.captureMode == CaptureMode.Video -> X14uMode.Video
    night -> if (com.rawr.camera.night.NightSettings.familyNow == com.rawr.camera.night.NightFamily.Motion) X14uMode.Motion
        else X14uMode.Night
    pano -> X14uMode.Pano
    burst -> X14uMode.Burst
    proUi -> X14uMode.Pro
    else -> X14uMode.Photo
}

internal fun selectX14uMode(target: X14uMode, state: CaptureUiState, dispatch: CaptureDispatch, extras: CaptureExtras) {
    when (target) {
        X14uMode.Video -> {
            extras.onSetNight(false)
            extras.onSetPano(false)
            extras.onSetBurst(false)
            if (state.captureMode != CaptureMode.Video) dispatch(SetCaptureMode(CaptureMode.Video))
        }
        X14uMode.Night, X14uMode.Motion -> {
            extras.onSetPano(false)
            extras.onSetBurst(false)
            com.rawr.camera.night.NightSettings.setFamily(
                if (target == X14uMode.Motion) com.rawr.camera.night.NightFamily.Motion else com.rawr.camera.night.NightFamily.Sky)
            extras.onSetNight(true)
            if (state.captureMode != CaptureMode.Photo) dispatch(SetCaptureMode(CaptureMode.Photo))
        }
        X14uMode.Pano -> {
            extras.onSetNight(false)
            extras.onSetBurst(false)
            extras.onSetPano(true)
            if (state.captureMode != CaptureMode.Photo) dispatch(SetCaptureMode(CaptureMode.Photo))
        }
        X14uMode.Burst -> {
            extras.onSetNight(false)
            extras.onSetPano(false)
            extras.onSetBurst(true)
            if (state.captureMode != CaptureMode.Photo) dispatch(SetCaptureMode(CaptureMode.Photo))
        }
        else -> {
            extras.onSetNight(false)
            extras.onSetPano(false)
            extras.onSetBurst(false)
            extras.onSetProUi(target == X14uMode.Pro)
            if (state.captureMode != CaptureMode.Photo) dispatch(SetCaptureMode(CaptureMode.Photo))
        }
    }
}

/** Front-facing lenses leave the lens row; the front-camera button switches to them. */
internal fun isFrontLens(id: String, name: String): Boolean =
    listOf(id, name).any { it.contains("front", ignoreCase = true) || it.contains("selfie", ignoreCase = true) }

/** A tappable cell of the exposure row (value over label). */
private data class X14uCell(
    val key: String,
    val value: String,
    val label: String,
    /** Manual / changed from default: value in the soft accent. */
    val changed: Boolean = false,
    val enabled: Boolean = true,
    /** Starts a new group (thin divider before it). */
    val groupStart: Boolean = false,
    /** On auto: a small A badge next to the label, the value is what the camera picked. */
    val auto: Boolean = false,
    /** Dec 15: part of the value is digital gain (ISO past the sensor's range): the value in the accent. */
    val accent: Boolean = false,
    /** Dec 18: set by the mode (Night's frame shutter): a small lock next to the label. */
    val locked: Boolean = false,
    /** Dec 21: after the label in the soft accent (WB: a tint set by hand, "−7G"). */
    val labelSuffix: String? = null,
    /** Dec 26: the label itself in the soft accent, for a change too long to show there (WB±); this text is only read out. */
    val labelMark: String? = null,
    /** Dec 23 (Astro ★ F): drawn as unavailable but still tappable (the tap says why). */
    val muted: Boolean = false
)

/** What the control area shows for the selected cell. */
internal sealed interface X14uEditor {
    data class Ruler(
        val count: Int,
        val index: Int,
        val valueText: String,
        val label: (Int) -> String?,
        val major: (Int) -> Boolean,
        val spacing: Dp = 10.dp,
        val enabled: Boolean = true,
        /** Null: no A button. */
        val auto: Boolean? = null,
        val onAuto: () -> Unit = {},
        val onReset: () -> Unit = {},
        val onDragStart: () -> Unit = {},
        val endIcons: Boolean = false,
        /**
         * X14U (Dec 21, user): two stacked buttons at the right end choosing what the ruler sets (WB: WB / TINT),
         * the selected one lit; null for none.
         */
        val switchLabels: List<String>? = null,
        val switchSelected: Int = 0,
        val onSwitch: (Int) -> Unit = {},
        /** X14U (Dec 25, user): a second pair left of those (auto WB's shift: MG / AB); the ruler gives up its width. */
        val axisLabels: List<String>? = null,
        val axisSelected: Int = 0,
        val onAxis: (Int) -> Unit = {},
        /** Dec 15: marks past the sensor's range (ISO with digital gain), drawn in the accent. */
        val accent: (Int) -> Boolean = { false },
        /** The value over the needle in the accent (part of it is digital gain). */
        val valueAccent: Boolean = false,
        val onIndex: (new: Int, old: Int) -> Unit
    ) : X14uEditor

    data class Chips(
        val labels: List<String>,
        val selected: Int,
        val enabled: Boolean = true,
        /** Chips drawn dimmed but still tappable (film settings whose effect is off). */
        val dim: Set<Int> = emptySet(),
        /** X14U (Dec 22): every chip the same width, long labels ending in … (no scrolling); null = by the labels. */
        val even: Boolean? = null,
        val onPick: (Int) -> Unit
    ) : X14uEditor

    data class Message(val text: String) : X14uEditor


    /** Chips on top and, when present, another editor under them (Photo focus: AF · AF-L · MF, ruler in MF). */
    data class Stacked(val top: Chips, val below: X14uEditor?) : X14uEditor
}

/** The preset sheet that saves a new preset (otherwise the sheet holds a preset's id). */
private const val PRESET_SAVE = "+save"
private const val FILM_SAVE = "+film"
private const val FILM_NEW = "+new"
/** Rextone step 3: the film editor working on the film look in use (✓ saves into the look). */
private const val FILM_LOOK = "+look"
/** X14U Rextone (Dec 22): the look strip's + (a new look from the one in use) / the tone editor's ✓ on a built-in look. */
private const val LOOK_SAVE = "+lookSave"

private object X14uGeometry {
    /** Stock content height (status and navigation bars excluded) the dp values below were measured at. */
    val reference = 841.dp
}

@Composable
internal fun X14uCaptureLayout(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    preview: CapturePreview,
    renderProfiles: RenderProfileQuickState,
    onSelectRenderProfile: (com.rawr.camera.model.RenderProfileSelection) -> Unit,
    onOpenSettings: () -> Unit,
    latestImageUri: Uri?,
    onOpenLatestImage: () -> Unit,
    onOpenRenderer: () -> Unit,
    onOpenFilmSimSettings: () -> Unit,
    onOpenMultiframeSettings: () -> Unit,
    onOpenLensSettings: (String) -> Unit,
    modifier: Modifier,
    filmQuick: FilmSimQuickState?,
    onFilmEvent: (CaptureFilmEvent) -> Unit,
    quick: ViewfinderQuickState,
    onQuickEvent: (CaptureQuickEvent) -> Unit,
    videoControls: VideoControlState,
    onToggleVideoRecording: () -> Unit
) {
    val isVideo = state.captureMode == CaptureMode.Video
    val videoLocked = videoControls.busy || videoControls.recording
    // Hold-to-lock video (Nov 17): holding the record button records with the chosen settings locked from that moment
    // (S and ISO through the exposure mode, focus through AF lock, WB at its current value), given back at the stop.
    val videoLockSettings by com.rawr.camera.video.VideoLockSettings.values.collectAsState()
    val faceSettings by com.rawr.camera.settings.model.FaceSettings.values.collectAsState()
    // The right menu's DR and DETAIL cells read and set these settings (the same as Settings > Image).
    val settingsFlow = LocalCaptureExtras.current.lookRefSettings
    val settingsNow = settingsFlow?.collectAsState()?.value
    val editSettings = LocalCaptureExtras.current.onEditSettings
    val videoLock = remember { X14uVideoLock() }
    val latestState by androidx.compose.runtime.rememberUpdatedState(state)
    LaunchedEffect(videoControls.recording) {
        if (!videoControls.recording && videoLock.active) videoLock.release(latestState, dispatch)
    }
    val onVideoHoldLock: () -> Unit = {
        videoLock.lock(state, dispatch, videoLockSettings)
        onToggleVideoRecording()
    }
    // Video recording, or a 50 MP shot running (its camera switch must not meet a lens change).
    // A burst run too (a lens or mode change mid-run would mix cameras).
    val recordingLock = (isVideo && videoLocked) || LocalCaptureExtras.current.fullSizeBusy || state.burst.running
    // X14U (Dec 2): aperture stays locked while recording (user test: a stop change mid-take shows AE catching up,
    // as the stock camera's Pro video avoids too); shutter and ISO stay live. Flip to re-enable live stops in a take.
    val apertureLive = false
    // X14U (Dec 2): which camera the ruler's f/2 runs on (Settings → Capture); a change moves the 1x's pick across.
    val f2OwnCamera = com.rawr.camera.settings.model.ApertureSettings.values.collectAsState().value.f2OwnCamera
    // The selected lens's 50 MP shot is on (1x "50 mp"): its aperture is held at f/2.
    val fiftyMp = LocalCaptureExtras.current.fullSizeShot
    // X14U video crop: the viewfinder takes the recording's shape (portrait: its height over its width).
    val videoAspect = if (isVideo) state.videoCrop.sizes().second.let { it.width.toFloat() / it.height } else 4f / 3f
    // Video: the status bar hides so the picture can run to the top of the screen, like stock.
    val hostView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(isVideo) {
        var context = hostView.context
        while (context is android.content.ContextWrapper && context !is android.app.Activity) context = context.baseContext
        val window = (context as? android.app.Activity)?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, hostView) }
        val statusBars = androidx.core.view.WindowInsetsCompat.Type.statusBars()
        if (isVideo) {
            bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(statusBars)
        } else {
            bars?.show(statusBars)
        }
        onDispose { bars?.show(statusBars) }
    }
    // With the status bar hidden, keep the controls clear of the camera cut-out.
    val cutoutTop = if (isVideo) WindowInsets.displayCutout
        .asPaddingValues().calculateTopPadding() else 0.dp
    // Luma scopes only on X14U: a saved RGB histogram / waveform becomes its luma version.
    LaunchedEffect(state.activeScopes, state.waveformMode) {
        val luma = lumaScopeMode(state.waveformMode)
        if (luma != state.waveformMode && state.activeScopes.isNotEmpty()) {
            dispatch(com.rawr.camera.architecture.SetSingleScope(state.activeScopes.first(), luma))
        }
    }
    val orientation = state.orientation
    var selected by remember { mutableStateOf<String?>(null) }
    // Dec 12: a readout cell's editor and the time / fps / pre row replace each other.
    LaunchedEffect(selected) { if (selected != null) X14uPickerState.key = null }
    LaunchedEffect(X14uPickerState.key) { if (X14uPickerState.key != null) selected = null }
    var panel by remember { mutableStateOf<X14uPanel?>(null) }
    // Look and Exposure panels open where they were last left (kept across launches): the Look tab, and the setting
    // last picked in each tab / in Exposure. First time: Profile, and Rawr / Device AE.
    val panelMemory = rememberPanelMemory()
    var lookTab by remember { mutableStateOf(panelMemory.lookTab) }
    var aeTab by remember { mutableStateOf(panelMemory.aeTab) }
    // X14U (Dec 22): a TONE cell asks for the tone editor at a section (Custom curve's CURVES); the section it opens at.
    var toneEditAt by remember { mutableStateOf<String?>(null) }
    var toneStartSection by remember { mutableStateOf<String?>(null) }
    // X14U Rextone (Dec 22, user's mockup): the Looks strip's + opens NEW LOOK in the editor's place. [newLookFrom] is
    // the look before it (put back by ✕, here or in the editor that follows); non-null while a new look is made.
    var newLookOpen by remember { mutableStateOf(false) }
    var newLookFilm by remember { mutableStateOf(false) }
    var newLookPick by remember { mutableStateOf<NewLookStart?>(null) }
    var newLookFrom by remember { mutableStateOf<com.rawr.camera.settings.model.LookSettings?>(null) }
    var panelKey by remember { mutableStateOf<String?>(null) }
    var showNumbers by remember { mutableStateOf(false) }
    // WB editor: Kelvin ruler, or tint after TINT.
    var wbTint by remember { mutableStateOf(false) }
    // Digital zoom (Photo / Pro, rear lenses): a total zoom across the lens chain; the longest lens not above it
    // runs and the rest is a centred crop (viewfinder, metering, JPEG, DNG default crop).
    val zoomChain = LocalCaptureExtras.current.tools.zoomChain
    val chainLens = zoomChain.firstOrNull { it.first == state.selectedLensId }
    val zoomOn = !isVideo && !LocalCaptureExtras.current.pano && chainLens != null
    var zoom by remember { mutableStateOf(1f) }
    // A lens chosen some other way (mode, front/back, settings) starts at its own zoom.
    LaunchedEffect(state.selectedLensId, zoomChain) {
        val f = chainLens?.second ?: return@LaunchedEffect
        val next = zoomChain.firstOrNull { it.second > f + 1e-3f }?.second ?: Float.MAX_VALUE
        if (zoom < f * .97f || zoom >= next) zoom = f
    }
    val zoomCrop = if (zoomOn) (zoom / chainLens!!.second).coerceIn(1f, 8f) else 1f
    val extrasForZoom = LocalCaptureExtras.current
    LaunchedEffect(zoomCrop) { extrasForZoom.onDigitalZoom(zoomCrop) }
    val zoomLabel = if (zoomOn && zoomCrop > 1.005f) zoomText(zoom) else null
    // Pinch / ruler: switches up a lens at its zoom, back down a little below it (no flicker at the boundary).
    // When pinch / the ruler last moved the zoom: a lens they land on is left as it is (no snap off a hidden lens).
    val zoomGestureAt = remember { longArrayOf(0L) }
    // The widest zoom on the pill (its widest visible lens or digital focal length), set below: pinch and the ruler
    // stop there, so a hidden lens wider than it (12 mm hidden, 17 mm on the pill) isn't reached (Nov 17).
    val zoomFloor = remember { floatArrayOf(0f) }
    val setZoom: (Float) -> Unit = setZoom@{ target ->
        if (zoomChain.isEmpty()) return@setZoom
        zoomGestureAt[0] = android.os.SystemClock.uptimeMillis()
        val z = target.coerceIn(maxOf(zoomChain.first().second, zoomFloor[0]), com.rawr.camera.settings.model.ZoomChain.MAX_ZOOM)
        val current = chainLens
        val lens = when {
            current != null && z >= current.second * .97f &&
                zoomChain.none { it.second > current.second + 1e-3f && it.second <= z + 1e-3f } -> current.first
            else -> com.rawr.camera.settings.model.ZoomChain.resolve(zoomChain, z)?.first
        }
        zoom = maxOf(z, zoomChain.firstOrNull { it.first == lens }?.second ?: z)
        if (lens != null && lens != state.selectedLensId && !recordingLock) dispatch(SelectLens(lens))
    }

    // Dec 19 (user): a long press focuses and locks there (AF-L), metering there too in A; its pill shows briefly.
    var lockNotice by remember { mutableStateOf<String?>(null) }
    var lockNoticeAt by remember { mutableStateOf(0L) }
    LaunchedEffect(lockNoticeAt) {
        if (lockNoticeAt != 0L) {
            kotlinx.coroutines.delay(1500L)
            lockNotice = null
        }
    }

    // Dec 19 (user): METER on Spot meters at the focus point: picked, it starts where focus is; left, the spot goes.
    val spotMeterOn = !(!isVideo && LocalCaptureExtras.current.night) && quick.rawrAe.enabled &&
        quick.rawrAe.metering == RawrMetering.Spot && state.exposureControl.mode == ExposureMode.Auto
    var spotByMeter by remember { mutableStateOf(false) }
    LaunchedEffect(spotMeterOn) {
        if (spotMeterOn) {
            if (!state.spotAe.active) dispatch(com.rawr.camera.architecture.ActivateSpotAe(state.focus.target, byTouch = false))
            spotByMeter = true
        } else if (spotByMeter) {
            spotByMeter = false
            if (state.spotAe.active) dispatch(com.rawr.camera.architecture.CancelSpotAe)
        }
    }

    // Focus loupe: opened by MF ruler use (closes ~1 s after) or a double-tap (stays; at that point).
    val loupeSettings = LocalCaptureExtras.current.tools.focusLoupe
    var loupeOpen by remember { mutableStateOf(false) }
    var loupeAt by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var mfTouch by remember { mutableStateOf(0L) }
    val onMfTouch: () -> Unit = {
        if (loupeSettings.onManualFocus && !isVideo) {
            if (!loupeOpen) loupeAt = null
            loupeOpen = true
            mfTouch = System.nanoTime()
        }
    }
    // The loupe is a Photo / Pro / Pano aid: it closes on a mode change (one opened in Video doesn't wait there).
    LaunchedEffect(state.captureMode) {
        loupeOpen = false
        loupeAt = null
    }
    LaunchedEffect(mfTouch) {
        if (mfTouch != 0L && loupeAt == null) {
            kotlinx.coroutines.delay(1200L)
            // Moved by hand meanwhile: it stays until closed.
            if (loupeAt == null) loupeOpen = false
        }
    }
    // Tools panel (swipe down on the viewfinder / top-bar arrow) and its open choice row.
    var toolsOpen by remember { mutableStateOf(false) }
    // Video crop panel (top bar crop chip).
    var cropOpen by remember { mutableStateOf(false) }
    var toolsChoice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(isVideo, recordingLock) { if (!isVideo || recordingLock) cropOpen = false }
    // Video digital focal length: kept only while its lens is in use (a lens chosen another way starts uncropped).
    val videoStopButtons = LocalCaptureExtras.current.tools.lensButtons
    LaunchedEffect(state.selectedLensId, isVideo) {
        val crop = state.videoCrop
        if (!isVideo || crop.digitalZoom <= 1.001f) return@LaunchedEffect
        val kept = videoStopButtons.forMode(com.rawr.camera.settings.model.LensMode.Video).digital.filter { it.on }
            .mapNotNull { com.rawr.camera.settings.model.resolveDigitalStop(it.mm, zoomChain) }
            .any { it.lens == state.selectedLensId && kotlin.math.abs(it.crop - crop.digitalZoom) <= it.crop * .01f }
        if (!kept) dispatch(SetVideoCrop(crop.copy(digitalZoom = 1f)))
    }
    LaunchedEffect(state.captureMode, state.selectedLensId) {
        // The zoom ruler stays open through the lens switches zooming makes.
        if (!(selected == ZOOM_KEY && zoomOn)) selected = null
        panel = null
    }
    LaunchedEffect(selected) {
        if (selected != "wb") {
            wbTint = false
            WbShiftAxis.amberBlue = false
        }
    }
    val lensOptions = quick.lensOptions.firstOrNull { it.lensId == state.selectedLensId }
    // Presets: the strip (in the mode names' place) and its sheet: "save" or the id of the preset whose details show.
    var presetsOpen by remember { mutableStateOf(false) }
    // Timed burst (intervalometer) panel, from its tile in the tools panel.
    var timedOpen by remember { mutableStateOf(false) }
    var presetSheet by remember { mutableStateOf<String?>(null) }
    // X14U (Nov 26): the film recipe strip (FILM plate) and its sheets (FILM_SAVE or a recipe id).
    var filmOpen by remember { mutableStateOf(false) }
    // Dec 12 (user: the time row drew over the preset and film cards): the row and the card strips replace each other.
    LaunchedEffect(X14uPickerState.key) {
        if (X14uPickerState.key != null) {
            presetsOpen = false
            filmOpen = false
        }
    }
    LaunchedEffect(presetsOpen, filmOpen) { if (presetsOpen || filmOpen) X14uPickerState.key = null }
    var filmSheet by remember { mutableStateOf<String?>(null) }
    // X14U (Dec 21, user): the film strip's show / hide mode (ends when the strip closes).
    var filmHideMode by remember { mutableStateOf(false) }
    LaunchedEffect(filmOpen) { if (!filmOpen) filmHideMode = false }
    // The recipe editor (+ in the strip, or Edit in a recipe's details): FILM_NEW or the edited recipe's id.
    var filmEdit by remember { mutableStateOf<String?>(null) }
    // X14U (Dec 13): the Modes panel (swipe up on the picture).
    var modesOpen by remember { mutableStateOf(false) }
    // X14U (Dec 12): the editor turned film on (+ or Edit with film off): Cancel turns it off again.
    var filmEditTurnedOn by remember { mutableStateOf(false) }
    // The chosen setting inside a film section (its chip; Nov 26 sections editor).
    var filmItem by remember { mutableStateOf<String?>(null) }
    // X14U Rextone step 4 (Dec 22): the tone look editor is open; holds the look as it was (✕ and hold-to-compare).
    var toneBefore by remember { mutableStateOf<com.rawr.camera.settings.model.LookSettings?>(null) }
    // X14U Rextone REF (Dec 22, user): the editors show a reference DNG instead of the live picture; remembered
    // between openings (user: yes). The contact sheet opens over it.
    var lookRefOn by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var lookRefSheet by remember { mutableStateOf(false) }
    // A look tapped Edit on the strip that is not the one in use: the editor opens once it is.
    var pendingLookEdit by remember { mutableStateOf<String?>(null) }
    // Dec 23: an editor of the look (tone, film, NEW LOOK) is open: the picture takes no gestures.
    val lookEditing = toneBefore != null || filmEdit != null || newLookOpen
    val closeAll: () -> Boolean = {
        // Dec 13 (the friend's idea): a tap on the picture closes the bracket panel too.
        val bracketPanel = X14uPickerState.key == X14uPickerState.BURST_BRACKET
        if (bracketPanel) X14uPickerState.key = null
        val open = selected != null || panel != null || toolsOpen || cropOpen || presetsOpen || presetSheet != null || timedOpen ||
            filmOpen || filmSheet != null || modesOpen || bracketPanel
        modesOpen = false
        selected = null
        filmOpen = false
        filmSheet = null
        X14uEffectStripState.open = false
        panel = null
        toolsOpen = false
        cropOpen = false
        toolsChoice = null
        presetsOpen = false
        presetSheet = null
        timedOpen = false
        // Dec 23 (user): with the look or film editor (or NEW LOOK) open, a tap on the picture does nothing: no
        // focus square, the editor stays.
        open || toneBefore != null || filmEdit != null || newLookOpen
    }
    val openTools: (Boolean) -> Unit = { open ->
        if (open) {
            selected = null
            panel = null
            cropOpen = false
            presetsOpen = false
            presetSheet = null
            filmOpen = false
            filmSheet = null
            timedOpen = false
            // Dec 13 (user: the bracket panel and the tools menu overlapped): one closes the other.
            if (X14uPickerState.key == X14uPickerState.BURST_BRACKET) X14uPickerState.key = null
        }
        toolsOpen = open
        toolsChoice = null
    }
    val film = state.filmSimEnabled && !isVideo && filmQuick != null
    // X14U Rextone step 3: the look engine is on (renderProfiles carries the look and the library's looks).
    val lookEngine = renderProfiles.look != null && !renderProfiles.log
    // X14U (Dec 22, user): a tone look's COLOUR tab (saturation, vibrance, brilliance, chroma); a film look has none.
    val lookColour = lookEngine && renderProfiles.look?.filmOn != true
    // X14U (Nov 29): the FILM plate is the only film control (its strip leads with OFF), so it works with film off too.
    val filmAvailable = !isVideo && filmQuick != null
    val lutStrengths by com.rawr.camera.settings.model.LutStrengthSettings.strengths.collectAsState()
    // The recipe editor takes the exposure row (film cells) and the slot (their editors), its header above.
    val filmEditing = filmEdit != null && film
    // X14U Rextone step 4: the tone look editor (engine on, a tone look in use).
    val toneEditing = toneBefore != null && lookEngine
    // X14U (Dec 13): the recipe editor takes the screen: a full-width live picture (cropped top and bottom) over the
    // editor panel; the status bar, top bar and shutter row go meanwhile. The tone editor does the same.
    val newLooking = newLookOpen && lookEngine
    val filmFull = filmEditing || toneEditing || newLooking
    // X14U Rextone (Dec 22): the card strip under the FILM / look plate (recipes, or every look with the engine on).
    val cardStripAvailable = (lookEngine || filmAvailable) && !filmFull
    androidx.compose.runtime.DisposableEffect(filmFull) {
        var context = hostView.context
        while (context is android.content.ContextWrapper && context !is android.app.Activity) context = context.baseContext
        val window = (context as? android.app.Activity)?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, hostView) }
        val statusBars = androidx.core.view.WindowInsetsCompat.Type.statusBars()
        if (filmFull) {
            bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(statusBars)
        }
        onDispose { if (filmFull && !isVideo) bars?.show(statusBars) }
    }
    // Photo (not Pro): the AMSI row instead of the full exposure row.
    // Pano runs Photo's simpler row; its set locks the controls that must match frame to frame.
    val pano = !isVideo && LocalCaptureExtras.current.pano
    // Burst: hold the shutter to shoot (stills as Photo, one frame each).
    val burst = !isVideo && !pano && LocalCaptureExtras.current.burst
    // Night (Dec 4): Pro's row; the shutter plans and takes a long merged shot (NightPlanner).
    val night = !isVideo && !pano && !burst && LocalCaptureExtras.current.night
    remember(LocalContext.current) { com.rawr.camera.night.NightSettings.init(hostView.context) }
    val nightPlanAsked by com.rawr.camera.night.NightSettings.plan.collectAsState()
    val nightTimeAsked by com.rawr.camera.night.NightSettings.timeS.collectAsState()
    // What the press will take, from the viewfinder's exposure now (shown in the viewfinder; Dec 4 user: info only).
    // Daylight guard (Dec 23, user): a sky plan's viewfinder runs on auto while the scene is too bright for it.
    val nightDaylight by com.rawr.camera.night.NightRun.daylightView.collectAsState()
    val nightShot = if (!night) null else {
        val meterS = com.rawr.camera.night.NightPlanner.parseShutterLabel(state.exposureApplied.shutter?.displayLabel)
        val meterIso = state.exposureApplied.iso?.displayLabel?.filter { it.isDigit() }?.toIntOrNull()
        if (meterS != null && meterIso != null && meterIso > 0)
            com.rawr.camera.night.NightPlanner.plan(nightPlanAsked, nightTimeAsked, 1.63, meterS, meterIso,
                state.selectedLensId) else null
    }
    // ---- X14U flash (Dec 5): Photo / Pro OFF · AUTO · ON, Video torch; none in Night, Burst, Pano ----
    remember(LocalContext.current) { com.rawr.camera.flash.FlashSettings.init(hostView.context) }
    val flashMode by com.rawr.camera.flash.FlashSettings.mode.collectAsState()
    val torchOn by com.rawr.camera.flash.FlashSettings.torch.collectAsState()
    val flashStills = !isVideo && !night && !burst && !pano
    val flashApplied = when {
        isVideo -> if (torchOn) 3 else 0
        flashStills -> flashMode.ordinal
        else -> 0
    }
    // Sent again on a lens or mode change (the camera keeps it across sessions; a lens without a flash ignores it).
    LaunchedEffect(flashApplied, state.selectedLensId, state.captureMode) {
        dispatch(com.rawr.camera.architecture.SetFlashMode(flashApplied))
    }
    val topBarFlash = when {
        isVideo -> TopBarFlash(
            icon = X14uIcons.Torch,
            badge = null,
            active = torchOn,
            description = if (torchOn) "Torch on. Tap to turn off." else "Torch off. Tap to turn on.",
            enabled = true,
            onClick = com.rawr.camera.flash.FlashSettings::toggleTorch
        )
        flashStills -> TopBarFlash(
            icon = when (flashMode) {
                com.rawr.camera.flash.FlashMode.Off -> X14uIcons.BoltOff
                com.rawr.camera.flash.FlashMode.Torch -> X14uIcons.Torch
                else -> X14uIcons.Bolt
            },
            badge = if (flashMode == com.rawr.camera.flash.FlashMode.Auto) "A" else null,
            active = flashMode != com.rawr.camera.flash.FlashMode.Off,
            description = "Flash ${flashMode.label.lowercase()}. Tap to change.",
            enabled = !recordingLock,
            onClick = com.rawr.camera.flash.FlashSettings::cycle
        )
        else -> null
    }
    val nightRun by com.rawr.camera.night.NightRun.run.collectAsState()
    val nightRunning = night && nightRun != null
    // Dec 12: the plan / effect cards close when leaving Night / Long exposure or when a run starts.
    LaunchedEffect(night, nightRunning) { if (!night || nightRunning) X14uEffectStripState.open = false }
    // Dec 12: the time / fps / pre row closes when the mode changes or a run or burst starts.
    // Exposure bracketing (Dec 13): on, the Burst shutter takes one set per tap (timed burst is off then).
    remember(LocalContext.current) { com.rawr.camera.burst.BracketSettings.init(hostView.context) }
    val bracketSettings by com.rawr.camera.burst.BracketSettings.values.collectAsState()
    val bracketTimedOn = com.rawr.camera.burst.TimedBurstSettings.values.collectAsState().value.enabled
    val bracketOn = burst && !bracketTimedOn && bracketSettings.enabled
    val pickerMode = if (night) "night" else if (burst) "burst" else null
    // Dec 13 (user's third mockup): the bracket panel is a sheet like Timed burst; the exposure row stays.
    val bracketPanelOpen = burst && X14uPickerState.key == X14uPickerState.BURST_BRACKET && !state.burst.running
    // Dec 13 (user): the panel and the tools menu (or the timed panel) close each other, the FR / EV pills included.
    LaunchedEffect(bracketPanelOpen) {
        if (bracketPanelOpen) {
            if (toolsOpen) openTools(false)
            timedOpen = false
        }
    }
    // Dec 13 (user: one design in every mode): the status badges at the top, the histogram below them (portrait right,
    // landscape on the badges' side as held). The badge block writes how many rows it shows.
    var statusRows by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(pickerMode, nightRunning, state.burst.running, bracketOn) {
        val k = X14uPickerState.key
        val fits = when (k) {
            X14uPickerState.NIGHT_TIME -> pickerMode == "night"
            X14uPickerState.BURST_FPS, X14uPickerState.BURST_PRE -> pickerMode == "burst" && !bracketOn
            // Dec 13: the panel holds On / Off itself, so it stays open with bracketing off.
            X14uPickerState.BURST_BRACKET -> pickerMode == "burst"
            else -> true
        }
        if (!fits || nightRunning || state.burst.running) X14uPickerState.key = null
    }
    // A run: the run strip, red-dim, the stop square (every Night plan is a tripod one).
    val nightLongRun = nightRunning
    // Astro run: the screen at its lowest brightness until the frames are in (eyes kept dark-adapted, no glow on the
    // scene). Dec 12 (user): Long exp. runs, in the hand or on a tripod, keep the screen as it is.
    // Dec 17: STAR TRAILS runs dim the screen too (its live build-up shows in true colour, OM System's way).
    val trailsRun = nightLongRun && nightRun?.shot?.plan == com.rawr.camera.night.NightPlan.StarTrails
    val nightDimRun = nightLongRun && (nightRun?.shot?.plan == com.rawr.camera.night.NightPlan.Astro || trailsRun)
    androidx.compose.runtime.DisposableEffect(nightDimRun) {
        var context = hostView.context
        while (context is android.content.ContextWrapper && context !is android.app.Activity) context = context.baseContext
        val window = (context as? android.app.Activity)?.window
        if (nightDimRun && window != null) {
            window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        }
        onDispose {
            if (nightDimRun && window != null) window.attributes = window.attributes.apply {
                screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }
    // Astro: the 1x only (the other lenses leave the pill), focus at infinity.
    // Dec 17: STAR TRAILS shares Astro's 1x, infinity focus and loupe.
    val astroLock = night && (nightPlanAsked == com.rawr.camera.night.NightPlan.Astro ||
        nightPlanAsked == com.rawr.camera.night.NightPlan.StarTrails)
    // Night sky focusing (Dec 19, user's mockup v9): while the loupe is open (and no run goes) the F ruler shows in the
    // slot under the exposure row, as F opens it; closing the loupe closes it.
    val nightFocusing = astroLock && loupeOpen && !nightRunning
    LaunchedEffect(nightFocusing) {
        if (nightFocusing) {
            if (panel == null) selected = "af"
        } else if (selected == "af") selected = null
    }
    val nightSteady by rememberNightSteady(night && !nightRunning)
    val nightPressScope = androidx.compose.runtime.rememberCoroutineScope()
    val nightSteadyNow = androidx.compose.runtime.rememberUpdatedState(nightSteady)
    // Astro star focus (Dec 23, user: no loupe without a dark sky or a steady phone). The tap itself shakes the phone,
    // so "steady" counts until 1.5 s after it last was; an open loupe stays while the ruler is touched.
    val nightSteadyEndMs = remember { longArrayOf(0L) }
    LaunchedEffect(nightSteady) { if (!nightSteady) nightSteadyEndMs[0] = android.os.SystemClock.uptimeMillis() }
    val astroFocusSteady: () -> Boolean = {
        nightSteadyNow.value || android.os.SystemClock.uptimeMillis() - nightSteadyEndMs[0] < 1_500L
    }
    val astroFocusOk: () -> Boolean = { !nightDaylight && astroFocusSteady() }
    val astroFocusBlocked: () -> String = { if (nightDaylight) "Too bright for star focus" else "Set the phone down first" }
    // Astro's steadiness gate (Dec 23, user; as Google Camera's Astro): a sky plan starts only on a steady phone. Not
    // steady at the press: it waits up to NIGHT_STEADY_WAIT_S for the phone to be still (the seconds left show under
    // the plan line), then gives up with no photo; Photo is the handheld night shot. A press while it waits cancels.
    var nightWaitLeft by remember { mutableStateOf<Int?>(null) }
    var nightGaveUpAt by remember { mutableStateOf(0L) }
    var nightWaitJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(nightGaveUpAt) {
        if (nightGaveUpAt != 0L) {
            kotlinx.coroutines.delay(5_000L)
            nightGaveUpAt = 0L
        }
    }
    LaunchedEffect(night) { if (!night) { nightWaitJob?.cancel(); nightWaitLeft = null; nightGaveUpAt = 0L } }
    // The press: stop while a run goes; else wait for the phone to be still, then plan and take it.
    val onNightPress: () -> Unit = {
        val run = com.rawr.camera.night.NightRun.run.value
        if (run != null) dispatch(com.rawr.camera.architecture.StopNight)
        else if (nightWaitJob?.isActive == true) {
            nightWaitJob?.cancel()
            nightWaitLeft = null
        }
        // A self-timer counting: the press cancels it at once (no wait for steady).
        else if (state.selfTimerRemainingMs != null) dispatch(com.rawr.camera.architecture.StartNight(
            com.rawr.camera.night.NightSettings.plan.value, com.rawr.camera.night.NightSettings.timeS.value))
        else nightWaitJob = nightPressScope.launch {
            val sky = com.rawr.camera.night.NightSettings.familyNow == com.rawr.camera.night.NightFamily.Sky
            nightGaveUpAt = 0L
            // Long exp. keeps its short wait (daylight Smooth motion is taken in the hand).
            val waitMs = if (sky) NIGHT_STEADY_WAIT_S * 1_000L else 2_000L
            val until = android.os.SystemClock.uptimeMillis() + waitMs
            try {
                while (!nightSteadyNow.value && android.os.SystemClock.uptimeMillis() < until) {
                    if (sky) nightWaitLeft = (((until - android.os.SystemClock.uptimeMillis()) + 999L) / 1000L).toInt()
                    kotlinx.coroutines.delay(50L)
                }
            } finally {
                nightWaitLeft = null
            }
            if (sky && !nightSteadyNow.value) {
                nightGaveUpAt = android.os.SystemClock.uptimeMillis()
                android.util.Log.i("RawrNight", "NIGHT_STEADY_GAVE_UP after ${NIGHT_STEADY_WAIT_S}s: no run")
                return@launch
            }
            if (com.rawr.camera.night.NightRun.run.value == null) dispatch(com.rawr.camera.architecture.StartNight(
                com.rawr.camera.night.NightSettings.plan.value, com.rawr.camera.night.NightSettings.timeS.value))
        }
    }
    val burstFps by com.rawr.camera.burst.BurstSettings.fps.collectAsState()
    val burstPre by com.rawr.camera.burst.BurstSettings.pre.collectAsState()
    val burstFormat by com.rawr.camera.burst.BurstSettings.format.collectAsState()
    // Pre-capture ring: armed in Burst while the screen is on and no run is going (a run freezes it; it re-arms
    // after); off on leaving Burst or the screen.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val screenStarted by lifecycle.currentStateFlow.collectAsState()
    // Burst's intervalometer (Dec 11, user: timed bursts belong to Burst): on, the shutter starts a timed run of Photo's
    // shots (merge and frames as in Photo), so no pre-capture ring.
    val timedSettings by com.rawr.camera.burst.TimedBurstSettings.values.collectAsState()
    val burstTimed = burst && timedSettings.enabled
    val ringOn = burst && !burstTimed && !bracketOn && burstPre > 0 && !state.burst.running &&
        screenStarted.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    val extrasForRing = LocalCaptureExtras.current
    LaunchedEffect(ringOn, burstPre, burstFps, state.selectedLensId) {
        if (ringOn) extrasForRing.onArmPrecapture(burstPre, burstFps)
        else if (!state.burst.running) extrasForRing.onArmPrecapture(0, burstFps)
    }
    var burstPreFill by remember { mutableStateOf(0f) }
    LaunchedEffect(ringOn, burstPre, burstFps) {
        burstPreFill = 0f
        while (ringOn) {
            burstPreFill = extrasForRing.precaptureHeld() / (burstPre * burstFps).coerceAtLeast(1).toFloat()
            kotlinx.coroutines.delay(250L)
        }
    }
    // Photo's own row (S · A · I); Pro, Pano and Burst use the Pro row (Nov 19).
    val simplePhoto = !isVideo && !LocalCaptureExtras.current.proUi && !pano && !burst && !night
    // X14U (Nov 29): the grip is set per mode (Settings → Display → Grip controls).
    val gripContext = LocalContext.current
    remember(gripContext) {
        com.rawr.camera.settings.model.GripLeverSettings.init(gripContext)
        com.rawr.camera.settings.model.GripControlSettings.init(gripContext)
        com.rawr.camera.settings.model.MyPanelSettings.init(gripContext)
    }
    val gripMode = when {
        isVideo -> com.rawr.camera.settings.model.GripMode.Video
        pano -> com.rawr.camera.settings.model.GripMode.Pano
        burst -> com.rawr.camera.settings.model.GripMode.Burst
        simplePhoto -> com.rawr.camera.settings.model.GripMode.Photo
        else -> com.rawr.camera.settings.model.GripMode.Pro
    }
    val gripConfig = com.rawr.camera.settings.model.GripControlSettings.resolve(
        gripMode, LocalCaptureExtras.current.tools.gripDial, videoLockSettings.enabled)
    // Lens pill memory: the focal length last in use per mode (digital ones too) comes back when the screen starts,
    // and a hidden lens is never landed on at its own focal length (start, mode change, a lens picked elsewhere): the
    // nearest focal length on the pill takes its place. Pinch and the ruler are left alone.
    val lensMemory = remember {
        hostView.context.getSharedPreferences("x14u_lens_memory", android.content.Context.MODE_PRIVATE)
    }
    val lensRestored = remember { mutableSetOf<String>() }
    // Night sky plans' lenses (Dec 18, user): the 1x and the 3x (75 mm f/1.8).
    val astroLenses = zoomChain.map { it.first }
        .filter { it == ASTRO_LENS || com.rawr.camera.night.NightPlanner.isSkyTele(it) }.toSet()
    val lensSet = LocalCaptureExtras.current.tools.lensButtons.forMode(com.rawr.camera.settings.model.LensMode.of(isVideo, pano))
        .let { set ->
            if (!astroLock) set
            else com.rawr.camera.settings.model.LensButtonSet(hidden = zoomChain.map { it.first }.filter { it !in astroLenses }.toSet())
        }
    // Night sky plans (Dec 18, user): onto the 1x at its own zoom, at the focus last set in Night on that lens
    // (NightSettings.nightFocusD; 1.6 m the first time on the X14U, whose scale reads true infinity at ~1.6 m), in MF;
    // AF back when the sky plan goes, if it set MF. No AF in Night: moving the loupe's box only zooms (AF hunted on faint
    // stars and moved the lens off the setting, Dec 17).
    // The lens whose Night focus was set on entering (a lens change sets the new lens's own).
    val astroSetFocus = remember { arrayOf<String?>(null) }
    val astroNow by androidx.compose.runtime.rememberUpdatedState(astroLock)
    val nightNormalized: (Float) -> Float = { d ->
        com.rawr.camera.model.mfNormalizedFromDiopters(d, latestState.capabilities.manualFocus.minimumFocusDistance) ?: 1f
    }
    // Night's focus as asked (dioptres) and its near-side settle (Dec 18, tripod test: the same 1.6 m reached from 5 m had
    // ~58% of the detail of the one reached from 1 m: MF backlash). Once the slider rests after a move towards near, the
    // lens goes NIGHT_SETTLE_D nearer and comes back, so every value is reached moving towards far, as from 1 m. Then the
    // value is kept as this lens's Night focus. `adb shell setprop debug.rawr.night_settle 0` = no settle (else
    // centi-dioptres past, default 10).
    var nightFocusAsk by remember { mutableStateOf<Float?>(null) }
    val nightFocusSettled = remember { floatArrayOf(Float.NaN) }
    val setNightFocus: (Float) -> Unit = { d ->
        if (latestState.focus.mode != FocusMode.Mf) dispatch(SetFocusMode(FocusMode.Mf))
        dispatch(SetManualFocus(nightNormalized(d)))
        nightFocusAsk = d
    }
    LaunchedEffect(nightFocusAsk) {
        val d = nightFocusAsk ?: return@LaunchedEffect
        kotlinx.coroutines.delay(250L)  // the slider still moving: wait for it to rest
        val from = nightFocusSettled[0]
        val settle = com.rawr.camera.integration.DebugProps.int("debug.rawr.night_settle", NIGHT_SETTLE_CD)
            .coerceIn(0, 50) / 100f
        if (settle > 0f && (from.isNaN() || d > from + .0005f)) {
            dispatch(SetManualFocus(nightNormalized(d + settle)))
            kotlinx.coroutines.delay(300L)
            dispatch(SetManualFocus(nightNormalized(d)))
            android.util.Log.i("RawrNight", "NIGHT_FOCUS_SETTLE d=$d from=$from past=${d + settle}")
        }
        nightFocusSettled[0] = d
        if (astroNow) com.rawr.camera.night.NightSettings.setNightFocusD(latestState.selectedLensId, d)
    }
    // Where the lens was asked to be (dioptres): the loupe's label and the star peaking's lens position.
    val nightAskedD = (1f - state.focus.mfNormalized) * state.capabilities.manualFocus.minimumFocusDistance.coerceAtLeast(0f)
    // Astro (Dec 9, user): DCG on for the run's lens (ISO 800 analog in 14 bits: the same noise as ISO 3200 in 10 bits,
    // 2 stops more room before bright stars clip), the user's pick put back when Astro goes. The lens's on/off row
    // named DCG; nothing happens on a lens without one.
    val astroDcgPrior = remember { intArrayOf(-1) }  // the row's pick before Astro turned DCG on; -1: Astro didn't
    val astroDcgLens = remember { arrayOf<String?>(null) }
    val astroDcgRow = lensOptions?.options?.indexOfFirst { it.toggle && it.name.trim().contains("dcg", ignoreCase = true) } ?: -1
    LaunchedEffect(astroLock, state.selectedLensId, state.capabilities.manualFocus.supported, astroDcgRow, lensOptions?.picks) {
        if (astroLock) {
            if (state.selectedLensId !in astroLenses && zoomChain.any { it.first == ASTRO_LENS }) {
                // The sky lens used last (the 1x the first time), at its own zoom.
                val lens = com.rawr.camera.night.NightSettings.skyLens()?.takeIf { it in astroLenses } ?: ASTRO_LENS
                zoom = zoomChain.firstOrNull { it.first == lens }?.second ?: 1f
                dispatch(SelectLens(lens))
                return@LaunchedEffect
            }
            if (state.selectedLensId in astroLenses) com.rawr.camera.night.NightSettings.setSkyLens(state.selectedLensId)
            val o = lensOptions
            if (o != null && astroDcgRow >= 0 && astroDcgRow !in o.unavailable && astroDcgPrior[0] < 0) {
                val pick = o.picks.getOrElse(astroDcgRow) { 0 }
                if (pick != 1) {
                    astroDcgPrior[0] = pick
                    astroDcgLens[0] = o.lensId
                    android.util.Log.i("RawrNight", "ASTRO_DCG on (was $pick) lens=${o.lensId}")
                    onQuickEvent(CaptureQuickEvent.SelectLensOption(o.lensId, astroDcgRow, 1))
                    return@LaunchedEffect  // the camera restarts with DCG; focus is set when it is back
                }
            }
            if (state.capabilities.manualFocus.supported && astroSetFocus[0] != state.selectedLensId) {
                // Wherever the lens was (AF, Pro), the start is reached from the near side too.
                nightFocusSettled[0] = Float.NaN
                val start = com.rawr.camera.night.NightSettings.nightFocusD(state.selectedLensId)
                android.util.Log.i("RawrNight", "NIGHT_FOCUS_START lens=${state.selectedLensId} d=$start")
                setNightFocus(start)
                astroSetFocus[0] = state.selectedLensId
            }
        } else {
            if (astroSetFocus[0] != null) {
                astroSetFocus[0] = null
                nightFocusAsk = null
                nightFocusSettled[0] = Float.NaN
                dispatch(SetFocusMode(FocusMode.Af))
            }
            val lens = astroDcgLens[0]
            if (astroDcgPrior[0] >= 0 && lens != null && astroDcgRow >= 0 && lensOptions?.lensId == lens) {
                android.util.Log.i("RawrNight", "ASTRO_DCG back to ${astroDcgPrior[0]} lens=$lens")
                onQuickEvent(CaptureQuickEvent.SelectLensOption(lens, astroDcgRow, astroDcgPrior[0]))
                astroDcgPrior[0] = -1
                astroDcgLens[0] = null
            }
        }
    }
    // Night sky plans (Dec 17, user): the viewfinder at the plan's frame exposure before the run, so stars show for
    // focusing (Auto stays dark under the stars). Asked again after a run, a camera restart (DCG) or an exposure change.
    LaunchedEffect(astroLock, nightRunning, nightPlanAsked, state.exposureControl.mode, state.selectedLensId,
        lensOptions?.picks, isVideo, com.rawr.camera.night.NightSettings.focusViewMs, com.rawr.camera.night.NightSettings.starView) {
        if (astroLock && !nightRunning && !isVideo) {
            kotlinx.coroutines.delay(300L)  // after a restart / the mode's own exposure lands
            dispatch(com.rawr.camera.architecture.NightFocusView(nightPlanAsked))
        } else if (!nightRunning) dispatch(com.rawr.camera.architecture.NightFocusView(null))
    }
    // Astro (Dec 23, user: "the ruler should not be open by default"): the loupe and the F ruler start closed; F (★)
    // in the exposure row opens both, tapping it again (or the loupe's ✕) closes both. They close for a run and when
    // the sky plans go.
    val astroLoupe = remember { booleanArrayOf(false) }
    LaunchedEffect(astroLock, nightRunning) {
        if ((!astroLock || nightRunning) && astroLoupe[0]) {
            astroLoupe[0] = false
            loupeOpen = false
        }
    }
    LaunchedEffect(astroLock, loupeOpen) { com.rawr.camera.night.NightRun.hidePeaking = astroLock && !loupeOpen }
    LaunchedEffect(astroLock, nightDaylight) {
        if (astroLock && nightDaylight && loupeOpen) { loupeOpen = false; astroLoupe[0] = false }
    }
    val astroFocusTapped = remember { arrayOf<String?>(null) }
    LaunchedEffect(selected, astroLock) {
        val was = astroFocusTapped[0]
        astroFocusTapped[0] = selected
        if (!astroLock || nightRunning || isVideo) return@LaunchedEffect
        if (selected == "af" && !loupeOpen) { loupeOpen = true; astroLoupe[0] = true }
        else if (was == "af" && selected == null && loupeOpen) { loupeOpen = false; astroLoupe[0] = false }
    }
    val memoryKey = if (isVideo) "video" else "photo"
    val pillStops = if (pano || chainLens == null) emptyList() else lensSet.digital.filter { it.on }
        .mapNotNull { com.rawr.camera.settings.model.resolveDigitalStop(it.mm, zoomChain) }
    zoomFloor[0] = (zoomChain.filter { it.first !in lensSet.hidden }.map { it.second } + pillStops.map { it.zoom })
        .minOrNull() ?: 0f
    val atOwnFocal = if (isVideo) state.videoCrop.digitalZoom <= 1.001f else !zoomOn || zoomCrop <= 1.005f
    val pillStopNow = pillStops.firstOrNull { stop ->
        if (isVideo) stop.lens == state.selectedLensId && kotlin.math.abs(state.videoCrop.digitalZoom - stop.crop) <= stop.crop * .01f
        else zoomOn && kotlin.math.abs(zoom - stop.zoom) <= stop.zoom * .01f
    }
    val goToStop: (com.rawr.camera.settings.model.ResolvedStop) -> Unit = { stop ->
        if (isVideo) {
            dispatch(SetVideoCrop(state.videoCrop.copy(digitalZoom = stop.crop)))
            if (stop.lens != state.selectedLensId) dispatch(SelectLens(stop.lens))
        } else {
            setZoom(stop.zoom)
        }
    }
    val goToLens: (String) -> Unit = { id ->
        zoomChain.firstOrNull { it.first == id }?.let { zoom = it.second }
        if (id != state.selectedLensId) dispatch(SelectLens(id))
    }
    LaunchedEffect(state.selectedLensId, memoryKey, lensSet, zoomChain, atOwnFocal, recordingLock, pano) {
        val lens = chainLens ?: return@LaunchedEffect
        if (recordingLock || pano || !atOwnFocal) return@LaunchedEffect
        val lensMm = com.rawr.camera.settings.model.LensButtons.mmOf(lens.second)
        val remembered = lensMemory.getInt(memoryKey, 0)
        val visibleLenses = zoomChain.filter { it.first !in lensSet.hidden }
            .map { it.first to com.rawr.camera.settings.model.LensButtons.mmOf(it.second) }
        // Start of the screen: back to the digital focal length last used on this lens.
        if (lensRestored.add(memoryKey)) {
            pillStops.firstOrNull { it.mm == remembered && it.lens == lens.first }?.let { goToStop(it); return@LaunchedEffect }
        }
        if (lens.first !in lensSet.hidden) return@LaunchedEffect
        // Pinch / ruler onto a hidden lens: it stays (its live zoom shows on it).
        if (android.os.SystemClock.uptimeMillis() - zoomGestureAt[0] < 1500L) return@LaunchedEffect
        val candidates: List<Pair<Any, Int>> = pillStops.map { it to it.mm } + visibleLenses.map { it.first to it.second }
        val target = candidates.firstOrNull { it.second == remembered }
            ?: candidates.minWithOrNull(compareBy<Pair<Any, Int>>({ kotlin.math.abs(it.second - lensMm) },
                // Equally near: a digital focal length on this lens first (no lens switch).
                { if ((it.first as? com.rawr.camera.settings.model.ResolvedStop)?.lens == lens.first) 0 else 1 },
                { -it.second }))
        when (val item = target?.first) {
            is com.rawr.camera.settings.model.ResolvedStop -> goToStop(item)
            is String -> goToLens(item)
            else -> Unit
        }
    }
    // What is on the pill now, remembered for next time (not mid-pinch, not before this mode's restore).
    LaunchedEffect(state.selectedLensId, pillStopNow, atOwnFocal, memoryKey) {
        val lens = chainLens ?: return@LaunchedEffect
        if (memoryKey !in lensRestored || pano) return@LaunchedEffect
        val mm = pillStopNow?.mm ?: if (atOwnFocal) com.rawr.camera.settings.model.LensButtons.mmOf(lens.second) else return@LaunchedEffect
        lensMemory.edit().putInt(memoryKey, mm).apply()
    }
    val panoSet = remember { PanoSet() }
    val panoMotion = rememberPanoMotion(pano)
    // Timed burst (Nov 17): with it on, the shutter in Photo / Pro starts a run (a photo every interval, focus and
    // WB locked, exposure too when asked); the shutter stops it. While it runs the row is locked like a pano set.
    val timedRun = remember { TimedRun() }
    // Dec 11: in Burst only (its top bar button); other modes turn it off.
    val timedReady = burstTimed && !isVideo && !pano && !night
    var timedNow by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val timedState by rememberUpdatedState(state)
    val timedExtras = LocalCaptureExtras.current
    LaunchedEffect(timedRun.running) {
        while (timedRun.running) {
            val now = android.os.SystemClock.uptimeMillis()
            timedNow = now
            // Saves still going from earlier photos: wait a little rather than pile them up.
            if (now >= timedRun.nextAt && timedState.pendingCaptures.count { !it.terminal } < 4) {
                // Straight to the shutter: a self-timer would delay every photo (and the next press cancel its countdown).
                // Dec 11 (user: a 25 min 5x time-lapse went soft after ~4 min): each shot's focus in the log, to see
                // whether and when it moved (focus mode, lens position in diopters, the native readout).
                android.util.Log.i("RawrTimed", "TIMED_SHOT n=${timedRun.shots + 1} focus=${timedState.focus.mode} " +
                    "diopters=${timedState.focus.appliedFocusDiopters} readout=${timedState.focus.backendNativeReadout} " +
                    "lens=${timedState.selectedLensId} iso=${timedState.exposureControl.requestedIsoId} " +
                    "shutter=${timedState.exposureControl.requestedShutterId}")
                timedRun.shoot { if (!timedExtras.onFullSizeShot()) dispatch(com.rawr.camera.architecture.TriggerCaptureNow) }
                if (timedRun.finished) {
                    kotlinx.coroutines.delay(600L)
                    timedRun.end(timedState, dispatch)
                }
            }
            kotlinx.coroutines.delay(100L)
        }
    }
    // The screen stays on through a run.
    androidx.compose.runtime.DisposableEffect(timedRun.running) {
        hostView.keepScreenOn = timedRun.running
        onDispose { hostView.keepScreenOn = false }
    }
    // Leaving Photo / Pro, turning it off or leaving the screen ends a run.
    LaunchedEffect(timedReady, screenStarted.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
        if (timedRun.running && (!timedReady || !screenStarted.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))) {
            timedRun.end(timedState, dispatch)
        }
    }
    val timedPress: () -> Unit = {
        if (timedRun.running) timedRun.end(state, dispatch)
        else if (timedReady) {
            closeAll()
            timedRun.start(state, dispatch, timedSettings, hostView.context)
        }
    }
    // A pano set or a timed burst run locks the row (and the lens pill).
    val panoLocked = (pano && panoSet.inSet) || timedRun.running || nightRunning
    // A set locks the row: an open editor (EV's ruler, a pano choice) closes when it starts.
    LaunchedEffect(panoLocked) { if (panoLocked) selected = null }
    val panoScope = androidx.compose.runtime.rememberCoroutineScope()
    val panoExtras = LocalCaptureExtras.current
    val panoState by rememberUpdatedState(state)
    val panoContext = androidx.compose.ui.platform.LocalContext.current
    // Dec 11: the hot pixel teach. Armed state from the flag file on start; while armed, the answer of the next photo
    // (written by the native develop) as a short message.
    LaunchedEffect(Unit) { com.rawr.camera.night.HotPixelTeach.refresh(panoContext.filesDir) }
    X14uHotPixelTeachMode(state, dispatch)
    LaunchedEffect(com.rawr.camera.night.HotPixelTeach.armed) {
        while (com.rawr.camera.night.HotPixelTeach.armed) {
            com.rawr.camera.night.HotPixelTeach.takeResult(panoContext.filesDir)?.let {
                android.widget.Toast.makeText(panoContext, it, android.widget.Toast.LENGTH_LONG).show()
            }
            kotlinx.coroutines.delay(400)
        }
    }
    // A set needs two frames (Nov 18): one stopped after frame 1 drops that frame (it isn't a panorama) and says so.
    val panoDropSingle: () -> Unit = {
        if (panoSet.frames == 1) {
            panoExtras.onPanoUndo(panoSet.frameTag(1))
            android.widget.Toast.makeText(panoContext, "A panorama needs 2 frames or more: frame removed", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val panoDone: () -> Unit = {
        // A finished set (stop or complete) is merged on the phone when that's on (Settings → JPEG).
        if (panoSet.frames >= 2) {
            panoExtras.onPanoMerge(
                panoSet.tag, panoSet.frames, panoSet.startedAtMillis, panoSet.spanDegrees, panoSet.heldVertical,
                panoSet.orientations.toList(), panoSet.fovX
            )
        }
        panoDropSingle()
        panoSet.end(panoState, dispatch)
    }
    // Dec 3: the tone curve stays as frame 1 had it for the whole set (frames that differ show as seams).
    LaunchedEffect(panoSet.inSet) { panoExtras.onPanoToneHold(panoSet.inSet) }
    // Each frame keeps a small copy of the viewfinder for the strip under it.
    val panoShootNow: () -> Unit = {
        panoSet.shoot(panoMotion(), dispatch)
        val n = panoSet.frames
        preview.snapshot { bitmap -> panoSet.putThumb(n, bitmap) }
    }
    // The shutter starts a set (frame 1 after the locks settle) and stops it; the frames between take themselves.
    val panoShoot: () -> Unit = shoot@{
        if (recordingLock || panoSet.arming) return@shoot
        if (panoSet.frames > 0) return@shoot panoDone()
        // No orientation yet (sensor silent, see rememberPanoMotion): a set started now would take frame 1, lock
        // focus, exposure and white balance, and never go on. Say so and leave everything as it is.
        if (panoMotion() == null) {
            android.util.Log.w("RawrPano", "PANO_NO_MOTION at the shutter: set not started")
            android.widget.Toast.makeText(panoContext, "Motion sensor not ready: try again in a moment", android.widget.Toast.LENGTH_SHORT).show()
            return@shoot
        }
        panoSet.start(panoState, dispatch, com.rawr.camera.settings.model.ZoomChain.factorOf(panoState.selectedLensId) ?: 1f)
        // Dec 3: with merging on, frame 1 waits longer. The locks (exposure, focus, white balance) change the camera's
        // request, and 400 ms after them the merge ring had no usable frames yet: frame 1 came out a single frame
        // while the rest were merged, and the different processing showed as a seam in the sky.
        val armMs = if (panoState.experimentalMultiframeEnabled) 1200L else 400L
        panoScope.launch {
            kotlinx.coroutines.delay(armMs)
            if (panoSet.arming) panoShootNow()
        }
    }
    val panoFrame: () -> Unit = { if (panoSet.frames > 0) panoShootNow() }
    val panoUndo: () -> Unit = { panoSet.undo(panoState, dispatch)?.let(panoExtras.onPanoUndo) }
    // The grip's full press does what the shutter does here (start / stop a timed burst, a Pano frame).
    val gripShutter by rememberUpdatedState(
        when {
            timedReady || timedRun.running -> timedPress
            pano -> panoShoot
            else -> null
        }
    )
    androidx.compose.runtime.DisposableEffect(Unit) {
        com.rawr.camera.integration.GripEvents.shutterOverride = { gripShutter?.let { it(); true } ?: false }
        onDispose { com.rawr.camera.integration.GripEvents.shutterOverride = null }
    }
    // Leaving Pano (another mode, Video) ends the set, keeping its frames.
    LaunchedEffect(pano) {
        if (!pano && panoSet.inSet) {
            panoDropSingle()
            panoSet.end(panoState, dispatch)
        }
    }
    // Photo, Pro and Video each remember their own exposure mode (A·M·S·I) and white balance: switching mode saves
    // the one left and restores the one entered (a mode not visited yet keeps the current ones; Photo starts on A).
    // With "Remember last settings" (Dec 2) the memory is also kept across restarts (StartupSettings).
    // Dec 10: Night and Motion have their own entries (they shared Pro's, so Pro's manual shutter / ISO followed into
    // Motion, whose plan then read Pro's values instead of the scene: "Too bright" on every press after a fast Pro
    // shutter). Both always enter on A: their plans meter the scene and set the run's exposure themselves.
    val motionFamily = com.rawr.camera.night.NightSettings.familyNow == com.rawr.camera.night.NightFamily.Motion
    val uiMode = when {
        isVideo -> "video"
        night -> if (motionFamily) "motion" else "night"
        simplePhoto -> "photo"
        else -> "pro"
    }
    val modeMemory = androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(com.rawr.camera.settings.model.StartupSettings.restored("modes"))
    }
    var lastMode by remember { mutableStateOf(uiMode) }
    val exposureMode = state.exposureControl.mode
    // Dec 25: then auto WB's shift ("MODE,K,tint,mg,ab"; entries from before have none).
    val wbNow = "${state.whiteBalanceMode.name},${state.whiteBalanceTemperatureK},${state.whiteBalanceTint}," +
        "${state.whiteBalanceShiftMg},${state.whiteBalanceShiftAb}"
    fun memoryOf(raw: String): Map<String, String> =
        raw.split(';').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    // Dec 16 (user: Pro's locked shutter / ISO followed into Video): each mode also keeps its own locked shutter and
    // ISO ("MODE|wb|shutterId,isoId"), and a mode not visited yet enters on A instead of taking the current mode.
    val lockedNow = "${state.exposureControl.requestedShutterId},${state.exposureControl.requestedIsoId}"
    val pendingLocked = remember { mutableStateOf<Triple<ExposureMode, String, String>?>(null) }
    // Dec 25: the shift comes back in the mode the app opens in too (read before this screen writes its own entry).
    val startShift = remember {
        memoryOf(modeMemory.value)[uiMode]?.split('|')?.getOrNull(1)?.split(',')
            ?.let { (it.getOrNull(3)?.toIntOrNull() ?: 0) to (it.getOrNull(4)?.toIntOrNull() ?: 0) }
    }
    LaunchedEffect(Unit) {
        if (startShift != null && startShift != (state.whiteBalanceShiftMg to state.whiteBalanceShiftAb))
            dispatch(SetWhiteBalanceShift(startShift.first, startShift.second))
    }
    androidx.compose.runtime.SideEffect {
        // Not while a mode's saved values wait to be restored (the previous mode's would overwrite them).
        if (lastMode == uiMode && pendingLocked.value == null) {
            modeMemory.value = (memoryOf(modeMemory.value) + (uiMode to "${exposureMode.name}|$wbNow|$lockedNow"))
                .entries.joinToString(";") { "${it.key}=${it.value}" }
            com.rawr.camera.settings.model.StartupSettings.keep("modes", modeMemory.value)
        }
    }
    // Restores a mode's locked shutter / ISO when its camera session offers the saved values (the mode switch can
    // change the candidates a moment after the mode itself); only what the mode's exposure mode locks.
    LaunchedEffect(pendingLocked.value, state.exposureControl.mode, state.capabilities.shutter, state.capabilities.iso) {
        val (mode, shutterId, isoId) = pendingLocked.value ?: return@LaunchedEffect
        if (state.exposureControl.mode != mode) return@LaunchedEffect
        val shutterLocked = mode == ExposureMode.Manual || mode == ExposureMode.ShutterPriority
        val isoLocked = mode == ExposureMode.Manual || mode == ExposureMode.IsoPriority
        val shutterOk = !shutterLocked || state.capabilities.shutter.candidates.any { it.id == shutterId }
        val isoOk = !isoLocked || state.capabilities.iso.candidates.any { it.id == isoId }
        if (!shutterOk || !isoOk) return@LaunchedEffect
        if (shutterLocked && state.exposureControl.requestedShutterId != shutterId)
            dispatch(SetExposureCandidate(ExposureParameter.Shutter, shutterId))
        if (isoLocked && state.exposureControl.requestedIsoId != isoId)
            dispatch(SetExposureCandidate(ExposureParameter.Iso, isoId))
        pendingLocked.value = null
    }
    LaunchedEffect(uiMode) {
        if (lastMode == uiMode) return@LaunchedEffect
        lastMode = uiMode
        val saved = memoryOf(modeMemory.value)[uiMode]
        val parts = saved?.split('|')
        val exposureName = if (uiMode == "night" || uiMode == "motion") ExposureMode.Auto.name
            else parts?.getOrNull(0) ?: ExposureMode.Auto.name
        val target = exposureName.let { name -> ExposureMode.entries.firstOrNull { it.name == name } }
        if (target != null && target != state.exposureControl.mode && target in state.capabilities.supportedExposureModes) {
            dispatch(SetExposureMode(target))
        }
        // The mode's own locked values, applied once the new mode's camera offers them (see below).
        pendingLocked.value = parts?.getOrNull(2)?.split(',')?.takeIf { it.size == 2 && target != null }
            ?.let { Triple(target!!, it[0], it[1]) }
        val wb = parts?.getOrNull(1)?.split(',')
        val wbMode = wb?.getOrNull(0)?.let { name -> WhiteBalanceMode.entries.firstOrNull { it.name == name } }
        val temp = wb?.getOrNull(1)?.toIntOrNull()
        val tint = wb?.getOrNull(2)?.toIntOrNull()
        if (wbMode != null && temp != null && tint != null) {
            val mg = wb.getOrNull(3)?.toIntOrNull() ?: 0
            val ab = wb.getOrNull(4)?.toIntOrNull() ?: 0
            if (mg != state.whiteBalanceShiftMg || ab != state.whiteBalanceShiftAb) dispatch(SetWhiteBalanceShift(mg, ab))
            val locked = CaptureTransitions.isWhiteBalanceLocked(state)
            when {
                wbMode == WhiteBalanceMode.ManualTempTint && !locked -> dispatch(LockWhiteBalance(temp, tint))
                wbMode == WhiteBalanceMode.ManualTempTint ->
                    if (temp != state.whiteBalanceTemperatureK || tint != state.whiteBalanceTint)
                        dispatch(SetWhiteBalanceTempTint(temp, tint))
                wbMode != state.whiteBalanceMode -> dispatch(SetWhiteBalanceMode(wbMode))
            }
        }
    }
    // Dec 16 (user): the self-timer (3 s, 5 s, …) per mode: each mode keeps its own, a mode not visited yet starts Off.
    // Kept across restarts like the exposure memory ("Remember last settings").
    val timerKey = when {
        isVideo -> "video"
        pano -> "pano"
        burst -> "burst"
        night -> if (motionFamily) "motion" else "night"
        simplePhoto -> "photo"
        else -> "pro"
    }
    val timerMemory = androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(com.rawr.camera.settings.model.StartupSettings.restored("timers"))
    }
    var lastTimerKey by remember { mutableStateOf(timerKey) }
    androidx.compose.runtime.SideEffect {
        if (lastTimerKey == timerKey) {
            timerMemory.value = (memoryOf(timerMemory.value) + (timerKey to state.selfTimer.name))
                .entries.joinToString(";") { "${it.key}=${it.value}" }
            com.rawr.camera.settings.model.StartupSettings.keep("timers", timerMemory.value)
        }
    }
    LaunchedEffect(timerKey) {
        if (lastTimerKey == timerKey) return@LaunchedEffect
        lastTimerKey = timerKey
        val saved = memoryOf(timerMemory.value)[timerKey]
            ?.let { name -> com.rawr.camera.settings.model.SelfTimer.entries.firstOrNull { it.name == name } }
            ?: com.rawr.camera.settings.model.SelfTimer.Off
        if (saved != state.selfTimer) dispatch(com.rawr.camera.architecture.SetCaptureSelfTimer(saved))
    }
    // Aperture, per mode and lens: each mode remembers its own f-number; a mode not visited yet starts at f/2, the
    // main lens's sharpest stop and the camera's own aperture. "Remember last settings" on (Dec 2, default): the memory
    // survives a restart and a mode with none keeps the lens's saved pick; off: every mode starts at f/2 after a restart.
    val apertureRowIndex = apertureRow(lensOptions)
    // Motion keeps sharing Pro's aperture memory (only its exposure memory moved, Dec 10). Night (Dec 18, user: F3.2
    // from Pro followed into STAR TRAILS, 2 stops under its fixed 10 s ISO 800 frames) has its own entry and always
    // opens wide (f/1.63, what its plans assume); leaving puts the other mode's own aperture back.
    val apertureKey = "${if (uiMode == "motion") "pro" else uiMode}:${lensOptions?.lensId}"
    val apertureMemory = androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(com.rawr.camera.settings.model.StartupSettings.restored("aperture"))
    }
    var lastApertureKey by remember { mutableStateOf<String?>(null) }
    val apertureSelected = lensOptions?.options?.getOrNull(apertureRowIndex)?.selected
    androidx.compose.runtime.SideEffect {
        if (lastApertureKey == apertureKey && apertureSelected != null) {
            apertureMemory.value = (memoryOf(apertureMemory.value) + (apertureKey to apertureSelected.toString()))
                .entries.joinToString(";") { "${it.key}=${it.value}" }
            com.rawr.camera.settings.model.StartupSettings.keep("aperture", apertureMemory.value)
        }
    }
    // X14U (Dec 2): the f/2 pick follows "f/2 on its own camera" (camera 2's "f/2" on, camera 0's "f/2.0" off); a row
    // locked by another choice (50 MP holds camera 2's f/2) or a running take is left alone.
    LaunchedEffect(f2OwnCamera, lensOptions?.lensId, apertureRowIndex, recordingLock) {
        val options = lensOptions ?: return@LaunchedEffect
        val option = options.options.getOrNull(apertureRowIndex) ?: return@LaunchedEffect
        if (recordingLock || apertureRowIndex in options.locked || apertureRowIndex in options.unavailable) return@LaunchedEffect
        val labels = option.choices.map { it.label.trim() }
        val plain = labels.indexOf("f/2")
        val f20 = labels.indexOf("f/2.0")
        if (plain < 0 || f20 < 0) return@LaunchedEffect
        val target = when (option.selected) {
            f20 -> if (f2OwnCamera) plain else -1
            plain -> if (!f2OwnCamera) f20 else -1
            else -> -1
        }
        if (target >= 0) onQuickEvent(CaptureQuickEvent.SelectLensOption(options.lensId, apertureRowIndex, target))
    }
    LaunchedEffect(apertureKey, apertureRowIndex) {
        if (lastApertureKey == apertureKey) return@LaunchedEffect
        lastApertureKey = apertureKey
        val options = lensOptions ?: return@LaunchedEffect
        val option = options.options.getOrNull(apertureRowIndex) ?: return@LaunchedEffect
        val widest = option.choices.indices.minByOrNull { i ->
            option.choices[i].label.trim().removePrefix("f/").toDoubleOrNull() ?: Double.MAX_VALUE
        }
        val target = (if (uiMode == "night") widest else null)
            ?: memoryOf(apertureMemory.value)[apertureKey]?.toIntOrNull()
            ?: if (com.rawr.camera.settings.model.StartupSettings.values.value.remember) option.selected
            // X14U (Dec 2): the clean start's f/2 is camera 0's f/2.0 where it exists (no camera switch), else f/2.
            else option.choices.indexOfFirst { it.label.trim().equals("f/2.0", ignoreCase = true) }
                .takeIf { it >= 0 } ?: option.choices.indexOfFirst { it.label.trim().equals("f/2", ignoreCase = true) }
        // A row locked by another choice (50 MP holds f/2) or unused in this mode is left alone.
        val free = apertureRowIndex !in options.locked && apertureRowIndex !in options.unavailable
        if (free && target in option.choices.indices && target != option.selected && !recordingLock) {
            onQuickEvent(CaptureQuickEvent.SelectLensOption(options.lensId, apertureRowIndex, target))
        }
    }
    // Presets (Nov 17): the badge above Look opens the strip where the mode names are. Applying one puts its settings
    // in (view model) and its camera part here: lens (and zoom, crop, aperture) first, then, once the lens is
    // running, exposure and white balance. What doesn't fit (a lens or mode this mode lacks) is skipped.
    val presetsUi = LocalCaptureExtras.current.presets
    val filmRecipes = LocalCaptureExtras.current.filmRecipes
    val filmRecipeActions = LocalCaptureExtras.current.filmRecipeActions
    val lookCards = LocalCaptureExtras.current.lookCards
    val lookCardActions = LocalCaptureExtras.current.lookCardActions
    // Film off or video while the recipe editor is open: it closes, the film settings stay as they are.
    LaunchedEffect(film) {
        if (!film && filmEdit != null) {
            filmRecipeActions.finishEdit()
            filmEdit = null
            filmEditTurnedOn = false
        }
    }
    val presetActions = LocalCaptureExtras.current.presetActions
    var pendingPreset by remember { mutableStateOf<com.rawr.camera.settings.model.PresetCamera?>(null) }
    val apertureLabelNow = lensOptions?.options?.getOrNull(apertureRowIndex)?.let { it.choices.getOrNull(it.selected)?.label?.trim() }
    val presetCameraNow: () -> com.rawr.camera.settings.model.PresetCamera = {
        val ec = state.exposureControl
        val caps = state.capabilities
        val owners = state.exposureOwners()
        // Full manual: the EV cell is the render exposure.
        val renderEv = state.renderExposureTenths.takeIf { CaptureTransitions.evAdjustsRenderExposure(state) }
        val label = buildList {
            add(ec.mode.shortLabel)
            if (ExposureParameter.Shutter in owners) caps.shutter.candidate(ec.requestedShutterId)?.let { add(it.displayLabel) }
            if (ExposureParameter.Iso in owners) caps.iso.candidate(ec.requestedIsoId)?.let {
                add(if (it.displayLabel.all(Char::isDigit)) "ISO ${it.displayLabel}" else it.displayLabel)
            }
            if (ExposureParameter.Ev in owners) caps.ev.candidate(ec.requestedEvId)?.let { add("EV ${it.displayLabel}") }
            renderEv?.takeIf { it != 0 }?.let { add("EV ${renderExposureLabel(it)}") }
        }.joinToString(" · ")
        com.rawr.camera.settings.model.PresetCamera(
            exposure = com.rawr.camera.settings.model.PresetExposure(
                ec.mode.name, ec.requestedShutterId, ec.requestedIsoId, ec.requestedEvId, label, renderEv),
            whiteBalance = com.rawr.camera.settings.model.PresetWhiteBalance(
                state.whiteBalanceMode.name, state.whiteBalanceTemperatureK, state.whiteBalanceTint,
                state.whiteBalanceShiftMg, state.whiteBalanceShiftAb),
            lens = com.rawr.camera.settings.model.PresetLens(
                state.selectedLensId,
                if (zoomOn) zoom else 0f,
                if (isVideo) state.videoCrop.digitalZoom else 1f,
                apertureLabelNow
            )
        )
    }
    // Owners of S / ISO / EV in a mode (A: EV · M: SS, ISO · S: SS, EV · I: ISO, EV).
    fun ownersOf(mode: ExposureMode): Set<ExposureParameter> = when (mode) {
        ExposureMode.Auto -> setOf(ExposureParameter.Ev)
        ExposureMode.Manual -> setOf(ExposureParameter.Shutter, ExposureParameter.Iso)
        ExposureMode.ShutterPriority -> setOf(ExposureParameter.Shutter, ExposureParameter.Ev)
        ExposureMode.IsoPriority -> setOf(ExposureParameter.Iso, ExposureParameter.Ev)
    }
    // The camera part matches what is set now (anything this mode can't take counts as matching).
    val presetCameraMatches: (com.rawr.camera.settings.model.PresetCamera) -> Boolean = match@{ c ->
        c.exposure?.let { e ->
            val mode = ExposureMode.entries.firstOrNull { it.name == e.mode }
            // Photo and Pano don't run M (it counts as matching there).
            if (mode != null && mode in state.capabilities.supportedExposureModes && !(simplePhoto && mode == ExposureMode.Manual)) {
                val ec = state.exposureControl
                if (mode != ec.mode) return@match false
                val owners = ownersOf(mode)
                if (ExposureParameter.Shutter in owners && e.shutterId.isNotEmpty() && e.shutterId != ec.requestedShutterId &&
                    state.capabilities.shutter.candidate(e.shutterId) != null) return@match false
                if (ExposureParameter.Iso in owners && e.isoId.isNotEmpty() && e.isoId != ec.requestedIsoId &&
                    state.capabilities.iso.candidate(e.isoId) != null) return@match false
                if (ExposureParameter.Ev in owners && e.evId.isNotEmpty() && e.evId != ec.requestedEvId &&
                    state.capabilities.ev.candidate(e.evId) != null) return@match false
                if (e.renderEvTenths != null && CaptureTransitions.evAdjustsRenderExposure(state) &&
                    e.renderEvTenths != state.renderExposureTenths) return@match false
            }
        }
        c.whiteBalance?.let { w ->
            if (w.mode != state.whiteBalanceMode.name) return@match false
            if (w.mode == WhiteBalanceMode.ManualTempTint.name &&
                (w.kelvin != state.whiteBalanceTemperatureK || w.tint != state.whiteBalanceTint)) return@match false
            if (w.mode != WhiteBalanceMode.ManualTempTint.name &&
                (w.shiftMg != state.whiteBalanceShiftMg || w.shiftAb != state.whiteBalanceShiftAb)) return@match false
        }
        c.lens?.let { l ->
            if (state.capabilities.lenses.none { it.id == l.lensId }) return@let
            if (l.lensId != state.selectedLensId) return@match false
            if (zoomOn && l.zoom > 0f && abs(zoom - l.zoom) > l.zoom * .01f) return@match false
            if (isVideo && abs(state.videoCrop.digitalZoom - l.videoCrop) > .01f) return@match false
            if (l.aperture != null && apertureLabelNow != null && !l.aperture.equals(apertureLabelNow, ignoreCase = true)) return@match false
        }
        true
    }
    val activePreset = presetsUi.active
    // P0 marks only settings changes (its exposure, WB and lens are where a reset goes, not a look to keep).
    val presetChanged = activePreset != null && pendingPreset == null &&
        (presetsUi.settingsChanged || (!activePreset.isBaseline && !presetCameraMatches(activePreset.camera)))
    LaunchedEffect(pendingPreset) {
        if (pendingPreset != null) {
            kotlinx.coroutines.delay(5_000L)
            pendingPreset = null
        }
    }
    LaunchedEffect(pendingPreset, state.selectedLensId, state.cameraContextGeneration, state.exposureApplied.shutter == null, lensOptions,
        state.exposureControl.mode) {
        val c = pendingPreset ?: return@LaunchedEffect
        if (recordingLock) { pendingPreset = null; return@LaunchedEffect }
        c.lens?.let { l ->
            if (state.capabilities.lenses.none { it.id == l.lensId }) return@let
            if (l.lensId != state.selectedLensId) {
                val own = zoomChain.firstOrNull { it.first == l.lensId }?.second
                if (!isVideo && !pano && own != null) {
                    setZoom(if (l.zoom > 0f) l.zoom else own)
                } else {
                    dispatch(SelectLens(l.lensId))
                }
                // The rest once that lens runs.
                return@LaunchedEffect
            }
            if (zoomOn && l.zoom > 0f && abs(zoom - l.zoom) > l.zoom * .01f) setZoom(l.zoom)
            if (isVideo && abs(state.videoCrop.digitalZoom - l.videoCrop) > .01f) {
                dispatch(SetVideoCrop(state.videoCrop.copy(digitalZoom = l.videoCrop)))
            }
            val options = lensOptions
            val option = options?.options?.getOrNull(apertureRowIndex)
            if (l.aperture != null && options != null && option != null &&
                apertureRowIndex !in options.locked && apertureRowIndex !in options.unavailable) {
                val target = option.choices.indexOfFirst { it.label.trim().equals(l.aperture, ignoreCase = true) }
                if (target >= 0 && target != option.selected) {
                    onQuickEvent(CaptureQuickEvent.SelectLensOption(options.lensId, apertureRowIndex, target))
                }
            }
        }
        // Exposure values are the running camera's: wait for its first result after a lens switch.
        if (state.exposureApplied.shutter == null) return@LaunchedEffect
        c.exposure?.let { e ->
            val mode = ExposureMode.entries.firstOrNull { it.name == e.mode } ?: return@let
            if (mode !in state.capabilities.supportedExposureModes) return@let
            if (simplePhoto && mode == ExposureMode.Manual) return@let
            if (mode != state.exposureControl.mode) {
                dispatch(SetExposureMode(mode))
                // M: the rest once the camera reports M. Its EV is the render exposure, held at 0 in the other modes.
                if (mode == ExposureMode.Manual) return@LaunchedEffect
            }
            val owners = ownersOf(mode)
            val caps = state.capabilities
            if (ExposureParameter.Shutter in owners && caps.shutter.candidate(e.shutterId) != null)
                dispatch(SetExposureCandidate(ExposureParameter.Shutter, e.shutterId))
            if (ExposureParameter.Iso in owners && caps.iso.candidate(e.isoId) != null)
                dispatch(SetExposureCandidate(ExposureParameter.Iso, e.isoId))
            // No EV saved (P0 after "restore defaults"): 0, not the EV set before.
            val evId = e.evId.ifEmpty { caps.ev.zeroEvCandidateId() }
            if (ExposureParameter.Ev in owners && caps.ev.candidate(evId) != null)
                dispatch(SetExposureCandidate(ExposureParameter.Ev, evId))
        }
        c.whiteBalance?.let { w ->
            val wbMode = WhiteBalanceMode.entries.firstOrNull { it.name == w.mode } ?: return@let
            if (wbMode != WhiteBalanceMode.ManualTempTint &&
                (w.shiftMg != state.whiteBalanceShiftMg || w.shiftAb != state.whiteBalanceShiftAb))
                dispatch(SetWhiteBalanceShift(w.shiftMg, w.shiftAb))
            val locked = CaptureTransitions.isWhiteBalanceLocked(state)
            when {
                wbMode == WhiteBalanceMode.ManualTempTint && !state.capabilities.manualWhiteBalanceSupported -> Unit
                wbMode == WhiteBalanceMode.ManualTempTint && !locked -> dispatch(LockWhiteBalance(w.kelvin, w.tint))
                wbMode == WhiteBalanceMode.ManualTempTint ->
                    if (w.kelvin != state.whiteBalanceTemperatureK || w.tint != state.whiteBalanceTint)
                        dispatch(SetWhiteBalanceTempTint(w.kelvin, w.tint))
                wbMode != state.whiteBalanceMode -> dispatch(SetWhiteBalanceMode(wbMode))
            }
        }
        val renderEv = c.exposure?.renderEvTenths
        if (renderEv != null && state.exposureControl.mode == ExposureMode.Manual) {
            // After the preset's look and film reached the screen (with film on, EV is the meter and stays at 0).
            kotlinx.coroutines.delay(150L)
            dispatch(SetRenderExposureTenths(renderEv))
        }
        pendingPreset = null
    }
    val applyPreset: (PresetItem) -> Unit = { item ->
        presetActions.apply(item.id)
        val c = item.camera
        pendingPreset = if (c.exposure == null && c.whiteBalance == null && c.lens == null) null else c
    }
    // Long-press on the AF target: Photo opens AF · AF-L · MF below the exposure row, Pro opens its focus cell.
    LaunchedEffect(state.focus.selectorOpen) {
        if (state.focus.selectorOpen) {
            panel = null
            selected = if (simplePhoto) PHOTO_FOCUS_KEY else "af"
            dispatch(CloseFocusSelector)
        }
    }
    // Night (Dec 10, user: "auto is a no go for astro"): white balance is always manual there. Entering with auto (or
    // auto chosen elsewhere while in Night) locks Dark sky; a remembered Night value is restored by the mode memory.
    val wbLockedNow = CaptureTransitions.isWhiteBalanceLocked(state)
    LaunchedEffect(uiMode == "night", wbLockedNow) {
        if (uiMode == "night" && !wbLockedNow && state.capabilities.manualWhiteBalanceSupported) {
            val saved = memoryOf(modeMemory.value)["night"]?.split('|')?.getOrNull(1)?.split(',')
            val k = saved?.getOrNull(1)?.toIntOrNull()?.takeIf { saved.getOrNull(0) == WhiteBalanceMode.ManualTempTint.name }
            val t = saved?.getOrNull(2)?.toIntOrNull() ?: 0
            dispatch(LockWhiteBalance(k ?: NIGHT_WB_DEFAULT_K, if (k != null) t else 0))
        }
    }
    // Photo has no focus control: entering it returns focus to continuous AF.
    LaunchedEffect(simplePhoto) {
        if (simplePhoto && state.focus.mode != FocusMode.Af) dispatch(SetFocusMode(FocusMode.Af))
    }
    // Photo and Pano run S · A · I (Nov 19): full manual is the Pro mode, so M left over (a preset, Pro's last mode)
    // turns to A.
    LaunchedEffect(simplePhoto, state.exposureControl.mode) {
        if (simplePhoto && state.exposureControl.mode == ExposureMode.Manual &&
            ExposureMode.Auto in state.capabilities.supportedExposureModes) dispatch(SetExposureMode(ExposureMode.Auto))
    }

    // Cells and editors for what is showing.
    val cells: List<X14uCell>
    val editorFor: (String) -> X14uEditor
    when (panel) {
        null -> if (filmEditing) {
            val q = filmQuick!!
            cells = filmSectionCells(q)
            editorFor = { key -> filmSectionEditor(key, q, filmActions(onFilmEvent), filmItem) { filmItem = it } }
        } else {
            val all = exposureCells(state, quick, lensOptions, fiftyMp)
            val photoCells = if (simplePhoto) {
                // Photo: only the cells the exposure mode lets you set (A: EV · M: SS, ISO · S: SS, EV · I: ISO, EV), plus F.
                val owners = state.exposureOwners().map {
                    when (it) {
                        ExposureParameter.Ev -> "ev"
                        ExposureParameter.Shutter -> "ss"
                        ExposureParameter.Iso -> "iso"
                    }
                }
                owners.mapNotNull { k -> all.firstOrNull { it.key == k } } + all.filter { it.key == "f" }
            } else if (night && !motionFamily) {
                // Night sky (Dec 18, user's mockup): EV · SS (the plan's frame, locked) · focus in the middle · WB · VF
                // (the focusing viewfinder's speed, sky plans). The aperture is always wide open (f/1.63), so no F.
                // Dec 23 (user, Astro rethink): F shows the star focus asked with a ★ and opens the loupe and ruler;
                // VF became VIEW: STAR VIEW AUTO / ON / OFF, with the star view's speed beside its name.
                val byKey = all.associateBy { it.key }
                val view = com.rawr.camera.night.NightSettings.starView
                listOfNotNull(
                    byKey["ev"],
                    nightShot?.let { X14uCell(NIGHT_SS_KEY, nightShutterLabel(it.frameShutterS), "S", locked = true) },
                    if (astroLock) byKey["af"]?.copy(value = nightFocusLabel(nightAskedD), label = "★ F", auto = false,
                        muted = !astroFocusOk() && !loupeOpen)
                    else byKey["af"],
                    byKey["wb"],
                    if (astroLock) X14uCell(NIGHT_VF_KEY, view.label, "VIEW",
                        changed = view != com.rawr.camera.night.NightSettings.StarView.Auto,
                        labelSuffix = if (view == com.rawr.camera.night.NightSettings.StarView.Off) null
                            else com.rawr.camera.night.NightSettings.focusViewLabel(com.rawr.camera.night.NightSettings.focusViewMs))
                    else null
                )
            } else if (night) {
                // Motion (Dec 4, user): auto exposure; the plan sets shutter and ISO (shown in the viewfinder), so the
                // row keeps only EV, aperture, white balance and focus.
                all.filter { it.key == "ev" || it.key == "f" || it.key == "wb" || it.key == "af" }
            } else all
            cells = photoCells
            editorFor = { key ->
                if (key == ZOOM_KEY) zoomRuler(zoom, zoomChain, setZoom)
                else if (key == FRAMES_KEY) framesRuler(quick, onQuickEvent)
                else if (key == PHOTO_FOCUS_KEY) photoFocusEditor(state, dispatch, onMfTouch)
                else if (key == "f" && fiftyMp && apertureRow(lensOptions).let { it >= 0 && it in lensOptions!!.locked })
                    X14uEditor.Message("f/2 while 50 MP is on")
                else if (key == "wb" && night && !motionFamily) nightWbEditor(state, dispatch, wbTint, { wbTint = !wbTint })
                else if (key == "af" && astroLock) nightFocusRuler(state, nightAskedD, setNightFocus)
                else if (key == NIGHT_SS_KEY) X14uEditor.Message(
                    "${nightShot?.plan?.label ?: "Astro"} sets its frames: ${nightShot?.let { nightShutterLabel(it.frameShutterS) } ?: "–"} at ISO ${nightShot?.iso ?: "–"}, ${if (com.rawr.camera.night.NightPlanner.isSkyTele(state.selectedLensId)) "f/1.8" else "f/1.63"}")
                else if (key == NIGHT_VF_KEY) {
                    // STAR VIEW (Dec 23): AUTO / ON / OFF, then the star view's frame time (not for OFF).
                    val views = com.rawr.camera.night.NightSettings.StarView.entries
                    val view = com.rawr.camera.night.NightSettings.starView
                    val viewChips = X14uEditor.Chips(views.map { "STAR VIEW " + it.label }, views.indexOf(view)) { i ->
                        com.rawr.camera.night.NightSettings.chooseStarView(views[i])
                    }
                    val opts = com.rawr.camera.night.NightSettings.FOCUS_VIEW_MS
                    val speed = X14uEditor.Chips(
                        opts.map { com.rawr.camera.night.NightSettings.focusViewLabel(it) },
                        opts.indexOf(com.rawr.camera.night.NightSettings.focusViewMs),
                        enabled = view != com.rawr.camera.night.NightSettings.StarView.Off
                    ) { i -> com.rawr.camera.night.NightSettings.chooseFocusViewMs(opts[i]) }
                    X14uEditor.Stacked(viewChips, speed)
                }
                else exposureEditor(key, state, dispatch, lensOptions, recordingLock, onQuickEvent, wbTint, { wbTint = !wbTint }, onMfTouch, apertureLive = apertureLive, f2OwnCamera = f2OwnCamera)
            }
        }
        X14uPanel.Exposure -> {
            // Dec 22 (user's mockup): AE · LOW LIGHT · DETAIL, so no row scrolls; DR beside BALANCE (not with
            // Rextone, whose looks do it), sharpening and denoise under DETAIL.
            val tab = aeTab.takeIf { it in AE_TABS } ?: AE_TABS.first()
            cells = aeCells(quick, faceSettings.exposure, tab, settingsNow, isVideo)
            editorFor = { key ->
                if (settingsNow != null && (key == "ae.dr" || key.startsWith("detail.")))
                    detailEditor(key, settingsNow, isVideo, !quick.locked, editSettings)
                else aeEditor(key, quick, onQuickEvent)
            }
        }
        X14uPanel.Look -> {
            val tabs = lookTabs(film, lookEngine, lookColour)
            val tab = lookTab.takeIf { it in tabs } ?: tabs.first()
            when (tab) {
                "PROFILE" -> {
                    val label = renderProfiles.options.firstOrNull { it.id == renderProfiles.selectedId }?.label ?: "RAWR NTRL"
                    // X14U: an imported LUT gets its own STRENGTH (mixed over RAWR NTRL); film doesn't use the profile.
                    val lutId = (renderProfiles.selectedId as? com.rawr.camera.model.RenderProfileSelection.Imported)
                        ?.profileId?.takeIf { !renderProfiles.log }
                    val strength = lutId?.let { lutStrengths[it] ?: 1f } ?: 1f
                    val strengthPct = (strength * 100f).roundToInt()
                    cells = listOf(X14uCell("profile", label, if (renderProfiles.log) "LOG PROFILE" else "PROFILE")) +
                        if (lutId != null) listOf(X14uCell("profile.strength", "$strengthPct%", "STRENGTH",
                            changed = strengthPct != 100, enabled = !film)) else emptyList()
                    // LOG on lists the LOG profiles, LOG off the usual ones.
                    val options = renderProfiles.options
                    editorFor = { key ->
                        if (key == "profile.strength" && lutId != null) {
                            if (film) X14uEditor.Message("Film simulation doesn't use the profile")
                            else X14uEditor.Ruler(
                                count = 21,
                                index = (strength * 20f).roundToInt().coerceIn(0, 20),
                                valueText = "$strengthPct%",
                                label = { i -> if (i % 5 == 0) "${i * 5}" else null },
                                major = { i -> i % 5 == 0 },
                                spacing = 14.dp,
                                enabled = !renderProfiles.locked,
                                onReset = { com.rawr.camera.settings.model.LutStrengthSettings.set(lutId, 1f) },
                                onIndex = { new, _ -> com.rawr.camera.settings.model.LutStrengthSettings.set(lutId, new / 20f) }
                            )
                        } else X14uEditor.Chips(
                            options.map { it.label },
                            options.indexOfFirst { it.id == renderProfiles.selectedId },
                            enabled = !renderProfiles.locked
                        ) { i -> onSelectRenderProfile(options[i].id) }
                    }
                }
                "HL" -> {
                    val hl = quick.highlight
                    cells = listOf(
                        X14uCell("hl.method", listOf("Off", "Propagation", "Opposed")[hl.mode.ordinal], "METHOD",
                            changed = hl.mode != HighlightQuickMode.Off),
                        X14uCell("hl.compression", hl.compression.roundToInt().toString(), "COMPRESSION",
                            changed = hl.compression != hl.compressionDefault, enabled = hl.mode != HighlightQuickMode.Off)
                    )
                    editorFor = { key -> highlightEditor(key, quick, onQuickEvent) }
                }
                "FILM" -> {
                    val q = filmQuick!!
                    // Rextone: the look in use is the film look (LOOK chooses it), so no PRESET here.
                    cells = (if (lookEngine) emptyList()
                        else listOf(X14uCell("film.preset", q.activePresetName, "PRESET", changed = q.modified))) +
                        filmSectionCells(q)
                    editorFor = { key ->
                        if (key == "film.preset") {
                            X14uEditor.Chips(q.presets.map { it.label }, q.presets.indexOfFirst { it.id == q.selectedPresetId }) { i ->
                                onFilmEvent(CaptureFilmEvent.SelectPreset(q.presets[i].id))
                            }
                        } else {
                            filmSectionEditor(key, q, filmActions(onFilmEvent), filmItem) { filmItem = it }
                        }
                    }
                }
                else -> {
                    val agx = renderProfiles.agx
                    val profileLabel = renderProfiles.options.firstOrNull { it.id == renderProfiles.selectedId }?.label ?: "AgX"
                    val q = if (agx != null) agxStripState(agx, state.renderExposureTenths, profileLabel) else toneStripState(state)
                    // Rextone step 3: the look's Local tone and Dehaze switches follow the tone settings.
                    val look = renderProfiles.look.takeIf { lookEngine }
                    // X14U (Dec 22, user): with Rextone, TONE is the look's tone mapper settings: RAWR NTRL's (now in
                    // the look) and AgX's as before, the others' main TONEMAP settings; no EV (render exposure is per
                    // shot, on the exposure row in full manual).
                    // Dec 22, later (user, after Ed): CON first (tonal contrast, every tone look), then the mapper's
                    // main settings (CURVE = the mapper's own contrast); RAWR NTRL has none; a film look only the switches.
                    val toneLuts = renderProfiles.lookLuts.map { ToneLut(it.first, it.second) }
                    val quickTone = look?.takeIf { !it.filmOn }?.let { toneQuickCells(it, toneLuts, colour = tab == "COLOUR", saved = renderProfiles.savedLook) }
                    val mapperCells = when {
                        quickTone != null -> quickTone.map { X14uCell(it.key, it.value, it.label, changed = it.changed) } +
                            if (tab != "COLOUR" && look.tonemap == com.rawr.camera.settings.model.LookTonemap.CustomCurve)
                                listOf(X14uCell("look.curves", "Edit ›", "CURVES")) else emptyList()
                        look != null -> emptyList()
                        else -> configCells(q)
                    }
                    cells = if (renderProfiles.log) listOf(X14uCell("tone.log", "—", "NO TONE IN LOG", enabled = false))
                    else mapperCells + if (look != null && tab != "COLOUR") listOf(
                        // Dec 26 (user): "LOCAL TONE" is a hair wider than one of 6 cells: TONE wrapped out of sight.
                        X14uCell("look.localtone", if (look.localToneOn) "On" else "Off", "LOCAL",
                            changed = look.localToneOn != (renderProfiles.savedLook?.localToneOn ?: look.localToneOn), groupStart = true),
                        X14uCell("look.dehaze", if (look.dehazeOn) "On" else "Off", "DEHAZE",
                            changed = look.dehazeOn != (renderProfiles.savedLook?.dehazeOn ?: look.dehazeOn))
                    ) else emptyList()
                    val actions = if (agx != null) agxActions(dispatch) else toneActions(state, dispatch)
                    editorFor = { key ->
                        val quick = quickTone?.firstOrNull { it.key == key }
                        if (look != null && key == "look.curves") {
                            X14uEditor.Chips(listOf("Open the curves"), 0, enabled = !renderProfiles.locked) { toneEditAt = "CURVES" }
                        } else if (look != null && quick != null) {
                            quickToneEditor(quick, !renderProfiles.locked) { v ->
                                onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(quick.apply(look, v)))
                            }
                        } else if (look != null && (key == "look.localtone" || key == "look.dehaze")) {
                            val on = if (key == "look.localtone") look.localToneOn else look.dehazeOn
                            X14uEditor.Chips(listOf("Off", "On"), if (on) 1 else 0, enabled = !renderProfiles.locked) { i ->
                                val next = if (key == "look.localtone") look.copy(localToneOn = i == 1) else look.copy(dehazeOn = i == 1)
                                onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(next))
                            }
                        } else configEditor(key, q, actions)
                    }
                }
            }
        }
    }
    // Grip zoom lever with Smooth zoom (Nov 19, Photo / Pro): held, it zooms steadily (a doubling about every 1.2 s)
    // through the lenses as the zoom ruler does, with the ruler open to show where it is; it closes 1.5 s after the
    // lever is let go (if the lever opened it). Elsewhere, or with Lens steps, the lever steps along the pill.
    val leverZooms = zoomOn && !recordingLock && gripConfig.lever == com.rawr.camera.settings.model.GripLever.SMOOTH_ZOOM
    androidx.compose.runtime.DisposableEffect(leverZooms) {
        com.rawr.camera.integration.GripEvents.leverZooms = leverZooms
        onDispose { com.rawr.camera.integration.GripEvents.leverZooms = false }
    }
    val leverHeld by com.rawr.camera.integration.GripEvents.zoomHeld.collectAsState()
    val zoomNow by rememberUpdatedState(zoom)
    val setZoomNow by rememberUpdatedState(setZoom)
    var leverOpened by remember { mutableStateOf(false) }
    LaunchedEffect(leverHeld, leverZooms) {
        if (!leverZooms) return@LaunchedEffect
        if (leverHeld == 0) {
            if (leverOpened) {
                kotlinx.coroutines.delay(1500L)
                if (selected == ZOOM_KEY) selected = null
                leverOpened = false
            }
            return@LaunchedEffect
        }
        if (selected != ZOOM_KEY) {
            panel = null
            selected = ZOOM_KEY
            leverOpened = true
        }
        var last = androidx.compose.runtime.withFrameNanos { it }
        // Dec 16 (user: zooming out stopped at the lens below, e.g. 90 mm -> 75 mm): the lever's own running zoom.
        // Just under a lens the zoom is held at that lens until 3% below it (pinch hysteresis), so stepping from the
        // shown zoom each frame never got past it; the running value does, and the next lens down takes over.
        var running = zoomNow
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val seconds = (now - last) / 1e9f
            last = now
            running = (running * Math.pow(2.0, (leverHeld * seconds / 1.2f).toDouble()).toFloat())
                .coerceIn(maxOf(zoomFloor[0], zoomChain.firstOrNull()?.second ?: 0f),
                    com.rawr.camera.settings.model.ZoomChain.MAX_ZOOM)
            setZoomNow(running)
        }
    }
    val currentKey = if (panel == null && filmEditing) selected?.takeIf { k -> cells.any { it.key == k } } ?: cells.firstOrNull()?.key
    else if (panel == null) selected?.takeIf { k -> (k == PHOTO_FOCUS_KEY && simplePhoto) || (k == ZOOM_KEY && zoomOn) || (k == FRAMES_KEY && !isVideo) || cells.any { it.key == k } } else (panelKey?.takeIf { k -> cells.any { it.key == k } } ?: cells.firstOrNull()?.key)

    // ---- Photography Kit grip (Nov 29): per mode controls and menu navigation -------------------------------------
    // The dial (read over USB) and the lever step a control (its ruler or choices open to show it); the Rec button,
    // its hold and the half press run the mode's actions. With "Navigate menus" on, while a menu or panel is open
    // (one the grip itself showed doesn't count): lever next / previous item, dial its value, Rec Enter, half press
    // Back, Rec held closes all; the shutter closes them and shoots.
    val gripTools = LocalCaptureExtras.current.tools
    val halfHold = remember { X14uHalfHold() }
    val focusModeNow by rememberUpdatedState(state.focus.mode)
    val toolsNav = remember { X14uToolsNav() }
    LaunchedEffect(toolsOpen) { toolsNav.focus = 0 }
    var gripShown by remember { mutableStateOf<Triple<String?, X14uPanel?, String?>?>(null) }
    val gripStripsOpen = presetsOpen || (filmOpen && cardStripAvailable)
    val gripAnyMenu = selected != null || panel != null || toolsOpen || cropOpen || timedOpen || gripStripsOpen
    LaunchedEffect(gripAnyMenu) { if (!gripAnyMenu) gripShown = null }
    val gripOnly = gripShown == Triple(selected, panel, panelKey) && !toolsOpen && !cropOpen && !timedOpen && !gripStripsOpen
    val gripNavOn = com.rawr.camera.settings.model.GripControlSettings.navigateMenus
    val gripNavActive = gripNavOn && gripAnyMenu && !gripOnly && !(panel == null && selected == ZOOM_KEY && leverOpened) &&
        presetSheet == null && filmSheet == null
    toolsNav.active = gripNavActive && toolsOpen
    val markGripShown: () -> Unit = { gripShown = Triple(selected, panel, panelKey) }
    val stepEditor: (X14uEditor?, Int) -> Boolean = step@{ editor, steps ->
        when (editor) {
            is X14uEditor.Ruler -> if (editor.enabled) {
                val next = (editor.index + steps).coerceIn(0, editor.count - 1)
                if (next != editor.index) editor.onIndex(next, editor.index)
                true
            } else false
            is X14uEditor.Chips -> if (editor.enabled && editor.labels.isNotEmpty()) {
                val next = (editor.selected + steps).coerceIn(0, editor.labels.lastIndex)
                if (next != editor.selected) editor.onPick(next)
                true
            } else false
            is X14uEditor.Stacked -> {
                val below = editor.below
                if (below is X14uEditor.Ruler || below is X14uEditor.Chips) {
                    val r = below
                    when (r) {
                        is X14uEditor.Ruler -> if (r.enabled) {
                            val next = (r.index + steps).coerceIn(0, r.count - 1)
                            if (next != r.index) r.onIndex(next, r.index)
                            true
                        } else false
                        is X14uEditor.Chips -> if (r.enabled && r.labels.isNotEmpty()) {
                            val next = (r.selected + steps).coerceIn(0, r.labels.lastIndex)
                            if (next != r.selected) r.onPick(next)
                            true
                        } else false
                        else -> false
                    }
                } else if (editor.top.enabled && editor.top.labels.isNotEmpty()) {
                    val next = (editor.top.selected + steps).coerceIn(0, editor.top.labels.lastIndex)
                    if (next != editor.top.selected) editor.top.onPick(next)
                    true
                } else false
            }
            else -> false
        }
    }
    val gripLutId = (renderProfiles.selectedId as? com.rawr.camera.model.RenderProfileSelection.Imported)
        ?.profileId?.takeIf { !renderProfiles.log }
    val showLook: (String) -> Unit = { key ->
        selected = null
        presetsOpen = false
        filmOpen = false
        panel = X14uPanel.Look
        lookTab = "PROFILE"
        panelKey = key
    }
    // X14U Rextone step 3: with the look engine on, the grip steps through the shown looks (film looks only for the
    // film recipe controls), stopping at the ends unless [wrap].
    val stepLook: (Int, Boolean, Boolean) -> Unit = { steps, filmOnly, wrap ->
        val items = renderProfiles.looks.filter { !filmOnly || it.film }
        if (items.isNotEmpty() && !renderProfiles.locked) {
            val cur = items.indexOfFirst { it.id == renderProfiles.activeLookId }
            val next = when {
                cur < 0 -> if (steps > 0) 0 else items.lastIndex
                wrap -> (cur + steps).mod(items.size)
                else -> (cur + steps).coerceIn(0, items.lastIndex)
            }
            if (next != cur) onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.SavedLook(items[next].id))
        }
    }
    val stepRecipe: (Int, Boolean) -> Unit = { steps, allowOff ->
        // X14U (Dec 21): hidden recipes are skipped.
        val items = filmRecipes.visible
        if (lookEngine) stepLook(steps, false, false)
        else if (!isVideo && items.isNotEmpty()) {
            val on = state.filmSimEnabled
            val cur = if (!on) -1 else items.indexOfFirst { it.id == filmRecipes.activeId }
            val next = (cur + steps).coerceIn(if (allowOff) -1 else 0, items.lastIndex)
            if (next != cur) {
                if (next < 0) {
                    if (on) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
                } else {
                    if (!on) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
                    filmRecipeActions.apply(items[next].id)
                }
            }
        }
    }
    val stepPreset: (Int, Boolean) -> Unit = { steps, wrap ->
        val items = presetsUi.items
        if (items.isNotEmpty() && !recordingLock && !panoLocked) {
            val cur = items.indexOfFirst { it.id == presetsUi.activeId }
            val next = if (wrap) (cur + steps).mod(items.size) else (cur + steps).coerceIn(0, items.lastIndex)
            if (next != cur) applyPreset(items[next])
        }
    }
    // A control one step on (dial clicks, or a lever press: +1 T, -1 W).
    val gripTarget: (com.rawr.camera.settings.model.GripTarget, Int) -> Unit = { target, steps ->
        val key = target.key
        when (target) {
            com.rawr.camera.settings.model.GripTarget.Ev, com.rawr.camera.settings.model.GripTarget.Shutter,
            com.rawr.camera.settings.model.GripTarget.Iso, com.rawr.camera.settings.model.GripTarget.WhiteBalance,
            com.rawr.camera.settings.model.GripTarget.Aperture, com.rawr.camera.settings.model.GripTarget.Focus,
            com.rawr.camera.settings.model.GripTarget.Zoom -> {
                val k = if (key == "zoom") ZOOM_KEY else key
                val editor = when {
                    panoLocked || (recordingLock && (k == ZOOM_KEY || (k == "f" && !apertureLive))) -> null
                    k == ZOOM_KEY -> if (zoomOn) zoomRuler(zoom, zoomChain, setZoom) else null
                    k == "af" && astroLock -> nightFocusRuler(state, nightAskedD, setNightFocus)
                    else -> exposureEditor(k, state, dispatch, lensOptions, recordingLock, onQuickEvent, wbTint, { wbTint = !wbTint }, onMfTouch, apertureLive = apertureLive, f2OwnCamera = f2OwnCamera)
                }
                if (stepEditor(editor, steps)) {
                    panel = null
                    selected = k
                    markGripShown()
                }
            }
            com.rawr.camera.settings.model.GripTarget.Metering, com.rawr.camera.settings.model.GripTarget.AeEngine -> {
                if (stepEditor(aeEditor(key, quick, onQuickEvent), steps)) {
                    selected = null
                    presetsOpen = false
                    filmOpen = false
                    panel = X14uPanel.Exposure
                    panelKey = key
                    markGripShown()
                }
            }
            com.rawr.camera.settings.model.GripTarget.Profile -> if (lookEngine) {
                // Rextone: the look strip shows the step (as the film strip does for recipes).
                stepLook(steps, false, false)
                closeAll()
                filmOpen = true
                markGripShown()
            } else {
                val options = renderProfiles.options
                if (!renderProfiles.locked && options.isNotEmpty()) {
                    val cur = options.indexOfFirst { it.id == renderProfiles.selectedId }
                    val next = (cur + steps).coerceIn(0, options.lastIndex)
                    if (next != cur) onSelectRenderProfile(options[next].id)
                    showLook("profile")
                    markGripShown()
                }
            }
            com.rawr.camera.settings.model.GripTarget.LutStrength -> {
                val lut = gripLutId
                if (lut != null && !film && !renderProfiles.locked) {
                    val cur = ((lutStrengths[lut] ?: 1f) * 20f).roundToInt().coerceIn(0, 20)
                    val next = (cur + steps).coerceIn(0, 20)
                    if (next != cur) com.rawr.camera.settings.model.LutStrengthSettings.set(lut, next / 20f)
                    showLook("profile.strength")
                    markGripShown()
                }
            }
            com.rawr.camera.settings.model.GripTarget.Frames -> if (!isVideo && stepEditor(framesRuler(quick, onQuickEvent), steps)) {
                panel = null
                selected = FRAMES_KEY
                markGripShown()
            }
            com.rawr.camera.settings.model.GripTarget.FilmRecipe -> stepRecipe(steps, true)
            com.rawr.camera.settings.model.GripTarget.Preset -> stepPreset(steps, false)
            com.rawr.camera.settings.model.GripTarget.Selected ->
                if (panel != null || selected != null || filmEditing) currentKey?.let { stepEditor(editorFor(it), steps) }
        }
    }
    // Menu navigation: the next / previous item (lever), its value (dial), Enter, Back.
    val gripNavMove: (Int) -> Unit = { dir ->
        when {
            toolsOpen -> if (toolsChoice != null) toolsNav.stepChoice(dir) else toolsNav.move(dir)
            filmOpen && cardStripAvailable -> stepRecipe(dir, false)
            presetsOpen -> stepPreset(dir, false)
            cropOpen || timedOpen -> Unit
            cells.isNotEmpty() -> {
                val idx = cells.indexOfFirst { it.key == currentKey }
                var n = if (idx < 0) (if (dir > 0) 0 else cells.lastIndex) else idx + dir
                while (n in cells.indices && !cells[n].enabled) n += dir
                if (panel == X14uPanel.Look && n !in cells.indices) {
                    // Past the tab's ends: the next / previous tab (round).
                    val tabs = lookTabs(film, lookEngine, lookColour)
                    val t = (tabs.indexOf(lookTab).coerceAtLeast(0) + dir).mod(tabs.size)
                    lookTab = tabs[t]
                    panelMemory.lookTab = tabs[t]
                    panelKey = null
                } else if (panel == X14uPanel.Exposure && n !in cells.indices) {
                    val t = (AE_TABS.indexOf(aeTab).coerceAtLeast(0) + dir).mod(AE_TABS.size)
                    aeTab = AE_TABS[t]
                    panelMemory.aeTab = AE_TABS[t]
                    panelKey = null
                } else {
                    val k = cells[n.mod(cells.size)].key
                    if (panel != null) {
                        panelKey = k
                        panelMemory.remember(if (panel == X14uPanel.Look) "look.$lookTab" else "exposure.$aeTab", k)
                    } else selected = k
                }
            }
            else -> Unit
        }
    }
    val gripNavValue: (Int) -> Unit = { steps ->
        when {
            // My panel: the dial changes the ringed setting (Tools: it moves the ring).
            toolsOpen && toolsChoice == null && toolsNav.stepValue(steps) -> Unit
            toolsOpen || gripStripsOpen -> gripNavMove(steps)
            cropOpen || timedOpen -> Unit
            else -> currentKey?.let { stepEditor(editorFor(it), steps) }
        }
    }
    val gripBack: () -> Unit = {
        when {
            toolsOpen && toolsChoice != null -> toolsChoice = null
            toolsOpen -> openTools(false)
            filmOpen -> filmOpen = false
            presetsOpen -> presetsOpen = false
            cropOpen -> cropOpen = false
            timedOpen -> timedOpen = false
            panel != null -> panel = null
            selected != null -> selected = null
        }
    }
    val gripEnter: () -> Unit = {
        when {
            toolsOpen && toolsChoice != null -> toolsChoice = null
            toolsOpen -> toolsNav.tap()
            panel == X14uPanel.Look -> {
                val tabs = lookTabs(film, lookEngine, lookColour)
                val t = (tabs.indexOf(lookTab).coerceAtLeast(0) + 1).mod(tabs.size)
                lookTab = tabs[t]
                panelMemory.lookTab = tabs[t]
                panelKey = panelMemory.keyFor("look.${tabs[t]}")
            }
            panel == X14uPanel.Exposure -> {
                val t = (AE_TABS.indexOf(aeTab).coerceAtLeast(0) + 1).mod(AE_TABS.size)
                aeTab = AE_TABS[t]
                panelMemory.aeTab = AE_TABS[t]
                panelKey = panelMemory.keyFor("exposure.${AE_TABS[t]}")
            }
            else -> gripBack()
        }
    }
    // The 50 MP option of the lens (its run-as row): on / off (25 MP goes back to 50 MP).
    val gripFiftyMp: () -> Unit = {
        val o = lensOptions
        val row = o?.options?.indexOfFirst { opt -> opt.choices.any { !it.runAs.isNullOrBlank() } } ?: -1
        if (o != null && row >= 0 && row !in o.unavailable && !isVideo && !burst && !pano && !recordingLock) {
            com.rawr.camera.settings.model.FullSizeJpegSettings.setHalf(o.lensId, false)
            onQuickEvent(CaptureQuickEvent.SelectLensOption(o.lensId, row, if (o.picks.getOrElse(row) { 0 } == 1) 0 else 1))
        }
    }
    // A focus tap on the picture: focuses there, and METER on Spot meters there too.
    val focusTap: (com.rawr.camera.model.NormalizedPoint) -> Unit = { p ->
        dispatch(com.rawr.camera.architecture.TapFocusAt(p))
        if (quick.rawrAe.enabled && quick.rawrAe.metering == RawrMetering.Spot &&
            state.exposureControl.mode == ExposureMode.Auto)
            dispatch(com.rawr.camera.architecture.ActivateSpotAe(p))
    }
    val gripRun: (com.rawr.camera.settings.model.GripButton) -> Unit = { b ->
        when (b) {
            com.rawr.camera.settings.model.GripButton.Record, com.rawr.camera.settings.model.GripButton.RecordLocked -> when {
                !isVideo -> if (!recordingLock) dispatch(SetCaptureMode(CaptureMode.Video))
                videoControls.recording -> onToggleVideoRecording()
                videoControls.busy -> Unit
                b == com.rawr.camera.settings.model.GripButton.RecordLocked -> onVideoHoldLock()
                else -> onToggleVideoRecording()
            }
            com.rawr.camera.settings.model.GripButton.PhotoVideo ->
                if (!recordingLock) dispatch(SetCaptureMode(if (isVideo) CaptureMode.Photo else CaptureMode.Video))
            com.rawr.camera.settings.model.GripButton.Focus -> dispatch(com.rawr.camera.architecture.Refocus)
            // As a tap in the middle; in MF, Astro and the look editor only the point moves.
            com.rawr.camera.settings.model.GripButton.CenterFocus ->
                if (night || lookEditing || state.focus.mode == FocusMode.Mf)
                    dispatch(com.rawr.camera.architecture.CenterFocusPoint)
                else focusTap(com.rawr.camera.model.NormalizedPoint.Center)
            com.rawr.camera.settings.model.GripButton.AfLock -> when (state.focus.mode) {
                FocusMode.AfLock -> dispatch(SetFocusMode(FocusMode.Af))
                FocusMode.Af -> dispatch(SetFocusMode(FocusMode.AfLock))
                else -> Unit
            }
            com.rawr.camera.settings.model.GripButton.FiftyMp -> gripFiftyMp()
            com.rawr.camera.settings.model.GripButton.Hdr -> if (!isVideo) dispatch(com.rawr.camera.architecture.ToggleMultiframe)
            com.rawr.camera.settings.model.GripButton.Film -> if (!isVideo) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
            com.rawr.camera.settings.model.GripButton.NextPreset -> stepPreset(1, true)
            com.rawr.camera.settings.model.GripButton.NextFilmRecipe -> if (lookEngine) stepLook(1, true, true) else {
                val items = filmRecipes.visible
                if (!isVideo && items.isNotEmpty()) {
                    if (!state.filmSimEnabled) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
                    else {
                        val cur = items.indexOfFirst { it.id == filmRecipes.activeId }
                        filmRecipeActions.apply(items[(cur + 1).mod(items.size)].id)
                    }
                }
            }
            com.rawr.camera.settings.model.GripButton.AeEngine -> onQuickEvent(CaptureQuickEvent.ToggleRawrAe)
            com.rawr.camera.settings.model.GripButton.OpenLook -> if (panel == X14uPanel.Look) panel = null else {
                closeAll()
                panel = X14uPanel.Look
                panelKey = panelMemory.keyFor("look.$lookTab")
            }
            com.rawr.camera.settings.model.GripButton.OpenTools -> openTools(!toolsOpen)
            com.rawr.camera.settings.model.GripButton.OpenMyPanel -> {
                val shown = toolsOpen && MyPanelSettings.page == MyPanelSettings.Page.Mine
                MyPanelSettings.select(MyPanelSettings.Page.Mine)
                openTools(!shown)
            }
            com.rawr.camera.settings.model.GripButton.Nothing -> Unit
        }
    }
    // The Rec button: with a hold action, a press acts on release (before the hold time) and the hold at it.
    val gripRec = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val gripRecPress = remember { arrayOfNulls<(() -> Unit)>(1) }
    val gripScope = androidx.compose.runtime.rememberCoroutineScope()
    val gripRunNow by rememberUpdatedState(gripRun)
    val gripCloseNow by rememberUpdatedState(closeAll)
    val armRec: (() -> Unit, () -> Unit) -> Unit = { press, hold ->
        gripRec[0]?.cancel()
        gripRecPress[0] = press
        gripRec[0] = gripScope.launch {
            kotlinx.coroutines.delay(com.rawr.camera.settings.model.GripControlSettings.holdMs.toLong())
            gripRec[0] = null
            gripRecPress[0] = null
            hold()
        }
    }
    // The hold ends here however it was let go: its key, a mode change, the app leaving the front.
    LaunchedEffect(halfHold.on, halfHold.releasedAt, isVideo, pano, night) {
        if (!halfHold.on) return@LaunchedEffect
        if (halfHold.releasedAt != 0L) {
            // After a shot, focus and exposure stay while its last frames come in.
            if (halfHold.shot) kotlinx.coroutines.delay(HALF_HOLD_AFTER_SHOT_MS)
            halfHold.end(focusModeNow, dispatch)
        } else if (isVideo || pano || night) halfHold.end(focusModeNow, dispatch)
    }
    val halfHoldOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(halfHoldOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) halfHold.end(focusModeNow, dispatch)
        }
        halfHoldOwner.lifecycle.addObserver(observer)
        onDispose { halfHoldOwner.lifecycle.removeObserver(observer) }
    }
    val gripRouter: (com.rawr.camera.integration.GripEvents.Action) -> Boolean = { action ->
        when (action) {
            com.rawr.camera.integration.GripEvents.Action.Shutter -> {
                halfHold.shot = halfHold.on
                if (gripNavOn && gripAnyMenu && presetSheet == null && filmSheet == null) closeAll()
                false
            }
            com.rawr.camera.integration.GripEvents.Action.ShutterRelease -> false
            com.rawr.camera.integration.GripEvents.Action.Focus -> {
                when {
                    gripNavActive -> gripBack()
                    // Dec 25 (user): in Photo, Pro and Burst the half press holds what it set until it is let go.
                    gripConfig.halfPress == com.rawr.camera.settings.model.GripButton.Focus && !isVideo && !pano &&
                        !night -> halfHold.press(state.focus.mode, state.focus.target, dispatch)
                    else -> gripRun(gripConfig.halfPress)
                }
                true
            }
            com.rawr.camera.integration.GripEvents.Action.FocusRelease -> {
                halfHold.release()
                true
            }
            com.rawr.camera.integration.GripEvents.Action.Record -> {
                val stops = isVideo && videoControls.recording && gripConfig.rec in setOf(
                    com.rawr.camera.settings.model.GripButton.Record, com.rawr.camera.settings.model.GripButton.RecordLocked)
                val hold = gripConfig.recHold
                when {
                    gripNavActive -> armRec(gripEnter) { gripCloseNow() }
                    stops || hold == com.rawr.camera.settings.model.GripButton.Nothing -> gripRun(gripConfig.rec)
                    else -> { val press = gripConfig.rec; armRec({ gripRunNow(press) }) { gripRunNow(hold) } }
                }
                true
            }
            com.rawr.camera.integration.GripEvents.Action.RecordRelease -> {
                val pending = gripRec[0]
                if (pending != null) {
                    pending.cancel()
                    gripRec[0] = null
                    gripRecPress[0]?.invoke()
                }
                gripRecPress[0] = null
                true
            }
        }
    }
    val gripLeverRouter: (Int) -> Boolean = { dir ->
        if (gripNavActive) {
            gripNavMove(dir)
            true
        } else gripConfig.lever.target?.let { gripTarget(it, dir); true } ?: false
    }
    val gripDialNow by rememberUpdatedState { clicks: Int ->
        val steps = if (gripTools.gripDialReverse) -clicks else clicks
        if (gripNavActive) gripNavValue(steps) else gripTarget(gripConfig.dial, steps)
    }
    val gripRouterNow by rememberUpdatedState(gripRouter)
    val gripLeverNow by rememberUpdatedState(gripLeverRouter)
    androidx.compose.runtime.DisposableEffect(Unit) {
        com.rawr.camera.integration.GripEvents.router = { gripRouterNow(it) }
        com.rawr.camera.integration.GripEvents.leverRouter = { gripLeverNow(it) }
        onDispose {
            com.rawr.camera.integration.GripEvents.router = null
            com.rawr.camera.integration.GripEvents.leverRouter = null
        }
    }
    LaunchedEffect(Unit) { com.rawr.camera.integration.GripEvents.dialSteps.collect { gripDialNow(it) } }

    BoxWithConstraints(modifier) {
        val s = ((maxHeight - cutoutTop) / X14uGeometry.reference).coerceIn(.8f, 1.25f)
        val top = cutoutTop + maxOf(CaptureDimens.TopBarHeight + 4.dp, 65.dp * s)
        val frameWidth = minOf(maxWidth - 16.dp, 379.dp * s, (maxHeight * .6f) * .75f)
        val frame = DpSize(frameWidth, frameWidth * 4f / 3f)
        val bottom = top + frame.height
        val fullHeight = maxHeight
        val shutterCenter = minOf(bottom + 175.dp * s, fullHeight - 50.dp)
        // Video, like stock: the recording's shape at the photo frame's width. A short one (4:3, 1:1) sits where the
        // photo frame does; a tall one starts right under the cut-out with the top bar over it and runs down to just
        // above the shutter (16:9); taller still (1.85 to 2.39) it goes on under the shutter row, to 50 dp below the
        // shutter's centre, and only then narrows (Nov 18, both styles). The controls sit on it as in Photo.
        // Muted: no meter (an empty box says nothing); the histogram moves up into its place.
        val audioMeterOn = isVideo && LocalCaptureExtras.current.tools.audioMeter && !videoControls.audio.muted
        val classic = isClassicStyle()
        // The readout row (Nov 18, landscape v3): from just under the picture to the slot, so turned values fit.
        val rowHeight = 56.dp * s
        val (videoRect, videoTop) = run {
            val upper = cutoutTop + 2.dp
            val lower = shutterCenter - 50.dp
            var w = frameWidth
            var h = w * videoAspect
            val room = if (h <= lower - upper) lower - upper else minOf(shutterCenter + 50.dp, fullHeight) - upper
            if (h > room) { h = room; w = h / videoAspect }
            DpSize(w, h) to (if (top + h <= lower) top else upper)
        }
        // The readout row and the slot under it (modes, or the open control).
        val rowY = bottom + 2.dp * s
        // Presets open: the strip takes the readout row and the slot (the exposure row and lens row hide, as stock).
        // The film recipe strip takes the same place (photo with film on).
        val filmStripOpen = filmOpen && cardStripAvailable
        // Dec 12: Night's PLAN / Long exposure's EFFECT cards take the same place (closed while a run goes).
        val effectStripOpen = X14uEffectStripState.open && night && !nightRunning
        val presetsShown = (presetsOpen || filmStripOpen || effectStripOpen) && !recordingLock && !panoLocked
        // Pano set (Nov 19): the panorama forming takes the readout row and the slot.
        val panoStripShown = (pano && panoSet.frames > 0) || nightLongRun
        // The preset nameplate goes under the shutter row when there's room (Nov 19), else above the Look button.
        // Dec 26 (user: crowded around the shutter): halfway from the shutter's ring to the home bar, about 21 dp from each
        // (was 58 dp, 10 from the ring).
        val plateCenter = minOf(shutterCenter + 69.dp, fullHeight - 24.dp)
        val plateBelow = plateCenter - 13.dp >= shutterCenter + 40.dp
        // Dec 26 (user): both plates always the same width, the Settings gear between them. As wide as the row allows
        // up to 150 dp, which leaves the gear 12 dp a side; in landscape they are circles.
        val plateModifier = if (orientation == Orientation.Landscape) Modifier
            else Modifier.width(minOf(150.dp, (maxWidth - 60.dp - 50.dp) / 2))
        val slotIdle = !(burst && state.burst.running) && !timedRun.running && !presetsShown &&
            currentKey == null && panel == null
        val slotY = rowY + rowHeight
        val slotHeight = 76.dp * s
        val layoutWidth = maxWidth
        // X14U (Dec 13) recipe editor: the picture at full width (4:3), its middle in the band above the panel.
        val editPicH = maxWidth * 4f / 3f
        val editPanelH = maxOf(minOf(maxHeight * .5f, 470.dp), 400.dp, maxHeight - editPicH).coerceAtMost(maxHeight - 160.dp)
        val editBand = maxHeight - editPanelH
        val editPicY = minOf((editBand - editPicH) / 2, 0.dp)
        // Recording: what can't be used meanwhile (lens row, Look / AE, badge, modes, top bar, the shutter row's side
        // buttons) dims so the picture and the exposure readouts stand out (Nov 18).
        val recordingDim = if (isVideo && videoControls.recording) .3f else 1f
        // Video whose foot runs under the slot (Minimal's tall video): the slot steps in past the bottom corner marks
        // (22 dp) so the A button and the trailing one sit clear of them (Nov 18).
        val videoFoot = videoTop + videoRect.height
        val slotInset = if (isVideo && videoFoot > slotY && videoFoot - 22.dp < slotY + slotHeight)
            maxOf(12.dp, (layoutWidth - videoRect.width) / 2 + 22.dp + 6.dp) else 12.dp
        Box(Modifier.fillMaxSize()) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val classicPlan = if (!classic) null else {
                val picSize = if (isVideo) videoRect else frame
                val picTop = if (isVideo) videoTop else top
                with(density) {
                    val left = ((layoutWidth - picSize.width) / 2).toPx()
                    val picture = androidx.compose.ui.geometry.Rect(left, picTop.toPx(), left + picSize.width.toPx(), (picTop + picSize.height).toPx())
                    val barTop = cutoutTop.toPx()
                    val barBottom = (cutoutTop + CaptureDimens.TopBarHeight).toPx()
                    ClassicBodyPlan(
                        topBar = barTop..barBottom,
                        // Video: the bezel ends where the photo frame's does (leather beside a picture running lower).
                        bezel = barBottom..minOf(picture.bottom + 2.dp.toPx(), (bottom + 2.dp).toPx()),
                        picture = picture,
                        readouts = (rowY + 2.dp).toPx()..(if (presetsShown || panoStripShown) slotY + slotHeight else rowY + rowHeight).toPx(),
                        band = if (slotIdle) slotY.toPx()..(slotY + slotHeight).toPx() else null
                    )
                }
            }
            classicPlan?.let { X14uClassicBody(it, Modifier.fillMaxSize()) }
            CaptureViewfinder(
                state = state,
                dispatch = dispatch,
                preview = preview,
                renderProfiles = renderProfiles.copy(locked = recordingLock),
                onSelectRenderProfile = onSelectRenderProfile,
                modifier = if (filmFull) Modifier.align(Alignment.TopCenter).offset(y = editPicY).size(layoutWidth, editPicH)
                else Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = if (isVideo) videoTop else top)
                    .size(if (isVideo) videoRect else frame),
                slotFrame = frame,
                slotOffsetY = if (isVideo) top - videoTop else 0.dp,
                // Video: below the top bar; photo: just inside the frame. The sound meter sits on the histogram's
                // top edge as the phone is held (Settings → Video can turn it off).
                // Recipe editor: the picture starts above the screen's top edge; the histogram clears the curved corner.
                scopeTopInset = if (filmFull) -editPicY + 44.dp else if (isVideo) top + 4.dp - videoTop else 8.dp,
                // Night (Dec 12, user): the histogram on the right, below the plan line (it covered the line's end).
                // Dec 12 (user: still touching): a badge row is about 22 dp under the 8 dp corner padding.
                // Dec 13 (user): every mode (Burst's BRACKET / TIMED badge too): 8 dp + a 26 dp row per badge row.
                scopeStatusSpace = if (filmFull || statusRows == 0) 0.dp else 8.dp + 26.dp * statusRows,
                scopeHeader = if (!audioMeterOn) null else ({
                    AudioMeter(videoControls.audio, recording = videoControls.recording, compact = true)
                }),
                // Settings > Debug > Power Readout (Dec 22, user): watts, heat, CPU, memory; not in the recipe editor.
                scopeReadout = if (filmFull) null else rememberPowerReadout(),
                forceCompact = isVideo,
                forceTonemapStrip = isVideo,
                filmQuick = filmQuick,
                onFilmEvent = onFilmEvent,
                quick = quick.copy(locked = recordingLock),
                onQuickEvent = onQuickEvent,
                x14uClean = true,
                onViewfinderTap = closeAll,
                gesturesOff = lookEditing,
                // Dec 23 (user): in the look / film editor (or NEW LOOK) the picture takes no gestures: a pinch
                // changed lens (slowly) and a double tap toggled the loupe unseen, open after leaving the editor.
                onViewfinderPinch = if (!zoomOn || lookEditing) null else { factor -> setZoom(zoom * factor) },
                // Night sky (Dec 18, user): double-tap always brings the loupe back (it opens there on its own).
                longExposureHint = !night,
                // Dec 19 (user): a tap in AF-L unlocks (focuses as in AF); METER on Spot meters where a tap focuses.
                // A long press focuses and locks there, and meters there in A. Night keeps the old gestures (its sky
                // focus is manual).
                onViewfinderFocusTap = if (night || lookEditing) null else focusTap,
                onViewfinderLongPress = if (night || lookEditing || !state.capabilities.tapAfSupported) null else { p ->
                    dispatch(com.rawr.camera.architecture.LockFocusAt(p))
                    val meter = state.exposureControl.mode == ExposureMode.Auto
                    if (meter) dispatch(com.rawr.camera.architecture.ActivateSpotAe(p))
                    lockNotice = if (meter) "AF-L · AE" else "AF-L"
                    lockNoticeAt = System.nanoTime()
                },
                notice = lockNotice,
                spotMeter = spotMeterOn,
                onViewfinderDoubleTap = if ((!loupeSettings.doubleTap && !astroLock) || isVideo || lookEditing) null else { fx, fy ->
                    if (loupeOpen) {
                        loupeOpen = false
                    } else if (astroLock && !astroFocusOk()) {
                        lockNotice = astroFocusBlocked()
                        lockNoticeAt = System.nanoTime()
                    } else {
                        loupeAt = androidx.compose.ui.geometry.Offset(fx, fy)
                        loupeOpen = true
                    }
                },
                onViewfinderSwipe = { direction ->
                    when {
                        filmFull || lookEditing -> Unit
                        direction > 0 -> if (modesOpen) modesOpen = false else openTools(true)
                        toolsOpen -> openTools(false)
                        // X14U (Dec 13): swipe up = the Modes panel.
                        !recordingLock -> { closeAll(); modesOpen = true }
                    }
                }
            )
            // Classic video: the plates the picture runs under turn to smoked glass over it.
            if (isVideo) classicPlan?.let { X14uClassicGlass(it, Modifier.fillMaxSize()) }
            // Video: the corner marks sit on the picture's own corners, all four (the open control steps in from the
            // bottom ones instead: slotInset).
            if (isVideo) FrameBrackets(Modifier.align(Alignment.TopCenter).offset(y = videoTop).size(videoRect))

            // Recipe editor: the picture moved and runs edge to edge (no brackets, scopes or badges over it).
            if (!filmFull) Box(Modifier.align(Alignment.TopCenter).offset(y = top).size(frame)) {
                // Night STAR TRAILS (Dec 17): the build-up so far over the picture, after each frame.
                if (trailsRun) {
                    val live by com.rawr.camera.night.NightRun.trails.collectAsState()
                    live?.takeIf { it.argb != null }?.let {
                        // The screen stays upright in both holds (the controls turn): the picture is the sensor's, turned 90°.
                        X14uTrailsLive(it, portrait = true, Modifier.fillMaxSize())
                    }
                }
                if (!isVideo) FrameBrackets(Modifier.fillMaxSize())
                val tools = LocalCaptureExtras.current.tools
                if (!isVideo && !pano) X14uAspectMask(tools.photoAspect, Modifier.fillMaxSize())
                if (pano) X14uPanoOverlay(
                    set = panoSet,
                    motion = panoMotion,
                    orientation = orientation,
                    onFrame = panoFrame,
                    onFinish = panoDone,
                    modifier = Modifier.fillMaxSize()
                )
                if (tools.level) X14uLevel(Modifier.fillMaxSize())
                // Status badges in one place, clear of the histogram (top right as held; Nov 17 the timed badge sat on it
                // in landscape): portrait top left; landscape the top right as held (the screen's bottom right, above
                // the lens row). A line per mode badge (level lock / stabilise, timed burst), then the locks in force.
                run {
                    val stabBadge = isVideo && tools.stabilize != com.rawr.camera.settings.model.VideoStabilize.Off &&
                        !isFrontLens(state.selectedLensId, state.selectedLensId)
                    val lines = listOfNotNull(
                        // Flash ON (Dec 5, mockup): the shot is one flash frame.
                        if (flashStills && flashMode == com.rawr.camera.flash.FlashMode.On) "⚡ FLASH · 1 frame" else null,
                        if (isVideo && (tools.horizonLock || tools.horizonFollow || stabBadge)) listOfNotNull(
                            if (tools.horizonFollow) "LEVEL FOLLOW" else if (tools.horizonLock) "LEVEL LOCK" else null,
                            if (stabBadge) "STAB" else null
                        ).joinToString(" · ") else null,
                        if (timedRun.running) "TIMED · ${timedRun.shots} / ${if (timedRun.total > 0) "${timedRun.total}" else "∞"}"
                        else if (timedReady) "TIMED ${timedBurstShort(timedSettings)}" else null,
                        // Dec 13: exposure bracketing: the set the shutter takes (shutter span around the meter, ISO fixed).
                        // Dec 13: a frame held on the bracket ruler: what the viewfinder now runs.
                        if (BracketPreviewUi.ev != null) BracketPreviewUi.ev?.let { ev ->
                            "PREVIEW " + com.rawr.camera.burst.BracketSettings.evLabel(Math.round(ev * 3).toInt()) + " EV · " +
                                (state.exposureApplied.shutter?.displayLabel ?: "") + " · ISO " +
                                (state.exposureApplied.iso?.displayLabel?.filter { it.isDigit() } ?: "")
                        }
                        else if (bracketOn) {
                            if (state.burst.running) "BRACKET · ${state.burst.shots} / ${state.burst.limit}"
                            else bracketBadge(bracketSettings,
                                com.rawr.camera.night.NightPlanner.parseShutterLabel(state.exposureApplied.shutter?.displayLabel),
                                state.exposureApplied.iso?.displayLabel?.filter { it.isDigit() }?.toIntOrNull())
                        } else null,
                        // Dec 11: Settings → Hot pixels "Learn from the next photo" is armed.
                        if (com.rawr.camera.night.HotPixelTeach.armed && !isVideo) HOT_PIXEL_TEACH_LINE else null
                    )
                    // Night (Dec 4, user): one line at the top left as held: STEADY first when still, the plan to its
                    // right (the plan alone at the top left otherwise).
                    val nightLine = listOfNotNull(
                        // A tripod run: the viewfinder shows each finished long frame as it comes in.
                        nightRun?.takeIf { nightLongRun }?.let { run ->
                            // STAR TRAILS (Dec 17): the frames in the combine; the live picture says the rest.
                            if (run.shot.plan == com.rawr.camera.night.NightPlan.StarTrails)
                                return@let "frame ${com.rawr.camera.night.NightRun.trails.value?.frames ?: 0}"
                            val done = if (run.acquired) run.shot.frames
                                else (state.longExposure.progressAt(android.os.SystemClock.uptimeMillis()) * run.shot.frames).toInt()
                            "frame ${done.coerceIn(0, run.shot.frames)} of ${run.shot.frames}"
                        },
                        // Night is for a tripod (Dec 4, user): STEADY when still, else a reminder. Dec 19 (user: the
                        // line got cut off): a tripod icon, green when still, orange until then.
                        // Dec 12: daylight Smooth motion is taken in the hand (frames lined up in the stack).
                        if (night && !nightRunning) (if (nightSteady) NIGHT_TRIPOD_STEADY
                            else if (nightShot?.handheld == true) "HOLD STILL" else NIGHT_TRIPOD_NEEDED) else null,
                        nightShot?.takeIf { !nightRunning }?.let { shot ->
                            // Motion (Dec 10): a scene too bright for frames past the viewfinder's 1/5 s says so.
                            // Dec 12 (user: cut off at the screen's edge): the advice goes on a row of its own below.
                            if (shot.tooBright) "${shot.plan.label} · TOO BRIGHT"
                            // Night sky (Dec 19, user's mockup v9): the plan and its ISO; the frame is S in the row.
                            // Dec 23: in daylight the viewfinder is on auto (the advice row below says so).
                            // Dec 23 (user): one short state, no plan name (the plan button says it): the steady
                            // wait, a press that gave up, too bright, else the ISO.
                            else if (shot.plan.family == com.rawr.camera.night.NightFamily.Sky) when {
                                nightWaitLeft != null -> "WAIT ${nightWaitLeft} s"
                                nightGaveUpAt != 0L -> "NOT STEADY"
                                nightDaylight -> "TOO BRIGHT"
                                else -> "ISO ${shot.iso}"
                            }
                            // Dec 12 (user: the time cut off beside TRIPOD NEEDED): the short name (SMOOTH, TRAILS, ASTRO);
                            // the cards carry the full one.
                            else "${shot.plan.short} · ${com.rawr.camera.night.NightPlanner.shotLabel(shot)} · ISO ${shot.iso} · " +
                                // STAR TRAILS until stopped (Dec 17): no end time.
                                (if (shot.plan == com.rawr.camera.night.NightPlan.StarTrails && shot.frames <= 0) "until stop"
                                else com.rawr.camera.night.NightPlanner.durationLabel(shot.totalS))
                        },
                        // Night sky (Dec 19): how long, as an icon when until stopped (∞), else the time.
                        nightShot?.takeIf { !nightRunning && !it.tooBright && it.plan.family == com.rawr.camera.night.NightFamily.Sky }
                            ?.let { shot ->
                                if (shot.plan == com.rawr.camera.night.NightPlan.StarTrails && shot.frames <= 0) NIGHT_UNTIL_STOP
                                else com.rawr.camera.night.NightPlanner.durationLabel(shot.totalS)
                            },
                        // STAR TRAILS' build-up video (Dec 18, user; Dec 19: an icon, tap to turn it on or off before the
                        // start; filled = on).
                        if (night && !nightRunning && nightPlanAsked == com.rawr.camera.night.NightPlan.StarTrails)
                            (if (com.rawr.camera.night.NightSettings.trailsVideo) NIGHT_VIDEO_ON else NIGHT_VIDEO_OFF) else null
                    )
                    // The advice row under the line: the steady wait first, then a give-up, then too bright.
                    // Dec 23 (user: one line, nothing cut off): Astro says its state in the chip alone; the row
                    // below is Long exp.'s too-bright advice.
                    val nightHint = when {
                        !night || nightRunning -> null
                        nightShot?.plan?.family == com.rawr.camera.night.NightFamily.Sky -> null
                        nightShot?.tooBright == true -> "Wait for dusk or use an ND filter"
                        else -> null
                    }
                    val chips = when {
                        isVideo && videoControls.recording && videoLock.active -> videoLock.chips
                        timedRun.running -> timedRun.locks
                        halfHold.on -> halfHold.badges(state.exposureControl.mode)
                        else -> emptyList()
                    }
                    // 3x 50 MP: the viewfinder is the camera's own processing; the look applies to the photo.
                    val cameraPreview = state.companionViewfinder && !isVideo
                    val rowsNow = (if (cameraPreview) 1 else 0) + (if (nightLine.isNotEmpty()) 1 else 0) +
                        (if (nightHint != null) 1 else 0) +
                        maxOf(lines.size, if (chips.isNotEmpty()) 1 else 0)
                    androidx.compose.runtime.SideEffect { if (statusRows != rowsNow) statusRows = rowsNow }
                    if (lines.isNotEmpty() || chips.isNotEmpty() || cameraPreview || nightLine.isNotEmpty()) {
                        Column(
                            (if (orientation == Orientation.Landscape) {
                                // The top left as held (Night Dec 4; everything Dec 9, user: the timed burst row too):
                                // the screen's top right with the phone turned one way, bottom left the other.
                                if (DeviceLandscapeSide.turnDegrees > 0f) Modifier.align(Alignment.TopEnd).padding(8.dp)
                                // Turned the other way the lens row is on the left as held: clear its round button.
                                else Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 64.dp)
                            } else Modifier.align(Alignment.TopStart).padding(8.dp))
                                .uprightLayoutInLandscape(orientation),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (cameraPreview) Text(
                                "Camera preview", fontFamily = X14uFont, fontSize = dpText(11f),
                                color = Color.White.copy(alpha = .85f),
                                modifier = Modifier.background(Color.Black.copy(alpha = .45f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                            if (nightLine.isNotEmpty()) Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                nightLine.forEach { line ->
                                    if (line in NIGHT_ICON_CHIPS) {
                                        NightIconChip(line)
                                        return@forEach
                                    }
                                    Text(
                                        line, fontFamily = CaptureMono, fontSize = dpText(10.5f),
                                        color = when {
                                            line == "HOLD STILL" -> Color(0xFFE08A3C)
                                            line.startsWith("frame ") -> NightRed
                                            else -> CaptureColors.Accent
                                        },
                                        maxLines = 1, softWrap = false,
                                        modifier = Modifier.background(Color.Black.copy(alpha = .5f), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 6.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            if (nightHint != null) Text(
                                nightHint, fontFamily = CaptureMono, fontSize = dpText(10.5f),
                                color = CaptureColors.Accent, maxLines = 1, softWrap = false,
                                modifier = Modifier.background(Color.Black.copy(alpha = .5f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                            // The locks in force sit to the right of the last badge (Dec 9, user: TIMED · n / N, then
                            // AE AF WB, one row), on a line of their own when there is no badge.
                            lines.forEachIndexed { i, line ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val teachContext = LocalContext.current
                                    Text(
                                        line, fontFamily = CaptureMono, fontSize = dpText(10.5f), color = CaptureColors.Accent,
                                        maxLines = 1, softWrap = false,
                                        modifier = Modifier.background(Color.Black.copy(alpha = .5f), RoundedCornerShape(6.dp))
                                            // Dec 11: a tap on the hot pixel badge cancels the teach (settings given back).
                                            .then(if (line == HOT_PIXEL_TEACH_LINE) Modifier
                                                .testTag("capture_hot_pixel_teach_cancel")
                                                .clickable { com.rawr.camera.night.HotPixelTeach.cancel(teachContext.filesDir) }
                                                else Modifier)
                                            .padding(horizontal = 6.dp, vertical = 3.dp)
                                    )
                                    if (i == lines.lastIndex) lockChips(chips)
                                }
                            }
                            if (lines.isEmpty() && chips.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                lockChips(chips)
                            }
                        }
                    }
                }
                // Pano merge progress / result (keeps showing in other modes while it runs).
                LocalCaptureExtras.current.panoStatus?.let { message ->
                    Text(
                        message,
                        fontFamily = X14uFont,
                        fontSize = dpText(11.5f),
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier
                            // Below the capture status (56 dp from the top as held).
                            .align(if (orientation == Orientation.Landscape) Alignment.CenterEnd else Alignment.TopCenter)
                            .padding(if (orientation == Orientation.Landscape) PaddingValues(end = 96.dp) else PaddingValues(top = 96.dp))
                            .uprightLayoutInLandscape(orientation)
                            .background(Color.Black.copy(alpha = .6f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                // Photo / Pro only: in Video the viewfinder runs past this frame (16:9), so the loupe would sit off.
                if (loupeOpen && !isVideo) {
                    val target = state.focus.target
                    X14uFocusLoupe(
                        center = loupeAt ?: androidx.compose.ui.geometry.Offset(target.x, target.y),
                        settings = loupeSettings,
                        preview = preview,
                        distanceLabel = when {
                            // Night sky (Dec 18 mockup): the focus asked, on the lens's own scale, what − / + move.
                            astroLock -> "★ " + nightFocusLabel(nightAskedD)
                            state.focus.mode == FocusMode.Mf -> state.focusDistanceLabel()
                            else -> null
                        },
                        orientation = orientation,
                        onClose = { loupeOpen = false },
                        onMoveCenter = { loupeAt = it },
                        // Astro (Dec 4, user): clear of the status line (top left as held).
                        // Landscape: the bottom left as held (the screen's top left turned one way, bottom right
                        // the other). It moves freely from there.
                        // Portrait (Dec 9, user): the top left, under the status line (TRIPOD NEEDED · plan), clear of it.
                        startCorner = if (!astroLock) 0 else when {
                            orientation != Orientation.Landscape -> 0
                            DeviceLandscapeSide.turnDegrees > 0f -> 0
                            else -> 3
                        },
                        // Dec 23 (user: it covered the advice row): under every status row there is (about 34 dp each).
                        startTopInset = if (astroLock && orientation != Orientation.Landscape) 8.dp + 34.dp * maxOf(1, statusRows) else 0.dp,
                        // Landscape's bottom-right start corner: clear of the round button there (as the status line).
                        startBottomInset = if (astroLock && orientation == Orientation.Landscape) 64.dp else 0.dp,
                        // Night sky (Dec 18): star peaking on the RAW under the box while no run goes.
                        starFocusD = if (astroLock && !nightRunning) nightAskedD else null,
                        // Let go: focus there (AF / AF-L; MF keeps its distance, peaking shows in the loupe). Not
                        // during a pano set, whose focus is locked. Night (Dec 18, user): moving the box only zooms.
                        onMoveEnd = { spot ->
                            if (astroLock) Unit
                            else if (state.focus.mode != FocusMode.Mf && !panoLocked) {
                                dispatch(com.rawr.camera.architecture.FocusAt(com.rawr.camera.model.NormalizedPoint(spot.x, spot.y)))
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                if (isVideo && videoControls.recording) {
                    X14uRecordTimer(
                        video = videoControls,
                        orientation = orientation,
                        onTap = { if (videoControls.diagnostics) showNumbers = !showNumbers },
                        // Top centre as the phone is held (landscape: the frame's right edge).
                        modifier = if (orientation == Orientation.Landscape) Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)
                            else Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                    )
                }
                if (!presetsShown && !(panel == null && filmEditing)) X14uLensRow(
                    state = state,
                    dispatch = dispatch,
                    quick = quick,
                    panel = panel,
                    lookTabs = lookTabs(film, lookEngine, lookColour),
                    lookTab = lookTab,
                    onLookTab = {
                        lookTab = it
                        panelMemory.lookTab = it
                        panelKey = panelMemory.keyFor("look.$it")
                    },
                    aeTab = aeTab,
                    onAeTab = {
                        aeTab = it
                        panelMemory.aeTab = it
                        panelKey = panelMemory.keyFor("exposure.$it")
                    },
                    enabled = !recordingLock && !panoLocked,
                    onTogglePanel = { target ->
                        selected = null
                        presetsOpen = false
                        presetSheet = null
                        filmOpen = false
                        filmSheet = null
                        panel = if (panel == target) null else target
                        panelKey = when (panel) {
                            X14uPanel.Look -> panelMemory.keyFor("look.$lookTab")
                            X14uPanel.Exposure -> panelMemory.keyFor("exposure.$aeTab")
                            null -> null
                        }
                    },
                    zoomLabel = zoomLabel,
                    onZoomRuler = if (zoomOn) ({ panel = null; selected = ZOOM_KEY }) else null,
                    onLensTap = { id ->
                        zoomChain.firstOrNull { it.first == id }?.let { zoom = it.second }
                        if (isVideo && state.videoCrop.digitalZoom != 1f) dispatch(SetVideoCrop(state.videoCrop.copy(digitalZoom = 1f)))
                    },
                    buttons = lensSet,
                    mmLabels = LocalCaptureExtras.current.tools.lensButtons.mmLabels,
                    zoomChain = zoomChain,
                    // Digital focal lengths: photo (and Pro) through the zoom, video through the crop; not in Pano.
                    stopsAvailable = !pano && (zoomOn || (isVideo && chainLens != null)),
                    totalZoom = if (zoomOn) zoom else null,
                    onResetPanel = { target ->
                        when (target) {
                            // Exposure: the Rawr AE options (metering, night look, balance, slowest shutter, gain,
                            // speed) back to their defaults; Rawr / Device AE stays as chosen.
                            // Presets (Nov 17): RESET goes back to P0, the baseline. Exposure: P0's Rawr AE options.
                            // Dec 22: DETAIL resets sharpening and denoise to their defaults.
                            X14uPanel.Exposure -> if (aeTab == "DETAIL") editSettings { v ->
                                if (isVideo) v.copy(videoDenoiseEnabled = false)
                                else v.copy(photoCaptureSharpeningEnabled = true,
                                    photoCaptureSharpeningLevel = com.rawr.camera.settings.model.CaptureSharpeningLevel.Low,
                                    photoCaptureSharpeningFineDetail = false,
                                    photoDenoise = v.photoDenoise.withMaster(false))
                            } else presetActions.resetToBaseline(
                                setOf(com.rawr.camera.settings.model.PresetGroup.Exposure))
                            // Look: P0's profile, tone (or AgX), highlights and tone mapping; a film recipe's own values
                            // go back to the recipe (film on / off and the chosen recipe stay).
                            X14uPanel.Look -> {
                                presetActions.resetToBaseline(setOf(com.rawr.camera.settings.model.PresetGroup.Look))
                                filmQuick?.takeIf { film && it.modified }?.let { q ->
                                    q.selectedPresetId?.let { onFilmEvent(CaptureFilmEvent.SelectPreset(it)) }
                                }
                            }
                        }
                    },
                    onStop = { stop ->
                        if (isVideo) {
                            dispatch(SetVideoCrop(state.videoCrop.copy(digitalZoom = stop.crop)))
                            if (stop.lens != state.selectedLensId) dispatch(SelectLens(stop.lens))
                        } else {
                            setZoom(stop.zoom)
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().alpha(recordingDim)
                        .padding(bottom = (31.dp * s - 18.dp).coerceAtLeast(4.dp), start = 7.dp, end = 7.dp)
                )
                // Preset badge just above the Look button: text only, grey P0, accent P1…, "*" once changed (only
                // where there's no room for the nameplate under the shutter row).
                if (activePreset != null && !plateBelow) {
                    X14uPresetBadge(
                        label = activePreset.label + if (presetChanged) "*" else "",
                        accent = !activePreset.isBaseline,
                        enabled = !recordingLock && !panoLocked,
                        orientation = orientation,
                        onTap = {
                            val open = !presetsOpen
                            closeAll()
                            presetsOpen = open
                        },
                        modifier = Modifier.align(Alignment.BottomStart)
                            .alpha(recordingDim)
                            // With the strip open the lens row hides and the badge takes the Look button's place.
                            .padding(start = 7.dp, bottom = (31.dp * s - 18.dp).coerceAtLeast(4.dp) +
                                if (presetsShown) 12.dp else 42.dp)
                    )
                }
            }
            if (!filmFull) CaptureTopBar(
                state, dispatch, onOpenSettings, videoLocked = recordingLock, showLog = false,
                // Night run: the top bar goes (mockup v2).
                modifier = Modifier.padding(top = cutoutTop).alpha(if (nightLongRun) 0f else recordingDim),
                transparent = isVideo,
                // A tall video shape (2.39, XPan) starts under the bar: its top corner marks would sit on the crop chip
                // and DCG, so the bar's items step in past them (22 dp marks + a little), as the slot does at the foot.
                sideInset = if (isVideo && videoTop < cutoutTop + CaptureDimens.TopBarHeight)
                    ((layoutWidth - videoRect.width) / 2 + 22.dp + 4.dp).coerceAtLeast(0.dp) else 0.dp,
                toggles = { X14uOptionToggles(quick, lensOptions, isVideo, enabled = !recordingLock, orientation, onQuickEvent, burst || pano || night,
                    jpeg = state.jpegEnabled && !state.capabilities.dngOnly) },
                toggleCount = x14uOptionToggleCount(quick, lensOptions, isVideo, burst || pano || night),
                toolsOpen = toolsOpen,
                onToggleTools = { openTools(!toolsOpen) },
                onVideoCrop = {
                    val open = !cropOpen
                    closeAll()
                    cropOpen = open
                },
                burstFormat = if (burst) burstFormat else null,
                interval = if (burst) TopBarInterval(timedSettings.enabled, timedRun.running) {
                    val open = !timedOpen
                    closeAll()
                    timedOpen = open
                } else null,
                bracket = if (burst) TopBarBracket(bracketSettings.enabled && !timedSettings.enabled, state.burst.running) {
                    // Dec 13 (user's mockup): the icon opens the panel (On / Off is in it), like the timed burst clock.
                    val open = X14uPickerState.key != X14uPickerState.BURST_BRACKET
                    closeAll()
                    if (open) X14uPickerState.key = X14uPickerState.BURST_BRACKET
                } else null,
                onBurstFormat = com.rawr.camera.burst.BurstSettings::cycleFormat,
                togglesFarRight = burst || pano || night,
                flash = topBarFlash
            )
            val buttonTestOn by com.rawr.camera.integration.ButtonTest.enabled.collectAsState()
            if (buttonTestOn) {
                X14uButtonTestOverlay(
                    Modifier.zIndex(30f).align(Alignment.TopCenter).offset(y = top + 6.dp).padding(horizontal = 12.dp).fillMaxWidth()
                )
            }
            if (timedOpen && !isVideo) {
                val landscape = orientation == Orientation.Landscape
                X14uTimedBurstPanel(
                    values = timedSettings,
                    onChange = com.rawr.camera.burst.TimedBurstSettings::update,
                    onClose = { timedOpen = false },
                    wide = landscape,
                    modifier = if (landscape) Modifier.zIndex(30f).align(Alignment.Center).uprightLayoutInLandscape(orientation)
                        .width(minOf(fullHeight - top * 2, 680.dp))
                    else Modifier.zIndex(30f).align(Alignment.TopCenter).offset(y = top + 6.dp).padding(horizontal = 12.dp).fillMaxWidth()
                )
            }
            if (bracketPanelOpen) {
                val landscape = orientation == Orientation.Landscape
                X14uBracketPanel(
                    onClose = { X14uPickerState.key = null },
                    // Dec 13 (Oleg Seknin): a held frame on the ruler shows in the viewfinder.
                    onPreview = { ev -> dispatch(com.rawr.camera.architecture.PreviewBracketFrame(ev)) },
                    wide = landscape,
                    modifier = if (landscape) Modifier.zIndex(30f).align(Alignment.Center).uprightLayoutInLandscape(orientation)
                        .width(minOf(fullHeight - top * 2, 680.dp))
                    else Modifier.zIndex(30f).align(Alignment.TopCenter).offset(y = top + 6.dp).padding(horizontal = 12.dp).fillMaxWidth()
                )
            }
            if (cropOpen && isVideo) {
                // Landscape: the whole panel turns, centred on the screen.
                val landscape = orientation == Orientation.Landscape
                X14uVideoCropPanel(
                    crop = state.videoCrop,
                    onChange = { dispatch(SetVideoCrop(it)) },
                    onClose = { cropOpen = false },
                    wide = landscape,
                    // Over everything else on the screen (value row, lens pill, mode names).
                    modifier = if (landscape) Modifier.zIndex(30f).align(Alignment.Center).uprightLayoutInLandscape(orientation)
                        .width(minOf(fullHeight - top * 2, 560.dp))
                    else Modifier.zIndex(30f).align(Alignment.TopCenter).offset(y = top + 6.dp).padding(horizontal = 12.dp).fillMaxWidth()
                )
            }
            presetSheet?.let { sheet ->
                // Like the video crop panel: landscape turns the whole sheet, centred on the screen.
                val sheetModifier = if (orientation == Orientation.Landscape) Modifier.zIndex(30f).align(Alignment.Center)
                    .uprightLayoutInLandscape(orientation).width(minOf(fullHeight - top * 2, 560.dp))
                else Modifier.zIndex(30f).align(Alignment.TopCenter).offset(y = top + 6.dp).padding(horizontal = 12.dp).fillMaxWidth()
                if (sheet == PRESET_SAVE) {
                    X14uPresetSaveSheet(
                        label = "P${presetsUi.items.size}",
                        current = presetCameraNow(),
                        summary = presetsUi.current,
                        onSave = { name, groups ->
                            presetActions.save(name, groups, presetCameraNow())
                            presetSheet = null
                        },
                        onClose = { presetSheet = null },
                        modifier = sheetModifier
                    )
                } else {
                    val item = presetsUi.items.firstOrNull { it.id == sheet }
                    if (item == null) presetSheet = null
                    else X14uPresetDetailsSheet(
                        item = item,
                        active = item.id == presetsUi.activeId,
                        full = presetsUi.full,
                        onUpdate = {
                            presetActions.update(item.id, presetCameraNow())
                            presetSheet = null
                        },
                        onRename = { presetActions.rename(item.id, it) },
                        onRemoveGroup = { presetActions.removeGroup(item.id, it) },
                        onDuplicate = { presetActions.duplicate(item.id) },
                        onDelete = {
                            presetActions.delete(item.id)
                            presetSheet = null
                        },
                        onRestoreDefaults = { presetActions.restoreBaseline() },
                        onClose = { presetSheet = null },
                        modifier = sheetModifier
                    )
                }
            }
            // X14U (Dec 13): a recipe's details open in the strip itself (the card widens); only the save sheet is a sheet.
            val beginFilmEdit: (FilmRecipeItem) -> Unit = { item ->
                filmSheet = null
                // With film off, Edit turns film on with this recipe first (Cancel turns it off again).
                filmEditTurnedOn = !state.filmSimEnabled
                if (!state.filmSimEnabled) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
                if (item.user) {
                    if (filmEditTurnedOn) filmRecipeActions.apply(item.id)
                    filmRecipeActions.beginEdit(item.id)
                    filmEdit = item.id
                } else {
                    // A built-in recipe: "Edit copy" starts a new recipe from it (✓ names and saves the copy).
                    filmRecipeActions.apply(item.id)
                    filmRecipeActions.beginEdit(null)
                    filmEdit = FILM_NEW
                }
                filmOpen = false
                selected = null
            }
            val cancelFilmEdit: () -> Unit = {
                val lookEdit = filmEdit == FILM_LOOK
                filmRecipeActions.cancelEdit()
                // NEW LOOK: the look before it comes back.
                newLookFrom?.let { onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(it)) }
                newLookFrom = null
                filmEdit = null
                if (filmEditTurnedOn && state.filmSimEnabled) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
                filmEditTurnedOn = false
                selected = null
                filmOpen = !lookEdit
            }
            // Rextone step 3: the film look in use in the editor (long press on the look pill).
            val beginLookFilmEdit: () -> Unit = {
                filmSheet = null
                filmEditTurnedOn = false
                filmRecipeActions.beginEdit(null)
                filmEdit = FILM_LOOK
                filmOpen = false
                presetsOpen = false
                panel = null
                selected = null
            }
            val activeLook = renderProfiles.looks.firstOrNull { it.id == renderProfiles.activeLookId }
            // X14U Rextone step 4: the tone look in use in the tone editor.
            val beginToneEdit: () -> Unit = {
                renderProfiles.look?.let { now ->
                    closeAll()
                    filmEdit = null
                    toneBefore = now
                }
            }
            // The look pill's long press and the strip's Edit: the film editor for a film look, the tone editor otherwise.
            val beginLookEdit: () -> Unit = {
                if (!renderProfiles.locked) {
                    if (renderProfiles.look?.filmOn == true) beginLookFilmEdit() else beginToneEdit()
                }
            }
            // X14U (Dec 22, user): with Rextone, EV is not on TONE; render exposure lives on the exposure row in full
            // manual only, so elsewhere it is held at 0 (no hidden offset).
            val evIsRender = com.rawr.camera.architecture.CaptureTransitions.evAdjustsRenderExposure(state)
            LaunchedEffect(lookEngine, evIsRender, state.renderExposureTenths) {
                if (lookEngine && !evIsRender && state.renderExposureTenths != 0) dispatch(SetRenderExposureTenths(0))
            }
            LaunchedEffect(toneEditAt) {
                toneEditAt?.let { at ->
                    toneEditAt = null
                    toneStartSection = at
                    panel = null
                    if (!renderProfiles.locked) beginToneEdit()
                }
            }
            LaunchedEffect(pendingLookEdit, renderProfiles.activeLookId) {
                if (pendingLookEdit != null && pendingLookEdit == renderProfiles.activeLookId) {
                    pendingLookEdit = null
                    beginLookEdit()
                }
            }
            val endToneEdit: () -> Unit = {
                toneStartSection = null
                toneBefore = null
                filmSheet = null
                filmOpen = true
            }
            val cancelToneEdit: () -> Unit = {
                toneBefore?.let { onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(it)) }
                newLookFrom = null
                endToneEdit()
            }
            val saveToneEdit: () -> Unit = {
                // A built-in look, or a new one (NEW LOOK), is saved as a new look (the sheet names it).
                if (renderProfiles.lookBuiltIn || newLookFrom != null) filmSheet = LOOK_SAVE
                else {
                    onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.SaveLook)
                    endToneEdit()
                }
            }
            val editingRecipe = filmRecipes.items.firstOrNull { it.id == filmEdit }
            val saveFilmEdit: () -> Unit = {
                if (filmEdit == FILM_LOOK) {
                    // Into the look (a built-in look, or a new one, asks for a name and becomes a look of its own).
                    if (renderProfiles.lookBuiltIn || newLookFrom != null) filmSheet = FILM_SAVE
                    else {
                        onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.SaveLook)
                        filmRecipeActions.finishEdit()
                        filmEdit = null
                        selected = null
                    }
                } else if (editingRecipe != null) {
                    filmRecipeActions.update(editingRecipe.id)
                    filmRecipeActions.finishEdit()
                    filmEdit = null
                    filmEditTurnedOn = false
                    selected = null
                    filmOpen = true
                } else filmSheet = FILM_SAVE
            }
            androidx.activity.compose.BackHandler(enabled = modesOpen && !filmFull) { modesOpen = false }
            if (modesOpen && !filmFull) {
                val extras = LocalCaptureExtras.current
                X14uModesPanel(
                    current = currentX14uMode(state, extras.proUi, extras.pano, extras.burst, extras.night),
                    enabled = !recordingLock,
                    orientation = orientation,
                    onSelect = { mode ->
                        selectX14uMode(mode, state, dispatch, extras)
                        modesOpen = false
                    },
                    onClose = { modesOpen = false },
                    onHelp = {
                        modesOpen = false
                        hostView.context.startActivity(com.rawr.camera.settings.SettingsActivity.openHelpIntent(hostView.context))
                    },
                    modifier = Modifier.zIndex(45f).align(Alignment.BottomCenter).fillMaxWidth()
                )
            }
            val cancelNewLook: () -> Unit = {
                newLookFrom?.let { onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(it)) }
                newLookFrom = null
                newLookOpen = false
                filmOpen = true
            }
            androidx.activity.compose.BackHandler(enabled = filmFull) {
                if (filmSheet == FILM_SAVE || filmSheet == LOOK_SAVE) filmSheet = null
                else if (newLooking) cancelNewLook()
                else if (toneEditing) cancelToneEdit() else cancelFilmEdit()
            }
            // REF (Rextone): with the look engine on, either editor can show a reference DNG with the look in place of
            // the live picture (the band above the panel); its histogram then feeds the curves.
            val refSettings = LocalCaptureExtras.current.lookRefSettings
            val onLookReferences = LocalCaptureExtras.current.onLookReferences
            var refHistogram by remember { mutableStateOf<LookHistogram?>(null) }
            val refAvailable = filmFull && lookEngine && refSettings != null
            if (refAvailable && lookRefOn) {
                val stage = rememberLookRefStage(refSettings, onLookReferences)
                // The live camera rests while the reference shows (user, Dec 22: save power).
                val refShown = LocalCaptureExtras.current.onLookRefShown
                androidx.compose.runtime.DisposableEffect(Unit) {
                    refShown(true)
                    onDispose { refShown(false) }
                }
                val h = lookRefHistogram(stage)
                LaunchedEffect(h) { refHistogram = h }
                androidx.activity.compose.BackHandler(enabled = lookRefSheet) { lookRefSheet = false }
                // The reference fills the band above the panel; the live picture's part above this box (it starts
                // -editPicY higher, partly off the screen) is covered black, so none of it shows (user, Dec 22).
                val refTop = minOf(editPicY, 0.dp)
                if (refTop < 0.dp) Box(Modifier.zIndex(30f).align(Alignment.TopCenter).offset(y = refTop).fillMaxWidth()
                    .height(-refTop).background(Color.Black))
                X14uLookReferencePicture(stage, refSettings, lookRefSheet, { lookRefSheet = it },
                    Modifier.zIndex(30f).align(Alignment.TopCenter).fillMaxWidth().height(editBand))
            } else if (refHistogram != null) {
                LaunchedEffect(Unit) { refHistogram = null; lookRefSheet = false }
            }
            if (refAvailable) X14uLookRefSwitch(lookRefOn, { lookRefOn = it; lookRefSheet = false },
                Modifier.zIndex(31f).align(Alignment.TopStart).padding(start = 10.dp, top = 10.dp))
            if (newLooking) {
                val luts = renderProfiles.lookLuts
                val mappers = com.rawr.camera.settings.model.LookTonemap.entries.filter {
                    it != com.rawr.camera.settings.model.LookTonemap.TechnicalLut || luts.isNotEmpty()
                }
                val shown = lookCards.visible.map { it.id }.toSet()
                val items = renderProfiles.looks.filter { it.id in shown || it.id == renderProfiles.activeLookId }
                val saved = renderProfiles.looks.mapNotNull { i -> i.look?.let { i.id to it } }.toMap() +
                    listOfNotNull(renderProfiles.activeLookId?.let { id -> newLookFrom?.let { id to it } })
                val pick: (NewLookStart) -> Unit = { start ->
                    newLookPick = start
                    start.look(saved, luts.firstOrNull()?.first)?.let {
                        onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(it))
                    }
                }
                X14uNewLookPanel(
                    film = newLookFilm,
                    toneNumber = "L${renderProfiles.looks.count { !it.film } + 1}",
                    filmNumber = "F${renderProfiles.looks.count { it.film } + 1}",
                    filmAvailable = items.any { it.film },
                    mappers = mappers,
                    toneLooks = items.filter { !it.film },
                    filmLooks = items.filter { it.film },
                    activeId = renderProfiles.activeLookId,
                    picked = newLookPick,
                    orientation = orientation,
                    onKind = { f ->
                        if (f != newLookFilm) {
                            newLookFilm = f
                            // The kind's first choice: the look in use if it is of that kind, else its first look
                            // (a film look) or RAWR NTRL (a tone look).
                            val active = items.firstOrNull { it.id == renderProfiles.activeLookId && it.film == f }
                            val start = active?.let { NewLookStart.Copy(it.id) }
                                ?: if (f) items.firstOrNull { it.film }?.let { NewLookStart.Copy(it.id) }
                                else NewLookStart.Mapper(com.rawr.camera.settings.model.LookTonemap.Ntrl)
                            start?.let(pick)
                        }
                    },
                    onPick = pick,
                    onCancel = cancelNewLook,
                    onEdit = {
                        newLookOpen = false
                        if (renderProfiles.look?.filmOn == true) beginLookFilmEdit()
                        else {
                            beginToneEdit()
                            // ✕ in the editor puts back the look before NEW LOOK.
                            toneBefore = newLookFrom ?: toneBefore
                        }
                    },
                    modifier = Modifier.zIndex(40f).align(Alignment.BottomCenter).fillMaxWidth().height(editPanelH)
                )
            } else if (toneEditing) {
                val toneLook = renderProfiles.look
                // Hold to compare: the look as it was while held, then the edited one again.
                var toneHeld by remember { mutableStateOf<com.rawr.camera.settings.model.LookSettings?>(null) }
                // The live histograms behind the curves, measured while the editor is open.
                val histogramSwitch = LocalCaptureExtras.current.onLookHistogram
                androidx.compose.runtime.DisposableEffect(Unit) {
                    histogramSwitch(true)
                    onDispose { histogramSwitch(false) }
                }
                X14uToneEditorPanel(
                    look = toneHeld ?: toneLook,
                    luts = renderProfiles.lookLuts.map { ToneLut(it.first, it.second) },
                    label = if (newLookFrom != null) "L${renderProfiles.looks.count { !it.film } + 1}" else activeLook?.number ?: "L",
                    title = if (newLookFrom != null) "New look" else activeLook?.name ?: "Look",
                    modified = renderProfiles.lookModified || newLookFrom != null,
                    orientation = orientation,
                    startSection = toneStartSection,
                    histogram = if (lookRefOn && refAvailable) refHistogram else LocalCaptureExtras.current.lookHistogram,
                    onChange = { if (toneHeld == null) onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(it)) },
                    onCancel = cancelToneEdit,
                    onSave = saveToneEdit,
                    onCompare = { held ->
                        val before = toneBefore
                        if (held && before != null) {
                            toneHeld = toneLook
                            onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(before))
                        } else toneHeld?.let {
                            toneHeld = null
                            onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(it))
                        }
                    },
                    modifier = Modifier.zIndex(40f).align(Alignment.BottomCenter).fillMaxWidth().height(editPanelH)
                )
            } else if (filmEditing) {
                X14uFilmEditorPanel(
                    q = filmQuick,
                    actions = filmActions(onFilmEvent),
                    label = if (filmEdit == FILM_LOOK && newLookFrom != null) "F${renderProfiles.looks.count { it.film } + 1}"
                        else if (filmEdit == FILM_LOOK) activeLook?.number ?: "F" else editingRecipe?.label ?: "F${filmRecipes.items.size + 1}",
                    title = if (filmEdit == FILM_LOOK && newLookFrom != null) "New look"
                        else if (filmEdit == FILM_LOOK) activeLook?.name ?: "Look" else editingRecipe?.name ?: "New recipe",
                    orientation = orientation,
                    onCancel = cancelFilmEdit,
                    onSave = saveFilmEdit,
                    onCompare = filmRecipeActions::peekBefore,
                    // Rextone: a film look also has its Local tone and Dehaze (they run before the film).
                    spatial = renderProfiles.look?.takeIf { filmEdit == FILM_LOOK && lookEngine }?.let { look ->
                        @Composable {
                            ToneSpatialRows(look) {
                                onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(it))
                            }
                        }
                    },
                    spatialChanged = renderProfiles.look?.spatialChanged() == true,
                    modifier = Modifier.zIndex(40f).align(Alignment.BottomCenter).fillMaxWidth().height(editPanelH)
                )
            }
            if (filmSheet == FILM_SAVE || filmSheet == LOOK_SAVE) {
                val sheetModifier = if (orientation == Orientation.Landscape) Modifier.zIndex(50f).align(Alignment.Center)
                    .uprightLayoutInLandscape(orientation).width(minOf(fullHeight - top * 2, 560.dp))
                else Modifier.zIndex(50f).align(Alignment.TopCenter).offset(y = top + 6.dp).padding(horizontal = 12.dp).fillMaxWidth()
                X14uFilmRecipeSaveSheet(
                    // A look is saved as a look, not a recipe (user, Dec 22).
                    title = when {
                        filmSheet == LOOK_SAVE -> if (renderProfiles.look?.filmOn == true) "SAVE FILM LOOK" else "SAVE LOOK"
                        filmEdit == FILM_LOOK -> "SAVE FILM LOOK"
                        else -> "SAVE FILM RECIPE"
                    },
                    label = when {
                        filmSheet == LOOK_SAVE -> if (renderProfiles.look?.filmOn == true) "F${renderProfiles.looks.count { it.film } + 1}"
                            else "L${renderProfiles.looks.count { !it.film } + 1}"
                        filmEdit == FILM_LOOK -> "F${renderProfiles.looks.count { it.film } + 1}"
                        else -> "F${filmRecipes.items.size + 1}"
                    },
                    onSave = { name ->
                        newLookFrom = null
                        if (filmSheet == LOOK_SAVE) {
                            // The strip's + or the tone editor's ✓ on a built-in look: the look in use, saved as a new one.
                            onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.SaveLookAsNew(name))
                            filmSheet = null
                            if (toneEditing) endToneEdit()
                            return@X14uFilmRecipeSaveSheet
                        }
                        if (filmEdit == FILM_LOOK) {
                            onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.SaveLookAsNew(name))
                            filmRecipeActions.finishEdit()
                            filmEdit = null
                            selected = null
                            filmSheet = null
                            return@X14uFilmRecipeSaveSheet
                        }
                        filmRecipeActions.save(name)
                        filmSheet = null
                        if (filmEdit != null) {
                            filmRecipeActions.finishEdit()
                            filmEdit = null
                            filmEditTurnedOn = false
                            selected = null
                            filmOpen = true
                        }
                    },
                    onClose = { filmSheet = null },
                    modifier = sheetModifier
                )
            }
            val onCellTap: (String) -> Unit = { key ->
                presetsOpen = false
                presetSheet = null
                filmOpen = false
                filmSheet = null
                if (panoLocked) Unit
                // Astro (Dec 23, user): star focus only in the dark on a steady phone; the tap says why not.
                else if (panel == null && key == "af" && astroLock && selected != "af" && !loupeOpen && !astroFocusOk()) {
                    lockNotice = astroFocusBlocked()
                    lockNoticeAt = System.nanoTime()
                }
                else if (panel == null) selected = if (selected == key) null else key
                else {
                    panelKey = key
                    panelMemory.remember(if (panel == X14uPanel.Look) "look.$lookTab" else "exposure.$aeTab", key)
                }
            }
            // Classic video: the readouts dim while recording, so the picture stands out (the shutter row stays bright).
            val rowModifier = Modifier.fillMaxWidth().offset(y = rowY).height(rowHeight)
            if (presetsShown && effectStripOpen) {
                Box(Modifier.fillMaxWidth().offset(y = rowY).height(slotY + slotHeight - rowY)) {
                    val planNow by com.rawr.camera.night.NightSettings.plan.collectAsState()
                    val family = com.rawr.camera.night.NightSettings.familyNow
                    val plans = com.rawr.camera.night.NightPlan.of(family)
                    X14uEffectStrip(
                        title = if (family == com.rawr.camera.night.NightFamily.Motion) "Long exposure effects" else "Astro plans",
                        effects = plans.map { it.effect() },
                        selected = planNow.effect(),
                        enabled = true,
                        chipFor = { e ->
                            if (e != FrameEffect.StarTrails) null
                            else Triple("video", com.rawr.camera.night.NightSettings.trailsVideo) {
                                com.rawr.camera.night.NightSettings.chooseTrailsVideo(!com.rawr.camera.night.NightSettings.trailsVideo)
                            }
                        }
                    ) { picked ->
                        plans.firstOrNull { it.effect() == picked }?.let(com.rawr.camera.night.NightSettings::selectPlan)
                        X14uEffectStripState.open = false
                    }
                }
            }
            if (presetsShown && filmStripOpen && lookEngine) {
                // X14U Rextone (Dec 22, user): the looks as cards in the film strip's place, with its show / hide, so the
                // shutter stays and the two strips work alike. Tone looks have a plain ribbon and a curve at the foot.
                Box(Modifier.fillMaxWidth().offset(y = rowY).height(slotY + slotHeight - rowY)) {
                    X14uFilmRecipeStrip(
                        recipes = if (filmHideMode) lookCards else lookCards.copy(items = lookCards.visible),
                        hiddenCount = lookCards.items.count { it.id in lookCards.hidden },
                        hideMode = filmHideMode,
                        onHideMode = { filmHideMode = it },
                        onToggleHidden = { lookCardActions.setHidden(it.id, it.id !in lookCards.hidden) },
                        onHide = { lookCardActions.setHidden(it.id, true); filmSheet = null },
                        enabled = !renderProfiles.locked,
                        onApply = { lookCardActions.apply(it.id) },
                        onDetails = { filmSheet = if (filmSheet == it.id) null else it.id },
                        details = filmSheet?.takeIf { it != FILM_SAVE && it != LOOK_SAVE },
                        onCloseDetails = { filmSheet = null },
                        onEdit = { item ->
                            filmSheet = null
                            if (item.id == renderProfiles.activeLookId) beginLookEdit()
                            else {
                                pendingLookEdit = item.id
                                lookCardActions.apply(item.id)
                            }
                        },
                        onRename = { item, name -> lookCardActions.rename(item.id, name) },
                        onDuplicate = { item -> lookCardActions.duplicate(item.id); filmSheet = null },
                        onDelete = { item -> lookCardActions.delete(item.id); filmSheet = null },
                        // + (Dec 22, user): NEW LOOK, a tone or film look from a tone mapper or a copy of a look.
                        onSaveNew = {
                            renderProfiles.look?.let { now ->
                                filmSheet = null
                                newLookFrom = now
                                newLookFilm = now.filmOn
                                newLookPick = renderProfiles.activeLookId?.let { NewLookStart.Copy(it) }
                                newLookOpen = true
                                filmOpen = false
                                panel = null
                                selected = null
                            }
                        },
                        onUpdate = { lookCards.activeId?.let(lookCardActions::update) },
                        onRevert = { lookCardActions.revert() },
                        onMove = { from, to ->
                            val shown = if (filmHideMode) lookCards.items else lookCards.visible
                            val all = lookCards.items.map { it.id }
                            val a = shown.getOrNull(from)?.let { all.indexOf(it.id) } ?: -1
                            val b = shown.getOrNull(to)?.let { all.indexOf(it.id) } ?: -1
                            if (a >= 0 && b >= 0) lookCardActions.move(a, b)
                        },
                        filmOn = true,
                        onOff = null,
                        title = "Looks"
                    )
                }
            } else if (presetsShown && filmStripOpen) {
                Box(Modifier.fillMaxWidth().offset(y = rowY).height(slotY + slotHeight - rowY)) {
                    X14uFilmRecipeStrip(
                        // X14U (Dec 21, user): hidden recipes stay out of the strip except in the show / hide mode.
                        recipes = if (filmHideMode) filmRecipes else filmRecipes.copy(items = filmRecipes.visible),
                        hiddenCount = filmRecipes.items.count { it.id in filmRecipes.hidden },
                        hideMode = filmHideMode,
                        onHideMode = { filmHideMode = it },
                        onToggleHidden = { filmRecipeActions.setHidden(it.id, it.id !in filmRecipes.hidden) },
                        onHide = { filmRecipeActions.setHidden(it.id, true); filmSheet = null },
                        enabled = true,
                        onApply = {
                            if (!state.filmSimEnabled) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
                            filmRecipeActions.apply(it.id)
                        },
                        onDetails = { filmSheet = if (filmSheet == it.id) null else it.id },
                        details = filmSheet?.takeIf { it != FILM_SAVE },
                        onCloseDetails = { filmSheet = null },
                        onEdit = beginFilmEdit,
                        onRename = { item, name -> filmRecipeActions.rename(item.id, name) },
                        onDuplicate = { item -> filmRecipeActions.duplicate(item.id); filmSheet = null },
                        onDelete = { item -> filmRecipeActions.delete(item.id); filmSheet = null },
                        onSaveNew = {
                            // + opens the recipe editor from the live film settings (Save names it).
                            // X14U (Dec 12): with film off, + turns film on (last recipe) and opens the editor at once;
                            // before, the press waited (editor hidden while film is off) and the next recipe tap opened it.
                            filmEditTurnedOn = !state.filmSimEnabled
                            if (!state.filmSimEnabled) dispatch(com.rawr.camera.architecture.ToggleFilmSim)
                            filmRecipeActions.beginEdit(null)
                            filmOpen = false
                            selected = null
                            filmEdit = FILM_NEW
                        },
                        onUpdate = { filmRecipes.activeId?.let(filmRecipeActions::update) },
                        onRevert = { filmRecipeActions.revert() },
                        // Strip positions are in the list shown; the move is made in the full list.
                        onMove = { from, to ->
                            val shown = if (filmHideMode) filmRecipes.items else filmRecipes.visible
                            val all = filmRecipes.items.map { it.id }
                            val a = shown.getOrNull(from)?.let { all.indexOf(it.id) } ?: -1
                            val b = shown.getOrNull(to)?.let { all.indexOf(it.id) } ?: -1
                            if (a >= 0 && b >= 0) filmRecipeActions.move(a, b)
                        },
                        filmOn = state.filmSimEnabled,
                        // X14U (Dec 2): OFF turns film off; tapped while off, film comes back on with the last recipe
                        // (as a double tap on the FILM plate).
                        onOff = { dispatch(com.rawr.camera.architecture.ToggleFilmSim) }
                    )
                }
            } else if (presetsShown) {
                // The effect cards (drawn above) also take the readout row: nothing else here (Dec 12, user).
                if (!effectStripOpen) Box(Modifier.fillMaxWidth().offset(y = rowY).height(slotY + slotHeight - rowY)) {
                    X14uPresetStrip(
                        presets = presetsUi,
                        changed = presetChanged,
                        enabled = true,
                        onApply = applyPreset,
                        onDetails = { presetSheet = it.id },
                        onSaveNew = { presetSheet = PRESET_SAVE },
                        onUpdate = { activePreset?.let { presetActions.update(it.id, presetCameraNow()) } },
                        onRevert = { activePreset?.let(applyPreset) },
                        onMove = presetActions::move
                    )
                }
            } else if (panel == null && filmEditing) {
                X14uCellRow(cells = cells, selectedKey = currentKey, orientation = orientation, modifier = rowModifier,
                    upright = true, onTap = { selected = it })
            } else if (panoStripShown) {
                // Pano set: the panorama forming takes the readout row and the modes (both locked meanwhile).
                val stripModifier = Modifier.fillMaxWidth().offset(y = rowY).height(slotY + slotHeight - rowY)
                val run = nightRun
                if (nightLongRun && run != null) X14uNightStrip(run, state.longExposure, orientation, stripModifier)
                else X14uPanoStrip(panoSet, orientation, stripModifier)
            } else if (panel == null && simplePhoto) {
                // Shutter and ISO the camera picks (both in A, ISO in S, shutter in I) show dim in their places; tapping
                // one switches to S or I with its editor open.
                val live = exposureCells(state, quick, lensOptions, fiftyMp)
                    .filter { (it.key == "ss" || it.key == "iso") && cells.none { c -> c.key == it.key } }
                X14uPhotoRow(cells, live, currentKey, state, dispatch, enabled = !recordingLock && !panoLocked, modifier = rowModifier,
                    onTap = onCellTap) { key ->
                    val mode = if (key == "ss") ExposureMode.ShutterPriority else ExposureMode.IsoPriority
                    if (mode in state.capabilities.supportedExposureModes) {
                        dispatch(SetExposureMode(mode))
                        selected = key
                    }
                }
            } else {
                X14uCellRow(cells = cells, selectedKey = currentKey, orientation = orientation, modifier = rowModifier,
                    upright = panel == null, onTap = onCellTap)
            }
            Box(
                Modifier.fillMaxWidth().offset(y = slotY).height(slotHeight).padding(horizontal = slotInset),
                contentAlignment = Alignment.Center
            ) {
                val key = currentKey
                val picker = pickerEditor()
                if (burst && state.burst.running) {
                    // Burst: the count and speed above the finger (the shutter is under it).
                    X14uBurstCounter(state.burst, orientation, bracket = bracketOn)
                } else if (timedRun.running) {
                    X14uTimedCounter(timedRun, timedNow, orientation)
                } else if (panoStripShown) {
                    Unit
                } else if (picker != null) {
                    X14uEditorView(picker, orientation)
                } else if (key != null && !presetsShown) {
                    X14uEditorView(editorFor(key), orientation)
                } else if (panel == null && !presetsShown) {
                    // The diagnostics line (tap on the timer) stays bright while the mode names dim.
                    Box(Modifier.fillMaxSize().alpha(if (videoControls.diagnostics && showNumbers) 1f else recordingDim),
                        contentAlignment = Alignment.Center) {
                        X14uIdleControlArea(state, dispatch, videoControls, showNumbers, enabled = !recordingLock && !panoLocked)
                    }
                }
            }
            X14uShutterRow(
                state, dispatch, quick, latestImageUri, onOpenLatestImage, onOpenRenderer, onOpenFilmSimSettings,
                onOpenMultiframeSettings, onOpenLensSettings, onQuickEvent, videoControls, onToggleVideoRecording,
                enabled = !recordingLock,
                modifier = Modifier.fillMaxWidth().offset(y = shutterCenter - 46.dp).height(92.dp),
                pano = if (!pano) null else PanoShutter(panoShoot, if (panoSet.frames > 0) panoUndo else null, panoLocked),
                burst = burst,
                burstPreFill = burstPreFill,
                burstTimed = burstTimed,
                bracket = bracketOn,
                night = night,
                onNightPress = onNightPress,
                nightRunning = nightLongRun,
                pressSnapshot = if (isVideo || burst || pano || night || timedRun.running) null else preview.snapshot,
                timed = if (!night && (timedReady || timedRun.running)) TimedShutter(timedPress, timedRun.running) else null,
                videoHold = if (videoLockSettings.enabled) VideoHold(videoLockSettings.holdMs, onVideoHoldLock) {} else null,
                sideAlpha = recordingDim,
                onFrames = {
                    val open = selected != FRAMES_KEY || panel != null
                    closeAll()
                    if (open) selected = FRAMES_KEY
                },
                framesOpen = selected == FRAMES_KEY && panel == null
            )
            if (activePreset != null && plateBelow) {
                Row(
                    // Nov 29: the preset plate under the gallery's left edge, the FILM plate (mirrored) under the frames
                    // button's right edge.
                    Modifier.fillMaxWidth().offset(y = plateCenter - 13.dp).height(26.dp).padding(horizontal = 30.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    X14uPresetPlate(
                        label = activePreset.label,
                        changed = presetChanged,
                        name = activePreset.name,
                        accent = !activePreset.isBaseline,
                        enabled = !recordingLock && !panoLocked,
                        orientation = orientation,
                        onTap = {
                            val open = !presetsOpen
                            closeAll()
                            presetsOpen = open
                        },
                        modifier = plateModifier.alpha(recordingDim)
                    )
                    // FILM plate (Nov 26): the active recipe. Nov 29: the only film control: tap for the strip (OFF
                    // first), double tap film on / off, long press the recipe editor (Dec 21); dim but live with film off.
                    val activeRecipe = filmRecipes.active.takeIf { film }
                    // X14U Rextone (Dec 21 / 22): with the look engine on, the plate is the look in use ("L1 RAWR NTRL",
                    // "F7 Portra", the changed mark while unsaved): tap opens the look strip (as the FILM plate opens the
                    // recipe strip), long press the editor (film editor for a film look, tone editor for a tone look),
                    // double tap the default look (RAWR NTRL).
                    if (lookEngine) X14uPresetPlate(
                        label = activeLook?.number ?: "L",
                        changed = renderProfiles.lookModified,
                        name = activeLook?.name ?: "Look",
                        accent = true,
                        enabled = !recordingLock && !panoLocked,
                        orientation = orientation,
                        onTap = {
                            val open = !filmOpen
                            closeAll()
                            filmOpen = open
                        },
                        modifier = plateModifier.alpha(recordingDim),
                        tag = "x14u_look_badge",
                        description = "Look",
                        mirrored = true,
                        onDoubleTap = {
                            val default = renderProfiles.looks.firstOrNull { it.id == com.rawr.camera.settings.model.BuiltInLooks.NTRL_ID }
                                ?: renderProfiles.looks.firstOrNull()
                            if (default != null && !renderProfiles.locked)
                                onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.SavedLook(default.id))
                        },
                        onLongPress = { beginLookEdit() },
                        dim = false
                    ) else X14uPresetPlate(
                        label = activeRecipe?.label ?: "F",
                        changed = activeRecipe != null && filmRecipes.modified,
                        name = when {
                            !film -> "Film off"
                            activeRecipe != null -> activeRecipe.name
                            else -> "Custom"
                        },
                        accent = activeRecipe != null,
                        enabled = filmAvailable && !recordingLock && !panoLocked,
                        orientation = orientation,
                        onTap = {
                            val open = !filmOpen
                            closeAll()
                            filmOpen = open
                        },
                        modifier = plateModifier.alpha(recordingDim * if (filmAvailable) 1f else .35f),
                        tag = "x14u_film_badge",
                        description = "Film recipe",
                        mirrored = true,
                        onDoubleTap = { dispatch(com.rawr.camera.architecture.ToggleFilmSim) },
                        // Dec 21 (user): a long press opens the active recipe in the editor on the capture screen (as Edit on
                        // its card: a built-in one as a copy; film off turns on); Settings only when no recipe is active.
                        onLongPress = { filmRecipes.active?.let(beginFilmEdit) ?: onOpenFilmSimSettings() },
                        dim = !film
                    )
                }
            }
            // Settings, under the shutter's centre between the two plates (Dec 26, user).
            if (plateBelow) X14uSettingsGear(
                enabled = !recordingLock && !panoLocked,
                orientation = orientation,
                onTap = {
                    closeAll()
                    onOpenSettings()
                },
                modifier = Modifier.align(Alignment.TopCenter).offset(y = plateCenter - X14uGearTouch / 2).alpha(recordingDim)
            )
            // My panel (Dec 26, user): the settings of the AE and DETAIL rows, the look, the lens and Settings, with the
            // very editors of those places, so a value can't differ between them.
            val myPanelEntry: (MyPanelItem) -> X14uPanelEntry? = { item ->
                val ae = quick.rawrAe
                val aeDefault = com.rawr.camera.settings.model.RawrAeSettings()
                val free = !quick.locked && !recordingLock
                fun from(cell: X14uCell?, editor: () -> X14uEditor, changed: Boolean): X14uPanelEntry? = cell?.let {
                    val chips = editor() as? X14uEditor.Chips
                    if (chips == null) X14uPanelEntry(it.value, changed, false, emptyList(), 0) {}
                    else X14uPanelEntry(it.value, changed, it.enabled && chips.enabled && free, chips.labels, chips.selected, chips.onPick)
                }
                fun toggle(on: Boolean, enabled: Boolean, changed: Boolean = on, set: (Boolean) -> Unit) =
                    X14uPanelEntry(if (on) "On" else "Off", changed, enabled && free, listOf("Off", "On"), if (on) 1 else 0) { set(it == 1) }
                fun aeCell() = AE_TABS.firstNotNullOfOrNull { tab ->
                    aeCells(quick, faceSettings.exposure, tab, settingsNow, isVideo).firstOrNull { it.key == item.key }
                }
                when (item) {
                    MyPanelItem.Meter -> from(aeCell(), { aeEditor(item.key, quick, onQuickEvent) }, ae.metering != aeDefault.metering)
                    MyPanelItem.Balance -> from(aeCell(), { aeEditor(item.key, quick, onQuickEvent) }, ae.balance != aeDefault.balance)
                    MyPanelItem.Night -> from(aeCell(), { aeEditor(item.key, quick, onQuickEvent) }, ae.nightLook != aeDefault.nightLook)
                    MyPanelItem.Slowest -> from(aeCell(), { aeEditor(item.key, quick, onQuickEvent) },
                        ae.maxShutterFor(quick.lensId) != com.rawr.camera.settings.model.RawrMaxShutter.Auto)
                    MyPanelItem.Gain -> from(aeCell(), { aeEditor(item.key, quick, onQuickEvent) }, ae.digitalGain != aeDefault.digitalGain)
                    MyPanelItem.Faces -> from(aeCell(), { aeEditor(item.key, quick, onQuickEvent) }, !(faceSettings.exposure && quick.faceDetection))
                    MyPanelItem.Engine -> from(aeCell(), { aeEditor(item.key, quick, onQuickEvent) }, !ae.enabled)
                    MyPanelItem.Sharpen, MyPanelItem.Noise, MyPanelItem.Fine -> settingsNow?.let { v ->
                        aeCell()?.let { cell -> from(cell, { detailEditor(item.key, v, isVideo, !quick.locked, editSettings) }, cell.changed) }
                    }
                    MyPanelItem.LocalTone, MyPanelItem.Dehaze -> renderProfiles.look?.takeIf { lookEngine }?.let { look ->
                        val local = item == MyPanelItem.LocalTone
                        val on = if (local) look.localToneOn else look.dehazeOn
                        val saved = renderProfiles.savedLook?.let { if (local) it.localToneOn else it.dehazeOn } ?: on
                        toggle(on, !renderProfiles.locked, changed = on != saved) { next ->
                            onSelectRenderProfile(com.rawr.camera.model.RenderProfileSelection.Look(
                                if (local) look.copy(localToneOn = next) else look.copy(dehazeOn = next)))
                        }
                    }
                    MyPanelItem.FiftyMp -> lensOptions?.let { o ->
                        val row = o.options.indexOfFirst { opt -> opt.choices.any { !it.runAs.isNullOrBlank() } }
                        if (row < 0 || row in o.unavailable || isVideo || burst || pano || night) null
                        else toggle(o.picks.getOrElse(row) { 0 } == 1, true) { gripFiftyMp() }
                    }
                    MyPanelItem.Dcg -> lensOptions?.let { o ->
                        if (astroDcgRow < 0 || astroDcgRow in o.unavailable) null
                        else toggle(o.picks.getOrElse(astroDcgRow) { 0 } == 1, astroDcgRow !in o.locked && !astroLock) { next ->
                            onQuickEvent(CaptureQuickEvent.SelectLensOption(o.lensId, astroDcgRow, if (next) 1 else 0))
                        }
                    }
                    MyPanelItem.Merge -> if (isVideo || night) null
                        else toggle(state.experimentalMultiframeEnabled, true, changed = false) { dispatch(com.rawr.camera.architecture.ToggleMultiframe) }
                    MyPanelItem.Frames -> if (isVideo || night) null else {
                        val counts = (MY_PANEL_FRAMES + quick.mergeFrames).distinct().sorted()
                        X14uPanelEntry("${quick.mergeFrames}", quick.mergeFrames != 6, free, counts.map { "$it" }, counts.indexOf(quick.mergeFrames)) { i ->
                            onQuickEvent(CaptureQuickEvent.SetMergeFrames(counts[i]))
                        }
                    }
                    MyPanelItem.TapFocus -> {
                        val holds = com.rawr.camera.settings.model.FaceSettings.TAP_HOLDS.filter { it != 0 || !faceSettings.focus }
                        val now = faceSettings.effectiveTapHoldMs
                        X14uPanelEntry(if (now == 0) "Next tap" else "${now / 1000} s", now != 4000, free,
                            holds.map { if (it == 0) "Next tap" else "${it / 1000} s" }, holds.indexOf(now)) { i ->
                            com.rawr.camera.settings.model.FaceSettings.update(faceSettings.copy(tapHoldMs = holds[i]))
                        }
                    }
                    MyPanelItem.Loupe -> if (isVideo) null else toggle(loupeSettings.doubleTap, true, changed = !loupeSettings.doubleTap) { next ->
                        editSettings { v -> v.copy(focusLoupe = v.focusLoupe.copy(doubleTap = next)) }
                    }
                    // Tools' own (the Tools panel shows them itself).
                    MyPanelItem.Peaking, MyPanelItem.Histogram, MyPanelItem.Level, MyPanelItem.Grid, MyPanelItem.Aspect,
                    MyPanelItem.RawHighlights, MyPanelItem.Shadows, MyPanelItem.FalseColour -> null
                }
            }
            // Tools panel, stock size and place: full width less 10 dp a side, its bottom 58 dp above the shutter's
            // centre (over the exposure row and mode strip, within thumb reach). Above everything else. Dec 26 (user):
            // 58, not stock's 67: the feet of the mode names showed under it (they end about 64 dp above the centre).
            Box(
                Modifier.fillMaxWidth().height(shutterCenter - 58.dp * s).padding(horizontal = 10.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = toolsOpen,
                    enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(expandFrom = Alignment.Bottom),
                    exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(shrinkTowards = Alignment.Bottom),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val lensName = state.capabilities.lenses.firstOrNull { it.id == state.selectedLensId }?.displayName.orEmpty()
                    X14uToolsPanel(
                        state = state,
                        dispatch = dispatch,
                        video = isVideo,
                        frontLens = isFrontLens(state.selectedLensId, lensName),
                        choice = toolsChoice,
                        onChoice = { toolsChoice = it },
                        onOpenSettings = { openTools(false); onOpenSettings() },
                        onClose = { openTools(false) },
                        modifier = Modifier.fillMaxWidth(),
                        tileHeight = 86.dp * s,
                        dcp = quick.dcps.firstOrNull { it.lensId == state.selectedLensId },
                        onSelectDcp = { file -> onQuickEvent(CaptureQuickEvent.SelectDcp(state.selectedLensId, file)) },
                        panoSet = if (pano) panoSet else null,
                        nav = toolsNav,
                        page = MyPanelSettings.page,
                        onPage = {
                            MyPanelSettings.select(it)
                            toolsChoice = null
                            toolsNav.focus = 0
                        },
                        panelEntry = myPanelEntry
                    )
                }
            }
            // Astro run (mockup v2): everything dim red over the screen at its lowest brightness (night vision).
            // Dec 12 (user): not for Long exp. runs, which keep the viewfinder as it is.
            if (nightDimRun && !trailsRun) {
                Box(Modifier.fillMaxSize().zIndex(40f).background(Color(0xFF3A0000).copy(alpha = .55f)))
            }
        }
    }
}

private fun lookTabs(film: Boolean, lookEngine: Boolean = false, colour: Boolean = false): List<String> = buildList {
    // Rextone: the look is the rendering, chosen on the look strip (the right pill), so no PROFILE tab.
    if (!lookEngine) add("PROFILE")
    add("TONE")
    if (colour) add("COLOUR")
    add("HL")
    if (film) add("FILM")
}

@Composable
private fun FrameBrackets(modifier: Modifier) {
    Canvas(modifier) {
        val l = 22.dp.toPx()
        val w = 1.5.dp.toPx()
        val c = Color.White.copy(alpha = .55f)
        val corners = listOf(Offset(0f, 0f) to Offset(1f, 1f), Offset(size.width, 0f) to Offset(-1f, 1f),
            Offset(0f, size.height) to Offset(1f, -1f), Offset(size.width, size.height) to Offset(-1f, -1f))
        corners.forEach { (p, d) ->
            val o = Offset(p.x + d.x * w / 2, p.y + d.y * w / 2)
            drawLine(c, o, Offset(o.x + d.x * l, o.y), w)
            drawLine(c, o, Offset(o.x, o.y + d.y * l), w)
        }
    }
}

// ---- Top bar toggles -------------------------------------------------------------------------------------------

/** How many top-bar slots [X14uOptionToggles] fills (video shows only the lens's available toggles). */
/** How many toggles [X14uOptionToggles] shows (the top bar pads the other side to keep the chevron centred). */
private fun x14uOptionToggleCount(
    quick: ViewfinderQuickState, options: LensOptionsQuickState?, video: Boolean, burst: Boolean = false
): Int =
    lensOptionSlots(quick.lensOptions).filter { it.second.toggle }.count { (name, slot) ->
        val row = options?.options?.indexOfFirst { it.name.trim().equals(name, ignoreCase = true) } ?: -1
        // The same rules as X14uOptionToggles: video keeps only rows the lens has; video, Burst and Pano hide 50 MP.
        val runsAsLens = row >= 0 && options!!.options[row].choices.any { !it.runAs.isNullOrBlank() }
        val available = options != null && row >= 0 && row !in options.unavailable && !((burst || video) && runsAsLens)
        !((video && !available) || (burst && runsAsLens) || (burst && burstHides(slot, row, options)))
    }

/**
 * Dec 13 (user: 46 / 120 mm showed 50MP and DCG in Burst): Burst / Pano show no 50 MP slot at all (a row that runs
 * the shot as another lens on any lens), and only the toggles the lens has (DCG on 1x and its crops), not the greyed
 * placeholders Photo keeps for a steady bar; user: the 46 mm is ISZ, no DCG there). A row the lens reports as
 * unavailable goes too.
 */
private fun burstHides(slot: com.rawr.camera.settings.model.LensOption, row: Int, options: LensOptionsQuickState?): Boolean =
    row < 0 || slot.choices.any { !it.runAs.isNullOrBlank() } || (options != null && row in options.unavailable)

/** DCG and 50 MP (every on/off option row) as plain text: accent when on, struck through when off or absent. */
@Composable
private fun RowScope.X14uOptionToggles(
    quick: ViewfinderQuickState,
    options: LensOptionsQuickState?,
    video: Boolean,
    enabled: Boolean,
    orientation: Orientation,
    onQuickEvent: (CaptureQuickEvent) -> Unit,
    /** Burst / Pano shoot 12 MP frames: a row that runs the shot as another lens (50 MP) is hidden there, as in video. */
    burst: Boolean = false,
    /** JPEGs are saved: the 50 MP chip gets its third stage, 25MP (the JPEG at half the area; the DNG stays 50 MP). */
    jpeg: Boolean = false
) {
    val halfLenses by com.rawr.camera.settings.model.FullSizeJpegSettings.halfLenses.collectAsState()
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    lensOptionSlots(quick.lensOptions).filter { it.second.toggle }.forEach { (name, slot) ->
        val row = options?.options?.indexOfFirst { it.name.trim().equals(name, ignoreCase = true) } ?: -1
        if (burst && burstHides(slot, row, options)) return@forEach
        val runsAsLens = row >= 0 && options!!.options[row].choices.any { !it.runAs.isNullOrBlank() }
        // A 50 MP choice that locks Aperture (to f/2) greys the chip at another aperture, and a tap turns 50 MP on at
        // f/2 (the chosen aperture comes back when 50 MP goes off). One without the lock (the 1x with its "Rawr view"
        // aperture 50 MP) stays as bright at every aperture.
        val apertureRow = apertureRow(options)
        val locksAperture = apertureRow >= 0 && row >= 0 && options!!.options[row].choices.any { c ->
            !c.runAs.isNullOrBlank() && c.locks.keys.any { it.trim().equals(options.options[apertureRow].name.trim(), ignoreCase = true) }
        }
        val otherAperture = runsAsLens && locksAperture && apertureRow >= 0 &&
            options!!.options[apertureRow].choices.getOrNull(options.picks.getOrElse(apertureRow) { 0 })
                ?.label?.trim()?.equals("f/2", ignoreCase = true) == false
        val available = options != null && row >= 0 && row !in options.unavailable && !((burst || video) && runsAsLens)
        // Video, Burst and Pano shoot 12 MP frames: no 50 MP chip there.
        if ((video && !available) || (burst && runsAsLens)) return@forEach
        val on = available && options!!.picks.getOrElse(row) { 0 } == 1
        // 50 MP chip: off -> 50MP -> 25MP -> off while JPEGs are saved; off <-> 50MP with DNG only.
        val lensKey = options?.lensId?.trim()?.lowercase().orEmpty()
        val half = runsAsLens && jpeg && on && lensKey in halfLenses
        TopBarSlot {
            val color = when {
                on -> if (enabled) CaptureColors.Accent else CaptureColors.Accent.copy(alpha = .45f)
                available && enabled && !otherAperture -> if (classic) ClassicColors.Copper.copy(alpha = .75f) else Color.White.copy(alpha = .55f)
                else -> Color.White.copy(alpha = .22f)
            }
            Text(
                name.uppercase().replace(" ", "").let { if (half) it.replace("50", "25") else it },
                fontFamily = X14uFont,
                fontWeight = FontWeight.Medium,
                fontSize = dpText(13f),
                maxLines = 1,
                color = color,
                modifier = Modifier
                    .captureClickable(shape = RoundedCornerShape(8.dp), enabled = available && enabled, role = Role.Switch) {
                        haptics.selection()
                        val lensId = options!!.lensId
                        when {
                            // 50MP -> 25MP: same session, only the JPEG size changes.
                            runsAsLens && jpeg && on && !half -> com.rawr.camera.settings.model.FullSizeJpegSettings.setHalf(lensId, true)
                            else -> {
                                if (runsAsLens) com.rawr.camera.settings.model.FullSizeJpegSettings.setHalf(lensId, false)
                                onQuickEvent(CaptureQuickEvent.SelectLensOption(lensId, row, if (on) 0 else 1))
                            }
                        }
                    }
                    .semantics { contentDescription = "$name ${if (half) "25 MP" else if (on) "on" else "off"}" }
                    .padding(horizontal = 6.dp, vertical = 10.dp)
                    // Off is just greyed (no strike line).
                    .uprightInLandscape(orientation)
            )
        }
    }
}

// ---- Lens row --------------------------------------------------------------------------------------------------

/** Classic: what a round button is drawn as (a metal knob, the Look button's colour wheel, the knurled exposure dial). */
private enum class ClassicFace { Knob, HueWheel, Dial }

/** Round dark button: accent icon and ring when [highlighted] (lens overrides), filled accent when [open]. */
@Composable
private fun X14uRoundButton(
    icon: ImageVector,
    description: String,
    orientation: Orientation,
    open: Boolean = false,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 36.dp,
    iconScale: Float = .55f,
    onLongClick: (() -> Unit)? = null,
    /** Turn the icon upright in landscape (shutter row); the lens row's round buttons don't. */
    turn: Boolean = true,
    face: ClassicFace = ClassicFace.Knob,
    /** Classic: this word engraved on the knob instead of the icon (Nov 18: Classic buttons are text, the camera switch alone an icon). */
    classicLabel: String? = null,
    onClick: () -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    // Classic: a metal knob (or the wheel / dial) one size up; open and highlighted show as an accent ring.
    val drawn = if (classic) size + 6.dp else size
    Box(
        Modifier
            .size(drawn)
            .then(
                if (!classic) Modifier.background(if (open) CaptureColors.Accent else Color.Black.copy(alpha = .5f), CircleShape)
                else Modifier.drawBehind {
                    val r = this.size.minDimension / 2f
                    when (face) {
                        ClassicFace.Knob -> drawMetalKnob(center, r)
                        ClassicFace.HueWheel -> drawHueWheel(center, r, dim = !enabled)
                        ClassicFace.Dial -> drawKnurledDial(center, r)
                    }
                    if (open || highlighted) drawCircle(CaptureColors.Accent, r - 1.dp.toPx(), center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(if (open) 2.dp.toPx() else 1.2.dp.toPx()))
                }
            )
            .then(if (highlighted && !open && !classic) Modifier.border(1.2.dp, CaptureColors.Accent, CircleShape) else Modifier)
            .captureCombinedClickable(
                shape = CircleShape,
                enabled = enabled,
                role = Role.Button,
                onLongClick = onLongClick?.let { action -> { haptics.longPress(); action() } }
            ) {
                haptics.selection()
                onClick()
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        // Classic: the colour wheel is the Look button's face (no icon); the dial keeps a small one.
        if (classic && classicLabel != null) Text(
            classicLabel,
            color = if (enabled) ClassicColors.KnobText.copy(alpha = if (ClassicColors.bronze) .95f else .75f) else Color.White.copy(alpha = .25f),
            fontFamily = CaptureMono,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            letterSpacing = .3.sp,
            maxLines = 1,
            modifier = if (turn) Modifier.uprightInLandscape(orientation) else Modifier
        ) else if (!classic || face != ClassicFace.HueWheel) Icon(
            icon,
            contentDescription = null,
            tint = when {
                !enabled -> Color.White.copy(alpha = .25f)
                open && !classic -> Color.Black
                open || highlighted -> CaptureColors.Accent
                classic -> ClassicColors.KnobText.copy(alpha = .9f)
                else -> Color.White.copy(alpha = .9f)
            },
            modifier = Modifier.size(size * (if (classic && face == ClassicFace.Dial) iconScale * .7f else iconScale))
                .then(if (turn) Modifier.uprightInLandscape(orientation) else Modifier)
        )
    }
}

@Composable
private fun X14uLensRow(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    quick: ViewfinderQuickState,
    panel: X14uPanel?,
    lookTabs: List<String>,
    lookTab: String,
    onLookTab: (String) -> Unit,
    aeTab: String = AE_TABS.first(),
    onAeTab: (String) -> Unit = {},
    enabled: Boolean,
    onTogglePanel: (X14uPanel) -> Unit,
    modifier: Modifier,
    /** Digital zoom: the live value shown on the lens in use (e.g. "2.6x"); null = its own name. */
    zoomLabel: String? = null,
    /** Long-press on any lens: the zoom ruler (null where there is no digital zoom). */
    onZoomRuler: (() -> Unit)? = null,
    /** Tap on a lens: its own zoom (crop 1). */
    onLensTap: (String) -> Unit = {},
    /** This mode's lens set (hidden lenses, digital focal lengths). */
    buttons: com.rawr.camera.settings.model.LensButtonSet = com.rawr.camera.settings.model.LensButtonSet(),
    /** Labels as focal lengths (number over "mm"). */
    mmLabels: Boolean = false,
    zoomChain: List<Pair<String, Float>> = emptyList(),
    stopsAvailable: Boolean = false,
    /** Photo: the total zoom in use (chain units); null in video. */
    totalZoom: Float? = null,
    onStop: (com.rawr.camera.settings.model.ResolvedStop) -> Unit = {},
    /** RESET in the Look / Exposure pill: that panel's processing options back to their defaults. */
    onResetPanel: (X14uPanel) -> Unit = {}
) {
    val haptics = LocalCaptureHaptics.current
    val extras = LocalCaptureExtras.current
    val orientation = state.orientation
    val stops = if (!stopsAvailable) emptyList() else buttons.digital.filter { it.on }
        .mapNotNull { com.rawr.camera.settings.model.resolveDigitalStop(it.mm, zoomChain) }
    // The stop in use: photo by its total zoom, video by its lens and crop.
    val activeStop = stops.firstOrNull { stop ->
        if (totalZoom != null) kotlin.math.abs(totalZoom - stop.zoom) <= stop.zoom * .01f
        else stop.lens == state.selectedLensId && kotlin.math.abs(state.videoCrop.digitalZoom - stop.crop) <= stop.crop * .01f
    }
    // A hidden lens never shows (Nov 17: zooming past a digital focal length onto a hidden lens put that lens on the
    // pill with the zoom on it). The live focal length shows on the pill's item just below it instead (see anchor).
    val lenses = state.capabilities.lenses.filterNot { isFrontLens(it.id, it.displayName) }
        .filter { it.id !in buttons.hidden }
    val lensMm: (String) -> Int? = { id -> com.rawr.camera.settings.model.ZoomChain.factorOf(id)?.let { com.rawr.camera.settings.model.LensButtons.mmOf(it) } }
    // Lenses in their order, each digital stop before the first lens longer than it.
    val items: List<Any> = buildList {
        val pending = stops.sortedBy { it.mm }.toMutableList()
        lenses.forEach { lens ->
            val mm = lensMm(lens.id)
            if (mm != null) while (pending.isNotEmpty() && pending.first().mm < mm) add(pending.removeAt(0))
            add(lens)
        }
        addAll(pending)
    }
    val itemMm: (Any) -> Int? = { item ->
        (item as? com.rawr.camera.model.LensCapability)?.let { lensMm(it.id) } ?: (item as? com.rawr.camera.settings.model.ResolvedStop)?.mm
    }
    // The focal length in use when it isn't a pill stop: the lens's own scaled by any zoom on it.
    val liveMm: Float? = if (activeStop != null) null else {
        val own = lensMm(state.selectedLensId)?.toFloat()
        val factor = zoomChain.firstOrNull { it.first == state.selectedLensId }?.second
        if (own != null && factor != null && totalZoom != null) own * totalZoom / factor else own
    }
    // The item that stands for it: the longest one at or below it (the widest when it is wider than all), so the
    // live zoom shows on "55" between 55 and 75 mm, not on a hidden 46 mm lens.
    val anchor: Any? = liveMm?.let { live ->
        items.filter { (itemMm(it) ?: Int.MAX_VALUE) <= live + .5f }.maxByOrNull { itemMm(it) ?: 0 }
            ?: items.minByOrNull { itemMm(it) ?: Int.MAX_VALUE }
    }
    // Grip zoom lever: the next focal length up or down the pill (lenses and digital ones), as a tap would.
    val step by androidx.compose.runtime.rememberUpdatedState { direction: Int ->
        // The lens's own pill number scaled by any zoom on it (3.2x x 23 = 73.6 would miss the "75" button and
        // step onto it again, so the lever stopped at 75 mm).
        val ownMm = lensMm(state.selectedLensId)?.toFloat()
        val ownFactor = zoomChain.firstOrNull { it.first == state.selectedLensId }?.second
        val currentMm = activeStop?.mm?.toFloat()
            ?: if (totalZoom != null && ownMm != null && ownFactor != null) ownMm * totalZoom / ownFactor
            else ownMm ?: totalZoom?.let { it * com.rawr.camera.settings.model.LensButtons.MAIN_MM }
        if (enabled && currentMm != null) {
            val candidates = items.mapNotNull { item -> itemMm(item)?.let { item to it } }
            val next = if (direction > 0) candidates.filter { it.second > currentMm + .5f }.minByOrNull { it.second }
                else candidates.filter { it.second < currentMm - .5f }.maxByOrNull { it.second }
            when (val item = next?.first) {
                is com.rawr.camera.model.LensCapability -> {
                    haptics.selection()
                    onLensTap(item.id)
                    if (state.selectedLensId != item.id) dispatch(SelectLens(item.id))
                }
                is com.rawr.camera.settings.model.ResolvedStop -> {
                    haptics.selection()
                    onStop(item)
                }
                else -> Unit
            }
        }
    }
    LaunchedEffect(Unit) { com.rawr.camera.integration.GripEvents.lensSteps.collect { step(it) } }
    val groups = quick.overrideGroups
    Box(modifier.height(40.dp)) {
        Box(Modifier.align(Alignment.CenterStart)) {
            X14uRoundButton(
                X14uIcons.Look, "Look: profile, tone and highlights", orientation,
                open = panel == X14uPanel.Look,
                highlighted = false,
                turn = false,
                face = ClassicFace.HueWheel
            ) { onTogglePanel(X14uPanel.Look) }
        }
        Box(Modifier.align(Alignment.CenterEnd)) {
            X14uRoundButton(
                Icons.Outlined.Exposure, "Exposure: auto exposure and metering. Long press for exposure settings.", orientation,
                open = panel == X14uPanel.Exposure,
                highlighted = false,
                onLongClick = extras.onOpenExposureSettings,
                turn = false,
                face = ClassicFace.Dial
            ) { onTogglePanel(X14uPanel.Exposure) }
        }
        val pill = RoundedCornerShape(18.dp)
        val classic = isClassicStyle()
        // Classic (user, Nov 18): lighter, see-through, a hairline edge; the focal lengths as text only.
        Box(Modifier.align(Alignment.Center).padding(horizontal = if (classic) 46.dp else 42.dp)) {
        Row(
            Modifier
                .height(36.dp)
                .background(Color.Black.copy(alpha = if (classic) .26f else .4f), pill)
                .then(if (classic) Modifier.border(.5.dp, Color.White.copy(alpha = .16f), pill) else Modifier)
                .padding(horizontal = 4.dp)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (panel) {
                X14uPanel.Look -> {
                    lookTabs.forEach { tab ->
                        val on = tab == lookTab || (tab == lookTabs.firstOrNull() && lookTab !in lookTabs)
                        PillItem(if (tab == "HL") "HIGHLIGHTS" else tab, on, orientation, width = null) {
                            haptics.selection()
                            onLookTab(tab)
                        }
                    }
                    PillItem("RESET", false, orientation, width = null) {
                        haptics.selection()
                        onResetPanel(X14uPanel.Look)
                    }
                }
                X14uPanel.Exposure -> {
                    AE_TABS.forEach { tab ->
                        val on = tab == aeTab || (tab == AE_TABS.first() && aeTab !in AE_TABS)
                        PillItem(tab, on, orientation, width = null) {
                            haptics.selection()
                            onAeTab(tab)
                        }
                    }
                    PillItem("RESET", false, orientation, width = null) {
                        haptics.selection()
                        onResetPanel(X14uPanel.Exposure)
                    }
                }
                null -> items.forEach { item ->
                    val lens = item as? com.rawr.camera.model.LensCapability
                    val stop = item as? com.rawr.camera.settings.model.ResolvedStop
                    val isSelected = when {
                        activeStop != null -> stop == activeStop
                        anchor != null -> item === anchor
                        else -> lens != null && state.selectedLensId == lens.id
                    }
                    val name = lens?.displayName ?: "${stop!!.mm} mm"
                    // The anchor away from its own focal length shows the live one.
                    val live = liveMm?.takeIf { item === anchor && kotlin.math.abs(it - (itemMm(item) ?: 0)) > .5f }
                    // Label: the zoom factor ("1x", "2.2x") or the focal length over "mm".
                    val mm: Int? = when {
                        live != null -> live.roundToInt()
                        stop != null -> stop.mm
                        else -> lensMm(lens!!.id)
                    }
                    val factorText = when {
                        live != null -> zoomLabel ?: zoomText(live / com.rawr.camera.settings.model.LensButtons.MAIN_MM)
                        stop != null -> zoomText(stop.zoom)
                        else -> lens!!.displayName
                    }
                    Box(
                        Modifier
                            .size(42.dp, 36.dp)
                            .captureCombinedClickable(
                                shape = CircleShape,
                                enabled = enabled,
                                onLongClickLabel = if (onZoomRuler != null) "Zoom" else null,
                                // Any lens: the zoom ruler at the zoom in use (never settings).
                                onLongClick = onZoomRuler?.let { open -> { haptics.selection(); open() } }
                            ) {
                                haptics.selection()
                                if (lens != null) {
                                    onLensTap(lens.id)
                                    if (state.selectedLensId != lens.id) dispatch(SelectLens(lens.id))
                                } else onStop(stop!!)
                            }
                            .semantics {
                                contentDescription = "Lens $name"
                                role = Role.RadioButton
                                this.selected = isSelected
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected && !classic) Box(Modifier.size(32.dp).background(Color.Black.copy(alpha = .55f), CircleShape))
                        // Classic: a short accent line under the lens in use.
                        if (isSelected && classic) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 1.dp)
                            .size(14.dp, 1.5.dp).background(if (enabled) CaptureColors.Accent else CaptureColors.Accent.copy(alpha = .45f)))
                        val color = when {
                            isSelected -> if (enabled) CaptureColors.Accent else CaptureColors.Accent.copy(alpha = .45f)
                            else -> Color.White.copy(alpha = if (enabled) .9f else .3f)
                        }
                        if (mmLabels && mm != null) {
                            Column(Modifier.uprightInLandscape(orientation), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(mm.toString(), fontFamily = X14uFont,
                                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                    fontSize = dpText(13f), lineHeight = dpText(14f), maxLines = 1, color = color)
                                Text("mm", fontFamily = X14uFont, fontSize = dpText(8.5f), lineHeight = dpText(9f),
                                    maxLines = 1, color = color.copy(alpha = color.alpha * .8f))
                            }
                        } else {
                            Text(
                                factorText,
                                fontFamily = X14uFont,
                                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                fontSize = dpText(if (isSelected) 13f else 14f),
                                maxLines = 1,
                                color = color,
                                modifier = Modifier.uprightInLandscape(orientation)
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun PillItem(text: String, on: Boolean, orientation: Orientation, width: Dp?, onClick: () -> Unit) {
    // Panel tabs stay as they are in landscape (user's choice).
    Text(
        text,
        fontFamily = X14uFont,
        fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
        fontSize = dpText(12f),
        maxLines = 1,
        color = if (on) CaptureColors.Accent else Color.White.copy(alpha = .7f),
        style = TextStyle(
            platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                androidx.compose.ui.text.style.LineHeightStyle.Trim.Both
            )
        ),
        textAlign = TextAlign.Center,
        modifier = Modifier
            .then(if (width != null) Modifier.width(width) else Modifier)
            .captureClickable(shape = RoundedCornerShape(14.dp)) { onClick() }
            .padding(horizontal = 10.dp, vertical = 10.dp)
    )
}

// ---- Exposure row ----------------------------------------------------------------------------------------------

/**
 * Dec 15: the ISO shown includes digital gain: a locked ISO past the sensor's range, or the camera's running ISO
 * with gain in the frames (auto exposure past its analog maximum).
 */
private fun isoGain(state: CaptureUiState): Boolean {
    val capability = state.capabilities.iso
    return if (CaptureTransitions.isParameterLocked(state, ExposureParameter.Iso))
        state.exposureControl.requestedIsoId in capability.accentIds
    else state.exposureApplied.iso?.digitalGain == true
}

private fun exposureValue(parameter: ExposureParameter, state: CaptureUiState): Pair<String, Boolean> {
    if (parameter == ExposureParameter.Ev && CaptureTransitions.evAdjustsRenderExposure(state)) {
        return renderExposureLabel(state.renderExposureTenths) to (state.renderExposureTenths != 0)
    }
    val capability = state.capabilities.capabilityFor(parameter)
    val requestedId = state.requestedCandidateIdFor(parameter)
    val locked = CaptureTransitions.isParameterLocked(state, parameter)
    val applied = when (parameter) {
        ExposureParameter.Shutter -> state.exposureApplied.shutter
        ExposureParameter.Iso -> state.exposureApplied.iso
        ExposureParameter.Ev -> state.exposureApplied.evOrMeter
    }
    val requested = capability.candidate(requestedId)?.displayLabel ?: "—"
    val isEv = parameter == ExposureParameter.Ev
    val isManualMeter = isEv && state.exposureControl.mode == ExposureMode.Manual
    val videoShutter = parameter == ExposureParameter.Shutter && state.captureMode == CaptureMode.Video
    val value = when {
        isManualMeter -> applied?.displayLabel ?: "—"
        locked || isEv -> requested
        videoShutter -> applied?.sourceCandidateId?.let { capability.candidate(it)?.displayLabel } ?: requested
        else -> applied?.displayLabel ?: requested
    }
    val manual = if (isEv) requestedId != capability.zeroEvCandidateId() else locked
    return value to manual
}

/** The aperture row of a lens, if it has one (every choice an f-number). */
private fun apertureRow(options: LensOptionsQuickState?): Int {
    val list = options?.options ?: return -1
    return list.indexOfFirst { o -> !o.toggle && o.choices.isNotEmpty() && o.choices.all { it.label.trim().startsWith("f/") } }
        .takeIf { it >= 0 && it !in options.unavailable } ?: -1
}

private fun exposureCells(
    state: CaptureUiState, quick: ViewfinderQuickState, options: LensOptionsQuickState?, fiftyMp: Boolean = false
): List<X14uCell> {
    val (ev, evManual) = exposureValue(ExposureParameter.Ev, state)
    val (ss, ssManual) = exposureValue(ExposureParameter.Shutter, state)
    val (iso, isoManual) = exposureValue(ExposureParameter.Iso, state)
    val row = apertureRow(options)
    val aperture = if (row >= 0) options!!.options[row].choices.getOrNull(options.picks.getOrElse(row) { 0 })?.label.orEmpty()
    else quick.nativeApertures[state.selectedLensId]?.let { "f/" + "%.1f".format(it).removeSuffix(".0") } ?: "f/–"
    val wbManual = CaptureTransitions.isWhiteBalanceLocked(state)
    val (wbTempSet, wbTintSet) = wbSetByHand(state)
    // Auto values show what the camera picked (white balance in Kelvin, focus as a distance), with an A badge.
    val af = when (state.focus.mode) {
        FocusMode.Af -> state.focusDistanceLabel().takeIf { it != "AUTO" } ?: "AF"
        FocusMode.AfLock -> "AF-L"
        FocusMode.Mf -> "MF"
    }
    val awb = state.autoWhiteBalanceTemperatureK?.let { "${(it / 10f).roundToInt() * 10}K" } ?: "AWB"
    val wbShift = if (wbManual) null else wbShiftText(state.whiteBalanceShiftMg, state.whiteBalanceShiftAb)
    return listOf(
        X14uCell("ev", ev, "EV", evManual),
        // 50 MP on the main lens with its aperture locked to f/2: the cell shows F2, greyed. Without the lock (aperture
        // 50 MP in Rawr view) the aperture stays settable.
        if (fiftyMp && row >= 0 && row in options!!.locked) X14uCell("f", "F2", "A", enabled = false)
        else X14uCell("f", aperture.replace("f/", "F"), "A", enabled = row >= 0),
        X14uCell("ss", ss, "S", ssManual, auto = !ssManual),
        X14uCell("iso", iso, "ISO", isoManual, auto = !isoManual, accent = isoGain(state)),
        // Dec 21 (user): only what was set by hand is marked: the Kelvin in the accent, a hand-set tint after "WB"
        // with its direction (−7G) in the accent.
        // Dec 26 (user): auto WB's shift is only marked, as WB±: both its values were too long for the cell (the A badge
        // squeezed in portrait, both ends cut off in landscape). TINT on the ruler has them.
        X14uCell("wb", if (wbManual) "${state.whiteBalanceTemperatureK}K" else awb, if (wbShift != null) "WB±" else "WB",
            wbTempSet, enabled = state.capabilities.manualWhiteBalanceSupported || wbManual, auto = !wbManual,
            labelSuffix = if (wbTintSet) wbTintText(state.whiteBalanceTint, compact = true) else null,
            labelMark = wbShift),
        X14uCell("af", if (state.focus.mode == FocusMode.Mf) state.focusDistanceLabel() else af, "F",
            state.focus.mode != FocusMode.Af, auto = state.focus.mode == FocusMode.Af)
    )
}

@Composable
private fun X14uCellRow(
    cells: List<X14uCell>,
    selectedKey: String?,
    orientation: Orientation,
    modifier: Modifier,
    /** The exposure row turns upright in landscape (panel rows stay). */
    upright: Boolean = false,
    onTap: (String) -> Unit
) {
    // Up to 7 cells share the width (smaller text past 6: Pano's row in S / I / M holds 7 with F); more scroll.
    val scroll = cells.size > 7
    val compact = cells.size > 6
    Row(
        modifier
            .then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        cells.forEach { cell ->
            if (cell.groupStart) {
                Box(Modifier.padding(horizontal = 4.dp).size(1.dp, 22.dp).background(Color.White.copy(alpha = .2f)))
            }
            X14uCellView(
                cell, cell.key == selectedKey, orientation, compact = compact,
                modifier = (if (scroll) Modifier.width(66.dp) else Modifier.weight(1f)).fillMaxHeight(),
                upright = upright,
                onTap = onTap
            )
        }
    }
}

@Composable
private fun X14uCellView(
    cell: X14uCell,
    isOpen: Boolean,
    orientation: Orientation,
    compact: Boolean,
    modifier: Modifier,
    upright: Boolean = false,
    onTap: (String) -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    Box(
        modifier
            .captureClickable(shape = CaptureTextRippleShape, enabled = cell.enabled) {
                haptics.selection()
                onTap(cell.key)
            }
            .semantics {
                contentDescription = "${cell.label}${cell.labelSuffix?.let { " tint $it" }.orEmpty()}" +
                    "${cell.labelMark?.let { " shift $it" }.orEmpty()} ${cell.value}"
                selected = isOpen
            },
        contentAlignment = Alignment.Center
    ) {
        // Panel cells stay as they are in landscape; the exposure row turns upright (user's choice). Turned, the value
        // is measured at its own length (not the cell's width, which would clip it) and runs along the row's height.
        val turned = upright && orientation == Orientation.Landscape
        Column(if (!upright) Modifier else Modifier.then(if (turned) Modifier.wrapContentSize(unbounded = true) else Modifier)
            .uprightInLandscape(orientation),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                cell.value,
                fontFamily = X14uReadoutFont,
                softWrap = false,
                fontSize = dpText(if (compact) 14f else 16f),
                lineHeight = dpText(if (compact) 16f else 19f),
                maxLines = 1,
                overflow = TextOverflow.Clip,
                color = when {
                    isOpen -> CaptureColors.Accent
                    !cell.enabled || cell.muted -> Color.White.copy(alpha = .35f)
                    cell.accent -> CaptureColors.Accent
                    cell.changed -> CaptureColors.AccentSoft
                    else -> Color.White
                }
            )
            val labelColor = if (isOpen) CaptureColors.Accent else Color.White.copy(alpha = if (cell.enabled && !cell.muted) .55f else .25f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    cell.label,
                    fontFamily = X14uFont,
                    fontSize = dpText(10.5f),
                    lineHeight = dpText(12f),
                    maxLines = 1,
                    // A label too long for its cell loses its last word; what is left stays under the value.
                    textAlign = TextAlign.Center,
                    color = if (cell.labelMark != null && !isOpen && cell.enabled) CaptureColors.AccentSoft else labelColor
                )
                if (cell.labelSuffix != null) {
                    Spacer(Modifier.width(3.dp))
                    Text(
                        cell.labelSuffix,
                        fontFamily = X14uFont,
                        fontSize = dpText(10.5f),
                        lineHeight = dpText(12f),
                        maxLines = 1,
                        color = when {
                            isOpen -> CaptureColors.Accent
                            !cell.enabled -> Color.White.copy(alpha = .25f)
                            else -> CaptureColors.AccentSoft
                        }
                    )
                }
                if (cell.locked) {
                    Spacer(Modifier.width(3.dp))
                    androidx.compose.foundation.Canvas(Modifier.size(8.dp, 10.dp)) {
                        val w = size.width
                        val h = size.height
                        val stroke = 1.2.dp.toPx()
                        // Shackle over a filled body.
                        drawArc(labelColor, 180f, 180f, false, topLeft = Offset(w * .18f, stroke / 2f),
                            size = androidx.compose.ui.geometry.Size(w * .64f, h * .62f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                        drawLine(labelColor, Offset(w * .18f, h * .31f), Offset(w * .18f, h * .5f), stroke)
                        drawLine(labelColor, Offset(w * .82f, h * .31f), Offset(w * .82f, h * .5f), stroke)
                        drawRoundRect(labelColor, Offset(0f, h * .46f), androidx.compose.ui.geometry.Size(w, h * .54f),
                            androidx.compose.ui.geometry.CornerRadius(1.dp.toPx()))
                    }
                }
                if (cell.auto) {
                    Spacer(Modifier.width(3.dp))
                    Box(Modifier.size(10.dp).background(labelColor, CircleShape), contentAlignment = Alignment.Center) {
                        Text("A", fontFamily = X14uFont, fontWeight = FontWeight.Medium, fontSize = dpText(7f),
                            lineHeight = dpText(8f), maxLines = 1, color = Color.Black)
                    }
                }
            }
        }
    }
}

/** Photo mode: the A·M·S·I pill (exposure mode / priorities) at the left, that mode's cells centred, aperture at the right. */
@Composable
private fun X14uPhotoRow(
    cells: List<X14uCell>,
    live: List<X14uCell>,
    selectedKey: String?,
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    enabled: Boolean,
    modifier: Modifier,
    onTap: (String) -> Unit,
    onLiveTap: (String) -> Unit
) {
    val orientation = state.orientation
    val aperture = cells.firstOrNull { it.key == "f" }
    // Fixed places (Nov 19): shutter · EV · ISO, each set by you (a cell) or picked by the camera (dim).
    Row(modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        X14uAmsiPill(state, dispatch, enabled)
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Row(Modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                listOf("ss", "ev", "iso").forEach { k ->
                    val cell = cells.firstOrNull { it.key == k }
                    val dim = live.firstOrNull { it.key == k }
                    if (cell != null) {
                        X14uCellView(cell, cell.key == selectedKey, orientation, compact = false,
                            modifier = Modifier.width(66.dp).fillMaxHeight(), upright = true, onTap = onTap)
                    } else if (dim != null) X14uLiveValue(dim, orientation, enabled, onLiveTap)
                }
            }
        }
        Box(Modifier.size(1.dp, 22.dp).background(Color.White.copy(alpha = .15f)))
        if (aperture != null) {
            X14uCellView(aperture, aperture.key == selectedKey, orientation, compact = false,
                modifier = Modifier.width(64.dp).fillMaxHeight(), upright = true, onTap = onTap)
        }
    }
}

/** A: a value auto exposure picked, dim and a size smaller than EV so it informs without drawing the eye. */
@Composable
private fun X14uLiveValue(cell: X14uCell, orientation: Orientation, enabled: Boolean, onTap: (String) -> Unit) {
    val haptics = LocalCaptureHaptics.current
    Box(
        Modifier
            .width(54.dp)
            .fillMaxHeight()
            .captureClickable(shape = CaptureTextRippleShape, enabled = enabled) {
                haptics.selection()
                onTap(cell.key)
            }
            .semantics { contentDescription = "Auto ${cell.label} ${cell.value}. Tap to set it yourself." },
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.then(if (orientation == Orientation.Landscape) Modifier.wrapContentSize(unbounded = true) else Modifier)
            .uprightInLandscape(orientation), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(cell.value, fontFamily = X14uReadoutFont, fontSize = dpText(14f), lineHeight = dpText(17f), maxLines = 1,
                softWrap = false, overflow = TextOverflow.Clip, color = Color.White.copy(alpha = .38f))
            Text(cell.label, fontFamily = X14uFont, fontSize = dpText(10f), lineHeight = dpText(12f), maxLines = 1,
                color = Color.White.copy(alpha = .25f))
        }
    }
}

/**
 * Photo's exposure modes (Nov 19): S · A · I, auto in the middle (full manual is the Pro mode). Modes the camera can't
 * run are greyed. Pano's MODE chips use the same list.
 */
private val PHOTO_EXPOSURE_MODES = listOf(
    ExposureMode.ShutterPriority to "S", ExposureMode.Auto to "A", ExposureMode.IsoPriority to "I"
)

/** S · A · I: a pill in Minimal, a drum in a window in Classic and Bronze ([X14uAmsiDrum]). */
@Composable
private fun X14uAmsiPill(state: CaptureUiState, dispatch: CaptureDispatch, enabled: Boolean) {
    if (isClassicStyle()) {
        X14uAmsiDrum(state, dispatch, enabled)
        return
    }
    val haptics = LocalCaptureHaptics.current
    val supported = state.capabilities.supportedExposureModes
    val current = state.exposureControl.mode
    Row(
        Modifier.height(40.dp)
            .background(Color.White.copy(alpha = .08f), RoundedCornerShape(20.dp))
            .padding(horizontal = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PHOTO_EXPOSURE_MODES.forEach { (mode, letter) ->
            val on = mode == current
            val usable = enabled && mode in supported
            Box(
                Modifier
                    .size(32.dp, 34.dp)
                    .background(if (on) CaptureColors.Accent.copy(alpha = .22f) else Color.Transparent, RoundedCornerShape(17.dp))
                    .captureClickable(shape = RoundedCornerShape(17.dp), enabled = usable) {
                        if (!on) {
                            haptics.selection()
                            dispatch(SetExposureMode(mode))
                        }
                    }
                    .semantics {
                        contentDescription = "Exposure mode $letter"
                        role = Role.RadioButton
                        selected = on
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    letter,
                    fontFamily = X14uFont,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    fontSize = dpText(15f),
                    color = when {
                        on -> CaptureColors.Accent
                        usable -> Color.White.copy(alpha = .75f)
                        else -> Color.White.copy(alpha = .25f)
                    },
                    modifier = Modifier.uprightInLandscape(state.orientation)
                )
            }
        }
    }
}

/**
 * Classic / Bronze (Nov 19, approved mockup): S · A · I printed on a drum behind a window with knurled ends, as the
 * rulers. The mode in use sits at the index marks; its neighbours turn away toward the ends (only what fits between
 * the knurls is printed, so nothing is cut). Drag it sideways to turn it a mode at a time, or tap a letter. Modes the
 * camera can't run are greyed and skipped.
 */
@Composable
private fun X14uAmsiDrum(state: CaptureUiState, dispatch: CaptureDispatch, enabled: Boolean) {
    val haptics = LocalCaptureHaptics.current
    val measurer = rememberTextMeasurer()
    val supported = state.capabilities.supportedExposureModes
    val current = state.exposureControl.mode
    val selectedIndex = PHOTO_EXPOSURE_MODES.indexOfFirst { it.first == current }.coerceAtLeast(0)
    var drag by remember { mutableStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val latestIndex by rememberUpdatedState(selectedIndex)
    val supportedNow by rememberUpdatedState(supported)
    val orientation = state.orientation
    val knurl = 14.dp
    val lit = dpText(17f)
    val plain = dpText(14f)
    // The next usable mode from [from] in [direction], or null at the end.
    fun next(from: Int, direction: Int): Int? {
        var i = from + direction
        while (i in PHOTO_EXPOSURE_MODES.indices) {
            if (PHOTO_EXPOSURE_MODES[i].first in supportedNow) return i
            i += direction
        }
        return null
    }
    val choose: (Int) -> Unit = { i ->
        val mode = PHOTO_EXPOSURE_MODES[i].first
        if (mode != state.exposureControl.mode && mode in supportedNow) {
            haptics.detent()
            dispatch(SetExposureMode(mode))
        }
    }
    val chooseNow by rememberUpdatedState(choose)
    Box(
        Modifier
            .size(114.dp, 44.dp)
            .classicWindow(knurlWidth = knurl)
            .semantics {
                contentDescription = "Exposure mode ${PHOTO_EXPOSURE_MODES[selectedIndex].second}. Drag or tap a letter to change."
            }
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { tap ->
                        // A tap on a letter left or right of the index chooses it (one step that way).
                        val dx = tap.x - size.width / 2f
                        if (abs(dx) > 12.dp.toPx()) next(latestIndex, if (dx > 0) 1 else -1)?.let(chooseNow)
                    }
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    val step = 30.dp.toPx()
                    detectHorizontalDragGestures(
                        onDragStart = { dragging = true; drag = 0f },
                        onDragEnd = { dragging = false; drag = 0f },
                        onDragCancel = { dragging = false; drag = 0f }
                    ) { change, delta ->
                        change.consume()
                        drag += delta
                        // Dragging left turns the drum toward the letter on the right, as the rulers.
                        if (abs(drag) >= step * .6f) {
                            val direction = if (drag < 0) 1 else -1
                            val target = next(latestIndex, direction)
                            if (target != null) {
                                chooseNow(target)
                                drag += direction * step
                            } else drag = drag.coerceIn(-step * .6f, step * .6f)
                        }
                    }
                }
        ) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            // Printable half-width: inside the 3 dp rim and the knurls, with a margin; the drum turns marks away up
            // to 1.25 rad, as the ruler's drum.
            val half = cx - (3.dp + knurl + 4.dp).toPx()
            val radius = half / kotlin.math.sin(1.25f)
            val spacing = 30.dp.toPx()
            val offset = if (dragging) drag.coerceIn(-spacing, spacing) else 0f
            PHOTO_EXPOSURE_MODES.forEachIndexed { i, (mode, letter) ->
                val along = (i - selectedIndex) * spacing + offset
                val angle = along / radius
                if (abs(angle) > 1.25f) return@forEachIndexed
                val x = cx + radius * kotlin.math.sin(angle)
                val depth = kotlin.math.cos(angle)
                val on = i == selectedIndex
                val usable = enabled && mode in supported
                val style = TextStyle(
                    fontFamily = X14uFont,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    fontSize = (if (on) lit else plain) * (.7f + .3f * depth)
                )
                val layout = measurer.measure(letter, style)
                val w = layout.size.width / 2f
                if (abs(x - cx) + w > half) return@forEachIndexed
                val color = when {
                    on && !dragging -> CaptureColors.Accent
                    usable -> ClassicColors.Engraved
                    else -> Color.White.copy(alpha = .3f)
                }
                val turn = if (orientation == Orientation.Landscape) DeviceLandscapeSide.turnDegrees else 0f
                rotate(turn, Offset(x, cy)) {
                    drawText(layout, color = color.copy(alpha = color.alpha * depth.coerceIn(.3f, 1f)),
                        topLeft = Offset(x - w, cy - layout.size.height / 2f))
                }
            }
            // Index marks at the centre, top and bottom (the accent, as the ruler's needle).
            val mark = 5.dp.toPx()
            val inset = 5.dp.toPx()
            drawLine(CaptureColors.Accent, Offset(cx, inset), Offset(cx, inset + mark), 1.5.dp.toPx())
            drawLine(CaptureColors.Accent, Offset(cx, size.height - inset - mark), Offset(cx, size.height - inset), 1.5.dp.toPx())
        }
    }
}

// ---- Editors ---------------------------------------------------------------------------------------------------

private fun numberOf(id: String): Double? = id.substringAfter(':', "").toDoubleOrNull()

/** Standard 1/3-stop ISO values. */
private val THIRD_STOP_ISO = listOf(
    25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200,
    4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600, 32000, 40000, 51200, 64000, 80000, 102400, 204800,
    409600
)

/**
 * The ruler's stops for a camera axis, as candidate indexes: shutter on its 1/3 stops, ISO on the standard 1/3-stop
 * values (nearest camera value each), EV and video shutter angles as they are.
 */
private fun rulerStops(parameter: ExposureParameter, capability: DiscreteExposureCapability): List<Int> {
    val candidates = capability.candidates
    return when (parameter) {
        ExposureParameter.Shutter -> {
            val thirds = candidates.indices.filter { candidates[it].id in capability.magneticSnapAnchorIds }
            thirds.ifEmpty { candidates.indices.toList() }
        }
        ExposureParameter.Iso -> {
            val values = candidates.map { numberOf(it.id) }
            if (values.any { it == null }) return candidates.indices.toList()
            val min = values.first()!!
            val max = values.last()!!
            val wanted = (listOf(min) + THIRD_STOP_ISO.map { it.toDouble() }.filter { it > min * 1.05 && it < max / 1.05 } + listOf(max))
            wanted.map { w -> values.indices.minBy { abs(ln(values[it]!! / w)) } }.distinct()
        }
        ExposureParameter.Ev -> candidates.indices.toList()
    }
}

private fun exposureEditor(
    key: String,
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    options: LensOptionsQuickState?,
    recordingLock: Boolean,
    onQuickEvent: (CaptureQuickEvent) -> Unit,
    wbTint: Boolean = false,
    onToggleWbTint: () -> Unit = {},
    onMfTouch: () -> Unit = {},
    /** Recording video: the aperture ruler stays live between camera-0 stops (no new session). */
    apertureLive: Boolean = false,
    /** Settings: the ruler's f/2 is camera 2's (ApertureSettings). */
    f2OwnCamera: Boolean = false
): X14uEditor = when (key) {
    "ev" -> exposureRuler(ExposureParameter.Ev, state, dispatch)
    "ss" -> exposureRuler(ExposureParameter.Shutter, state, dispatch)
    "iso" -> exposureRuler(ExposureParameter.Iso, state, dispatch)
    "f" -> {
        val row = apertureRow(options)
        if (row < 0 || options == null) X14uEditor.Message("Fixed aperture on this lens")
        else {
            val option = options.options[row]
            val labels = option.choices.map { it.label.trim() }
            val pick = options.picks.getOrElse(row) { option.selected }
            val select = { i: Int -> if (i != option.selected) onQuickEvent(CaptureQuickEvent.SelectLensOption(options.lensId, row, i)) }
            // X14U (Dec 2): with the 1/3-stop row the stops are a ruler (camera-0 stops apply at once, no restart). Its f/2
            // is camera 0's "f/2.0", or camera 2's "f/2" with Settings → Capture → "f/2 on its own camera" (moving to or
            // from it then restarts the camera). The other f/2 is left off the ruler.
            val plain = labels.indexOf("f/2")
            val f20 = labels.indexOf("f/2.0")
            if (labels.size > 6 && plain >= 0 && f20 >= 0) {
                val shown = if (f2OwnCamera) plain else f20
                val hidden = if (f2OwnCamera) f20 else plain
                val stops = labels.indices.filter { it != hidden }.sortedBy { if (it == shown) f20 else it }
                val at = if (pick == hidden) shown else pick
                // Recording: only stop to stop on camera 0 (camera 2's f/2 is another camera: a switch would stop the take).
                val liveOk = apertureLive && pick != plain && !(f2OwnCamera)
                X14uEditor.Ruler(
                    count = stops.size,
                    index = stops.indexOf(at).coerceAtLeast(0),
                    valueText = labels.getOrElse(at) { "" }.let { if (it == "f/2.0") "f/2" else it },
                    label = { i -> labels[stops[i]].removePrefix("f/").let { if (it == "2.0") "2" else it } },
                    major = { true },
                    spacing = 28.dp,
                    enabled = row !in options.locked && (!recordingLock || liveOk),
                    onIndex = { new, _ -> stops.getOrNull(new)?.let(select) },
                    // X14U (Dec 14, user: every slider resets on a double tap): back to wide open.
                    onReset = { stops.firstOrNull()?.let(select) }
                )
            } else X14uEditor.Chips(
                option.choices.map { it.label },
                pick,
                enabled = row !in options.locked && !recordingLock
            ) { i -> select(i) }
        }
    }
    "wb" -> wbRuler(state, dispatch, wbTint, onToggleWbTint)
    else -> focusRuler(state, dispatch, onMfTouch)
}

private fun exposureRuler(parameter: ExposureParameter, state: CaptureUiState, dispatch: CaptureDispatch): X14uEditor {
    if (parameter == ExposureParameter.Ev && CaptureTransitions.evAdjustsRenderExposure(state)) {
        // Full Manual: EV edits the render exposure, 0.1 EV steps.
        val tenths = state.renderExposureTenths
        return X14uEditor.Ruler(
            count = 101,
            index = tenths + 50,
            valueText = renderExposureLabel(tenths),
            label = { i -> if ((i - 50) % 10 == 0) renderExposureLabel(i - 50).removeSuffix(".0") else null },
            major = { i -> (i - 50) % 5 == 0 },
            spacing = 8.dp,
            auto = tenths == 0,
            onAuto = { if (tenths != 0) dispatch(ScrubRenderExposure(-tenths)) },
            onReset = { if (tenths != 0) dispatch(ScrubRenderExposure(-tenths)) },
            onIndex = { new, old -> dispatch(ScrubRenderExposure(new - old)) }
        )
    }
    val capability = state.capabilities.capabilityFor(parameter)
    val candidates = capability.candidates
    val requestedId = state.requestedCandidateIdFor(parameter)
    val mode = state.exposureControl.mode
    val supported = state.capabilities.supportedExposureModes
    val isEv = parameter == ExposureParameter.Ev
    val locked = CaptureTransitions.isParameterLocked(state, parameter)
    val isManualMeter = isEv && mode == ExposureMode.Manual
    val interactive = !isManualMeter && (isEv || locked || CaptureTransitions.lockModeFor(parameter, mode, supported) != null)
    val applied = when (parameter) {
        ExposureParameter.Shutter -> state.exposureApplied.shutter
        ExposureParameter.Iso -> state.exposureApplied.iso
        ExposureParameter.Ev -> state.exposureApplied.evOrMeter
    }
    val seedId = if (locked || isEv) requestedId
    else applied?.sourceCandidateId?.takeIf { capability.candidate(it) != null } ?: requestedId
    val stops = rulerStops(parameter, capability)
    val seed = capability.indexOf(seedId).coerceAtLeast(0)
    val seedValue = numberOf(candidates[seed].id)
    val index = stops.indices.minByOrNull { i ->
        val v = numberOf(candidates[stops[i]].id)
        if (v != null && seedValue != null && v > 0 && seedValue > 0) abs(ln(v / seedValue)) else abs(stops[i] - seed).toDouble()
    } ?: 0
    val zeroId = if (isEv) capability.zeroEvCandidateId() else null
    val auto = if (isEv) requestedId == zeroId else !locked
    val (valueText, _) = exposureValue(parameter, state)
    val anchors = capability.fullStopAnchorIds
    val video = parameter == ExposureParameter.Shutter && state.captureMode == CaptureMode.Video
    // Video: every 4th mark (labels are wider than the 14 dp spacing), counted from 180° so it's always labelled.
    val videoLabelFrom = if (video) stops.indexOfFirst { candidates[it].id == "ssa:180" }.coerceAtLeast(0) else 0
    val labelled: (Int) -> Boolean = { i ->
        val c = candidates[stops[i]]
        when {
            video -> ((i - videoLabelFrom) % 4 + 4) % 4 == 0
            isEv -> c.id in anchors
            parameter == ExposureParameter.Iso -> numberOf(c.id)?.let { v ->
                val stopsFrom100 = ln(v / 100.0) / ln(2.0)
                abs(stopsFrom100 - stopsFrom100.roundToInt()) < .08 && stopsFrom100.roundToInt() % 2 == 0
            } == true
            else -> c.id in anchors && numberOf(c.id)?.let { ns ->
                // Every third full stop (… 1/1000, 1/125, 1/15, 1/2, 4 s …).
                val stopsFrom1s = ln(ns / 1e9) / ln(2.0)
                ((stopsFrom1s.roundToInt() % 3) + 3) % 3 == 0
            } == true
        }
    }
    val reset: () -> Unit = {
        if (isEv) {
            if (zeroId != null && requestedId != zeroId) dispatch(SetExposureCandidate(parameter, zeroId))
        } else {
            CaptureTransitions.unlockModeFor(parameter, mode, supported)?.let { dispatch(SetExposureMode(it)) }
        }
    }
    return X14uEditor.Ruler(
        count = stops.size,
        index = index,
        valueText = valueText,
        label = { i -> if (labelled(i)) candidates[stops[i]].displayLabel else null },
        major = { i -> candidates[stops[i]].id in anchors },
        accent = { i -> candidates[stops[i]].id in capability.accentIds },
        valueAccent = parameter == ExposureParameter.Iso && isoGain(state),
        spacing = when (parameter) {
            ExposureParameter.Iso -> 12.dp
            ExposureParameter.Shutter -> if (video) 14.dp else 8.5.dp
            ExposureParameter.Ev -> 10.dp
        },
        enabled = interactive,
        auto = auto,
        // X14U (Dec 2): A is a toggle for shutter and ISO. Lit (auto), a tap locks the value the camera runs now
        // (manual for that parameter, as dragging would, without a jump); unlit, a tap goes back to auto.
        onAuto = {
            val lockMode = if (!isEv && auto) CaptureTransitions.lockModeFor(parameter, mode, supported) else null
            if (lockMode != null) {
                dispatch(SetExposureMode(lockMode))
                val current = applied?.sourceCandidateId?.takeIf { capability.candidate(it) != null }
                    ?: candidates.getOrNull(stops.getOrElse(index) { seed })?.id
                current?.let { dispatch(SetExposureCandidate(parameter, it)) }
            } else reset()
        },
        onReset = reset,
        onDragStart = {
            if (!isEv && !locked) CaptureTransitions.lockModeFor(parameter, mode, supported)?.let { dispatch(SetExposureMode(it)) }
        },
        onIndex = { new, _ -> dispatch(SetExposureCandidate(parameter, candidates[stops[new]].id)) }
    )
}

/** X14U (Dec 21): a tint with its direction, "−18 G" / "+12 M" / "0" ([compact]: "−18G", for the readout). */
internal fun wbTintText(tint: Int, compact: Boolean = false): String {
    val gap = if (compact) "" else " "
    return when {
        tint > 0 -> "+$tint${gap}M"
        tint < 0 -> "\u2212${-tint}${gap}G"
        else -> "0"
    }
}

/** X14U (Dec 25): amber–blue with its direction, "+12 A" / "−18 B" / "0", as [wbTintText]. */
private fun wbAmberBlueText(ab: Int): String = when {
    ab > 0 -> "+$ab A"
    ab < 0 -> "\u2212${-ab} B"
    else -> "0"
}

/**
 * X14U (Dec 25, user): auto WB's shift for the readout and profiles, null for none: "−5G", "+4A". With both parts the
 * signs go ("5G 4A"), so it fits under the Kelvin; the letters give the direction.
 */
internal fun wbShiftText(mg: Int, ab: Int): String? = when {
    mg == 0 && ab == 0 -> null
    ab == 0 -> wbTintText(mg, compact = true)
    mg == 0 -> wbAmberBlueText(ab).replace(" ", "")
    else -> "${abs(mg)}${if (mg > 0) "M" else "G"} ${abs(ab)}${if (ab > 0) "A" else "B"}"
}

/** X14U (Dec 25): which part of auto WB's shift the ruler sets, MG or AB (MG again once the WB ruler closes). */
private object WbShiftAxis {
    var amberBlue by mutableStateOf(false)
}

/** X14U (Dec 25, user's mockup): TINT while WB is on auto or a preset: a shift on top of it, WB stays on auto. */
private fun wbShiftRuler(
    state: CaptureUiState, dispatch: CaptureDispatch, switch: List<String>, onSwitch: (Int) -> Unit
): X14uEditor {
    val min = WhiteBalanceMode.TINT_MIN
    val amberBlue = WbShiftAxis.amberBlue
    val mg = state.whiteBalanceShiftMg
    val ab = state.whiteBalanceShiftAb
    val value = if (amberBlue) ab else mg
    val text: (Int) -> String = { if (amberBlue) wbAmberBlueText(it) else wbTintText(it) }
    val set: (Int) -> Unit = { dispatch(if (amberBlue) SetWhiteBalanceShift(mg, it) else SetWhiteBalanceShift(it, ab)) }
    return X14uEditor.Ruler(
        count = WhiteBalanceMode.TINT_MAX - min + 1,
        index = (value - min).coerceIn(0, WhiteBalanceMode.TINT_MAX - min),
        valueText = text(value),
        label = { i -> (min + i).takeIf { it % 10 == 0 }?.let(text) },
        major = { i -> (min + i) % 10 == 0 },
        spacing = 8.dp,
        auto = value == 0,
        onAuto = { if (value != 0) set(0) },
        onReset = { if (value != 0) set(0) },
        switchLabels = switch,
        switchSelected = 1,
        onSwitch = onSwitch,
        axisLabels = listOf("MG", "AB"),
        axisSelected = if (amberBlue) 1 else 0,
        onAxis = { WbShiftAxis.amberBlue = it == 1 },
        onIndex = { new, _ -> set(min + new) }
    )
}

/**
 * X14U (Dec 21, user): which parts of a manual white balance were set by hand: those that moved away from what auto
 * white balance showed when WB went manual. Without that reading (a restored WB) the Kelvin counts as set, the tint
 * when it isn't 0.
 */
internal fun wbSetByHand(state: CaptureUiState): Pair<Boolean, Boolean> {
    if (!CaptureTransitions.isWhiteBalanceLocked(state)) return false to false
    val mT = state.whiteBalanceMeasuredTemperatureK
    val mTint = state.whiteBalanceMeasuredTint
    return (mT == null || state.whiteBalanceTemperatureK != mT) to
        (if (mTint == null) state.whiteBalanceTint != 0 else state.whiteBalanceTint != mTint)
}

/**
 * White balance ruler. X14U (Dec 21, user): WB and TINT stacked at the right choose what it sets; A acts on that
 * one. WB's A is auto white balance (temperature and tint together: the camera can't measure one while the other is
 * held). TINT's A puts back the tint auto WB had measured when WB went manual, keeping the Kelvin.
 */
private fun wbRuler(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    tintMode: Boolean = false,
    onToggleTint: () -> Unit = {},
    /** Night (Dec 10): no A button; white balance is always set by hand there. */
    allowAuto: Boolean = true
): X14uEditor {
    val locked = CaptureTransitions.isWhiteBalanceLocked(state)
    val temp = state.whiteBalanceTemperatureK
    val tint = state.whiteBalanceTint
    val min = WhiteBalanceMode.TEMP_MIN_K
    val switch = listOf("WB", "TINT")
    val onSwitch: (Int) -> Unit = { i -> if ((i == 1) != tintMode) onToggleTint() }
    // Dec 25 (user): on auto or a preset TINT shifts it instead of going manual.
    if (tintMode && allowAuto && !locked) return wbShiftRuler(state, dispatch, switch, onSwitch)
    if (tintMode) {
        val tMin = WhiteBalanceMode.TINT_MIN
        val measured = state.whiteBalanceMeasuredTint
        return X14uEditor.Ruler(
            count = WhiteBalanceMode.TINT_MAX - tMin + 1,
            index = (tint - tMin).coerceIn(0, WhiteBalanceMode.TINT_MAX - tMin),
            valueText = if (locked) wbTintText(tint)
                else state.autoWhiteBalanceTint?.let { "auto ${wbTintText(it)}" } ?: "auto",
            label = { i -> (tMin + i).takeIf { it % 25 == 0 }?.let { v -> wbTintText(v) } },
            major = { i -> (tMin + i) % 10 == 0 },
            spacing = 8.dp,
            enabled = state.capabilities.manualWhiteBalanceSupported,
            auto = if (allowAuto) !locked || tint == (measured ?: 0) else null,
            onAuto = { if (locked) dispatch(SetWhiteBalanceTempTint(temp, measured ?: 0)) },
            // Double-tap: tint back to 0, Kelvin kept.
            onReset = { if (locked) dispatch(SetWhiteBalanceTempTint(temp, 0)) },
            switchLabels = switch,
            switchSelected = 1,
            onSwitch = onSwitch,
            onDragStart = { if (!locked) dispatch(LockWhiteBalance(temp, tint)) },
            onIndex = { new, _ -> dispatch(SetWhiteBalanceTempTint(temp, tMin + new)) }
        )
    }
    // Going manual from auto starts at what is on screen, its shift included (Dec 25).
    val (fromTemp, fromTint) = if (locked || !allowAuto) temp to tint else CaptureTransitions.shiftedWhiteBalance(state)
    return X14uEditor.Ruler(
        count = (WhiteBalanceMode.TEMP_MAX_K - min) / 100 + 1,
        index = ((fromTemp - min) / 100f).roundToInt(),
        valueText = if (locked) "${temp}K"
            else state.autoWhiteBalanceTemperatureK?.let { "AWB ${(it / 10f).roundToInt() * 10}K" } ?: "AWB",
        label = { i -> (min + i * 100).takeIf { it % 2000 == 0 }?.let { "${it}K" } },
        major = { i -> (min + i * 100) % 1000 == 0 },
        spacing = 8.dp,
        enabled = state.capabilities.manualWhiteBalanceSupported,
        auto = if (allowAuto) !locked else null,
        onAuto = { if (locked) dispatch(SetWhiteBalanceMode(WhiteBalanceMode.Auto)) },
        // Double-tap: Kelvin back to 5200K, tint kept.
        onReset = { if (locked) dispatch(SetWhiteBalanceTempTint(WhiteBalanceMode.TEMP_DEFAULT_K, tint)) else Unit },
        switchLabels = switch,
        switchSelected = 0,
        onSwitch = onSwitch,
        onDragStart = { if (!locked) dispatch(LockWhiteBalance(fromTemp, fromTint)) },
        onIndex = { new, _ -> dispatch(SetWhiteBalanceTempTint(min + new * 100, fromTint)) }
    )
}

/**
 * Night's white balance (Dec 10, user): never auto (the camera's AWB wanders in the dark: the Dec 10 wall test came out
 * orange, then neutral a minute later). Presets by situation over the Kelvin ruler; the last value is Night's own
 * (mode memory), Dark sky the first time.
 */
internal val NIGHT_WB_PRESETS = listOf("Dark sky" to 4200, "Pollution" to 3500, "Moonlight" to 4700, "Daylight" to 5300)
internal const val NIGHT_WB_DEFAULT_K = 4200

private fun nightWbEditor(
    state: CaptureUiState, dispatch: CaptureDispatch, tintMode: Boolean, onToggleTint: () -> Unit
): X14uEditor {
    val locked = CaptureTransitions.isWhiteBalanceLocked(state)
    val temp = state.whiteBalanceTemperatureK
    val tint = state.whiteBalanceTint
    val picked = if (locked) NIGHT_WB_PRESETS.indexOfFirst { it.second == temp } else -1
    val chips = X14uEditor.Chips(
        NIGHT_WB_PRESETS.map { "${it.first} ${it.second}K" },
        picked,
        enabled = state.capabilities.manualWhiteBalanceSupported
    ) { i ->
        val k = NIGHT_WB_PRESETS[i].second
        if (locked) dispatch(SetWhiteBalanceTempTint(k, tint)) else dispatch(LockWhiteBalance(k, tint))
    }
    return X14uEditor.Stacked(chips, wbRuler(state, dispatch, tintMode, onToggleTint, allowAuto = false))
}

// MF ruler: 150 steps on a squared diopter scale (diopters = minimum x ((150 - i) / 150)^2), so far distances get most
// of the ruler: at 1 m a step is about 0.04 dpt (was 0.33 with 30 linear steps: 1 m was 3 steps from infinity).
private const val FOCUS_STEPS = 150

private fun focusLabel(diopters: Float): String {
    if (diopters <= .01f) return "∞"
    val m = 1f / diopters
    return if (m < 1f) "${(m * 100).roundToInt()}cm" else if (m < 10f) "%.1fm".format(m).replace(".0m", "m") else "${m.roundToInt()}m"
}

private const val PHOTO_FOCUS_KEY = "photo.focus"
private const val ZOOM_KEY = "zoom"
/** X14U (Nov 29): the merge frame-count ruler (from the shutter row's frames button). */
private const val FRAMES_KEY = "frames"

/** "2.6x", "10x". */
private fun zoomText(z: Float): String =
    if (z >= 9.95f) "${z.roundToInt()}x" else "%.1f".format(z).removeSuffix(".0").let { "${it}x" }

/** Zoom ruler: log scale from the widest lens to 10x, marks at each lens and 2x / 10x, 35 mm equivalent. */
private fun zoomRuler(zoom: Float, chain: List<Pair<String, Float>>, onZoom: (Float) -> Unit): X14uEditor {
    val lo = chain.firstOrNull()?.second ?: .5f
    val hi = com.rawr.camera.settings.model.ZoomChain.MAX_ZOOM
    val steps = 120
    val zAt: (Int) -> Float = { i -> lo * Math.pow((hi / lo).toDouble(), i / (steps - 1.0)).toFloat() }
    val indexOf: (Float) -> Int = { z ->
        (kotlin.math.ln(z / lo) / kotlin.math.ln(hi / lo) * (steps - 1)).roundToInt().coerceIn(0, steps - 1)
    }
    val marks = (chain.map { it.second } + listOf(2f, hi)).distinct()
    val markIndex = marks.associateBy { indexOf(it) }
    val lens = chain.lastOrNull { it.second <= zoom + 1e-3f }?.second ?: lo
    return X14uEditor.Ruler(
        count = steps,
        index = indexOf(zoom),
        // 35 mm equivalent: the main camera (1x) is 23 mm.
        valueText = "${zoomText(zoom)} · ${(23f * zoom).roundToInt()} mm",
        label = { i -> markIndex[i]?.let { zoomText(it) } },
        major = { i -> i in markIndex },
        spacing = 6.dp,
        onReset = { onZoom(lens) },
        onIndex = { new, _ -> onZoom(zAt(new)) }
    )
}

/** Photo: AF · AF-L · MF, with the focus ruler under them in MF. */
private fun photoFocusEditor(state: CaptureUiState, dispatch: CaptureDispatch, onMfTouch: () -> Unit = {}): X14uEditor {
    val modes = buildList {
        add(FocusMode.Af)
        add(FocusMode.AfLock)
        if (state.capabilities.manualFocus.supported) add(FocusMode.Mf)
    }
    val labels = modes.map { when (it) { FocusMode.Af -> "AF"; FocusMode.AfLock -> "AF-L"; FocusMode.Mf -> "MF" } }
    val chips = X14uEditor.Chips(labels, modes.indexOf(state.focus.mode)) { i ->
        if (modes[i] != state.focus.mode) dispatch(SetFocusMode(modes[i]))
    }
    return X14uEditor.Stacked(chips, if (state.focus.mode == FocusMode.Mf) focusRuler(state, dispatch, onMfTouch) else null)
}

private fun focusRuler(state: CaptureUiState, dispatch: CaptureDispatch, onMfTouch: () -> Unit = {}): X14uEditor {
    val capability = state.capabilities.manualFocus
    val ladder = FocusLadder.forCapability(capability)
    val minimum = capability.minimumFocusDistance
    val mode = state.focus.mode
    val seed = when {
        mode == FocusMode.Mf -> state.focus.mfNormalized
        else -> state.focus.appliedFocusDiopters?.takeIf { it.isFinite() }
            ?.let { mfNormalizedFromDiopters(it, minimum) } ?: state.focus.mfNormalized
    }
    fun far(i: Int) = (FOCUS_STEPS - i) / FOCUS_STEPS.toFloat()
    val diopters: (Int) -> Float = { i -> far(i) * far(i) * minimum }
    // The ruler index of a normalized MF value (normalized = 1 - diopters / minimum).
    fun indexOf(normalized: Float) =
        (FOCUS_STEPS * (1f - kotlin.math.sqrt((1f - normalized).coerceIn(0f, 1f)))).roundToInt().coerceIn(0, FOCUS_STEPS)
    // Label the steps nearest 10 cm … 5 m (when the lens reaches them).
    val labelled = if (minimum > 0f && capability.distanceReadoutTrustworthy) {
        listOf(.1f, .2f, .3f, .5f, 1f, 2f, 5f).filter { 1f / it <= minimum }.map { m ->
            (0..FOCUS_STEPS).minBy { abs(diopters(it) - 1f / m) }
        }.toSet()
    } else emptySet()
    val toAf: () -> Unit = { if (mode != FocusMode.Af) dispatch(SetFocusMode(FocusMode.Af)) }
    return X14uEditor.Ruler(
        count = FOCUS_STEPS + 1,
        index = indexOf(seed),
        valueText = when (mode) { FocusMode.Mf -> state.focusDistanceLabel(); FocusMode.AfLock -> "AF-L"; else -> "AF" },
        label = { i -> if (i in labelled) focusLabel(diopters(i)) else null },
        major = { i -> i in labelled || i == FOCUS_STEPS },
        spacing = 6.dp,
        enabled = ladder != null,
        auto = mode == FocusMode.Af,
        // X14U (Nov 29): A in AF locks focus where it is (AF-L, no new scan); in AF-L or MF it goes back to AF.
        onAuto = { if (mode == FocusMode.Af) dispatch(com.rawr.camera.architecture.LockFocusInPlace) else toAf() },
        onReset = toAf,
        endIcons = true,
        onDragStart = {
            onMfTouch()
            if (mode != FocusMode.Mf) dispatch(SetManualFocus(seed.coerceIn(0f, 1f)))
        },
        onIndex = { new, _ ->
            onMfTouch()
            dispatch(SetManualFocus(1f - far(new) * far(new)))
        }
    )
}

/**
 * Night sky plans' focus ruler (Dec 18, user): only the range stars need, about 1 m … 5 m on the X14U's 1x (its scale
 * reads true infinity at ~1.6 m), linear in dioptres, 0.005 D a step (the sharp zone is about ±0.07 D: ~28 steps).
 * No AF (A) in Night. A double tap goes back to the first-time focus (1.6 m on the X14U).
 */
private fun nightFocusRuler(state: CaptureUiState, askedD: Float, onFocus: (Float) -> Unit): X14uEditor {
    val lens = state.selectedLensId
    val (near, far) = com.rawr.camera.night.NightSettings.nightFocusRange(lens)
    val steps = ((near - far) / NIGHT_RULER_STEP_D).roundToInt().coerceAtLeast(1)
    val dAt: (Int) -> Float = { i -> near - (near - far) * i / steps }
    val indexOf: (Float) -> Int = { d -> ((near - d) / (near - far) * steps).roundToInt().coerceIn(0, steps) }
    val marks = listOf(1f, 1.6f, 2f, 3f, 5f).map { 1f / it }.filter { it in far..near }.associateBy { indexOf(it) }
    return X14uEditor.Ruler(
        count = steps + 1,
        index = indexOf(askedD),
        valueText = "★ " + nightFocusLabel(askedD),
        label = { i -> marks[i]?.let { d -> "%.1f".format(java.util.Locale.ROOT, 1f / d).removeSuffix(".0") + if (i == 0 || i == steps) " m" else "" } },
        major = { i -> i in marks || i == 0 || i == steps },
        spacing = 6.dp,
        enabled = state.capabilities.manualFocus.supported,
        onReset = { onFocus(com.rawr.camera.night.NightSettings.defaultNightFocus(lens).coerceIn(far, near)) },
        onIndex = { new, _ -> onFocus(dAt(new)) }
    )
}

private fun highlightEditor(key: String, quick: ViewfinderQuickState, onQuickEvent: (CaptureQuickEvent) -> Unit): X14uEditor {
    val hl = quick.highlight
    return if (key == "hl.method") {
        X14uEditor.Chips(listOf("Off", "Propagation", "Inpaint Opposed"), hl.mode.ordinal, enabled = !quick.locked) { i ->
            onQuickEvent(CaptureQuickEvent.SetHighlightMode(HighlightQuickMode.entries[i]))
        }
    } else {
        X14uEditor.Ruler(
            count = 61,
            index = (hl.compression / 5f).roundToInt().coerceIn(0, 60),
            valueText = hl.compression.roundToInt().toString(),
            label = { i -> if (i % 10 == 0) "${i * 5}" else null },
            major = { i -> i % 5 == 0 },
            spacing = 9.dp,
            enabled = hl.mode != HighlightQuickMode.Off && !quick.locked,
            onReset = { onQuickEvent(CaptureQuickEvent.SetHighlightCompression(hl.compressionDefault)) },
            onIndex = { new, _ -> onQuickEvent(CaptureQuickEvent.SetHighlightCompression(new * 5f)) }
        )
    }
}

/** The right (exposure) menu's tabs (Dec 22, user's mockup). */
/** Merge frame counts My panel offers (the ruler by the shutter has every one). */
private val MY_PANEL_FRAMES = listOf(2, 4, 6, 8, 12, 16, 20, 24, 30)

private val AE_TABS = listOf("AE", "LOW LIGHT", "DETAIL")

private fun aeCells(
    quick: ViewfinderQuickState,
    faceExposure: Boolean,
    tab: String = AE_TABS.first(),
    v: com.rawr.camera.settings.model.SettingsValues? = null,
    video: Boolean = false
): List<X14uCell> {
    val ae = quick.rawrAe
    val on = ae.enabled
    return when (tab) {
        // How Rawr AE behaves in the dark.
        "LOW LIGHT" -> listOf(
            X14uCell("ae.night", ae.nightLook.label, "NIGHT", enabled = on),
            // Dec 15: per lens; Auto shows the lens's own value.
            X14uCell("ae.slowest", ae.maxShutterFor(quick.lensId).labelOn(quick.lensId).removePrefix("Auto (").removeSuffix(")"),
                "SLOWEST", enabled = on),
            X14uCell("ae.gain", ae.digitalGain.label, "GAIN", enabled = on)
        )
        // JPEG sharpening and denoise (photo); video has its own denoise only.
        "DETAIL" -> if (v == null) emptyList() else if (video) listOf(
            X14uCell("detail.noise", if (v.videoDenoiseEnabled) "On" else "Off", "NOISE", changed = v.videoDenoiseEnabled)
        ) else {
            // Defaults (SettingsValues): sharpening on at Low, fine detail off, denoise off.
            val sharpen = if (v.photoCaptureSharpeningEnabled) v.photoCaptureSharpeningLevel.label else "Off"
            val noise = v.photoDenoise is com.rawr.camera.settings.model.DenoiseConfig.Wavelet
            listOf(
                X14uCell("detail.sharpen", sharpen, "SHARPEN", changed = !v.photoCaptureSharpeningEnabled ||
                    v.photoCaptureSharpeningLevel != com.rawr.camera.settings.model.CaptureSharpeningLevel.Low),
                X14uCell("detail.fine", if (v.photoCaptureSharpeningFineDetail) "On" else "Off", "FINE",
                    changed = v.photoCaptureSharpeningFineDetail, enabled = v.photoCaptureSharpeningEnabled),
                X14uCell("detail.noise", if (noise) "On" else "Off", "NOISE", changed = noise, groupStart = true)
            )
        }
        else -> listOfNotNull(
            X14uCell("ae", if (on) "Rawr" else "Device", "AE", changed = on),
            // Expose for faces (Nov 17, also in Settings → Capture): either AE meters the main face when one is seen.
            // X14U (Dec 21, user): linked to Settings → Face Detection (off there = Off here).
            X14uCell("ae.faces", if (faceExposure && quick.faceDetection) "On" else "Off", "FACES"),
            X14uCell("ae.metering", ae.metering.label, "METER", enabled = on),
            X14uCell("ae.balance", ae.balance.label.replace("Balanced", "Bal."), "BALANCE", enabled = on),
            // Dynamic range (Settings > Image), the other half of protecting highlights; Rextone's looks do it instead.
            v?.takeIf { !it.lookEngineEnabled }?.let { s ->
                val label = drLabel(s, video)
                X14uCell("ae.dr", label, "DR", changed = label != com.rawr.camera.settings.model.AutoKeyExposure.Medium.label)
            }
        )
    }
}

/** DR as one choice: Off, the three global strengths, Local (photo only). */
private fun drOptions(video: Boolean): List<String> =
    listOf("Off") + com.rawr.camera.settings.model.globalDynamicRangeStrengths.map { it.label } + if (video) emptyList() else listOf("Local")

private fun drLabel(v: com.rawr.camera.settings.model.SettingsValues, video: Boolean): String =
    if (video) v.videoAutoKeyExposure.label
    else when (v.photoDynamicRange()) {
        com.rawr.camera.settings.model.DynamicRangeMethod.Off -> "Off"
        com.rawr.camera.settings.model.DynamicRangeMethod.Local -> "Local"
        com.rawr.camera.settings.model.DynamicRangeMethod.Global -> v.autoKeyExposure.label
    }

/** The right menu's DR and DETAIL editors: straight edits of the Settings values. */
private fun detailEditor(
    key: String,
    v: com.rawr.camera.settings.model.SettingsValues,
    video: Boolean,
    enabled: Boolean,
    edit: ((com.rawr.camera.settings.model.SettingsValues) -> com.rawr.camera.settings.model.SettingsValues) -> Unit
): X14uEditor = when (key) {
    "ae.dr" -> {
        val options = drOptions(video)
        X14uEditor.Chips(options, options.indexOf(drLabel(v, video)).coerceAtLeast(0), enabled) { i ->
            val strengths = com.rawr.camera.settings.model.globalDynamicRangeStrengths
            edit { s ->
                when {
                    video -> s.copy(videoAutoKeyExposure = if (i == 0) com.rawr.camera.settings.model.AutoKeyExposure.Off else strengths[i - 1])
                    i == 0 -> s.copy(photoToneMapping = com.rawr.camera.settings.model.PhotoToneMapping.Adaptive,
                        autoKeyExposure = com.rawr.camera.settings.model.AutoKeyExposure.Off)
                    i <= strengths.size -> s.copy(photoToneMapping = com.rawr.camera.settings.model.PhotoToneMapping.Adaptive,
                        autoKeyExposure = strengths[i - 1])
                    else -> s.copy(photoToneMapping = com.rawr.camera.settings.model.PhotoToneMapping.Local)
                }
            }
        }
    }
    "detail.sharpen" -> {
        val levels = com.rawr.camera.settings.model.CaptureSharpeningLevel.entries
        val at = if (v.photoCaptureSharpeningEnabled) levels.indexOf(v.photoCaptureSharpeningLevel) + 1 else 0
        X14uEditor.Chips(listOf("Off") + levels.map { it.label }, at, enabled) { i ->
            edit { s -> if (i == 0) s.copy(photoCaptureSharpeningEnabled = false)
                else s.copy(photoCaptureSharpeningEnabled = true, photoCaptureSharpeningLevel = levels[i - 1]) }
        }
    }
    "detail.fine" -> if (!v.photoCaptureSharpeningEnabled) X14uEditor.Message("Fine detail needs sharpening on")
        else X14uEditor.Chips(listOf("Off", "On"), if (v.photoCaptureSharpeningFineDetail) 1 else 0, enabled) { i ->
            edit { s -> s.copy(photoCaptureSharpeningFineDetail = i == 1) }
        }
    else -> {
        val on = if (video) v.videoDenoiseEnabled else v.photoDenoise is com.rawr.camera.settings.model.DenoiseConfig.Wavelet
        X14uEditor.Chips(listOf("Off", "On"), if (on) 1 else 0, enabled) { i ->
            edit { s -> if (video) s.copy(videoDenoiseEnabled = i == 1)
                else s.copy(photoDenoise = s.photoDenoise.withMaster(i == 1)) }
        }
    }
}

private fun aeEditor(key: String, quick: ViewfinderQuickState, onQuickEvent: (CaptureQuickEvent) -> Unit): X14uEditor {
    val ae = quick.rawrAe
    val enabled = !quick.locked
    return when (key) {
        "ae.metering" -> X14uEditor.Chips(RawrMetering.entries.map { it.label }, ae.metering.ordinal, enabled) {
            onQuickEvent(CaptureQuickEvent.SetMetering(RawrMetering.entries[it]))
        }
        "ae.night" -> X14uEditor.Chips(RawrNightLook.entries.map { it.label }, ae.nightLook.ordinal, enabled) { i ->
            onQuickEvent(CaptureQuickEvent.SetRawrAeOption { it.copy(nightLook = RawrNightLook.entries[i]) })
        }
        "ae.balance" -> X14uEditor.Chips(
            // Dec 25: "Bal." as on the cell, so all five fit without scrolling.
            RawrBalance.entries.map { it.label.replace("Balanced", "Bal.") }, ae.balance.ordinal, enabled
        ) { i ->
            onQuickEvent(CaptureQuickEvent.SetRawrAeOption { it.copy(balance = RawrBalance.entries[i]) })
        }
        "ae.slowest" -> X14uEditor.Chips(
            RawrMaxShutter.entries.map { it.labelOn(quick.lensId) }, ae.maxShutterFor(quick.lensId).ordinal, enabled
        ) { i ->
            onQuickEvent(CaptureQuickEvent.SetRawrAeOption { it.withMaxShutter(quick.lensId, RawrMaxShutter.entries[i]) })
        }
        "ae.faces" -> {
            val faces = com.rawr.camera.settings.model.FaceSettings.values.value
            // On also turns Face Detection back on; Off leaves detection (and Focus on Faces) alone.
            X14uEditor.Chips(listOf("Off", "On"), if (faces.exposure && quick.faceDetection) 1 else 0, enabled) { i ->
                com.rawr.camera.settings.model.FaceSettings.update(faces.copy(exposure = i == 1))
                if (i == 1 && !quick.faceDetection) onQuickEvent(CaptureQuickEvent.SetFaceDetection(true))
            }
        }
        "ae.gain" -> X14uEditor.Chips(RawrDigitalGain.entries.map { it.label }, ae.digitalGain.ordinal, enabled) { i ->
            onQuickEvent(CaptureQuickEvent.SetRawrAeOption { it.copy(digitalGain = RawrDigitalGain.entries[i]) })
        }
        else -> X14uEditor.Chips(listOf("Device AE", "Rawr AE"), if (ae.enabled) 1 else 0, enabled) {
            if ((it == 1) != ae.enabled) onQuickEvent(CaptureQuickEvent.ToggleRawrAe)
        }
    }
}

// ---- Tone / AgX / film controls (one structure: FilmSimQuickState sections) ------------------------------------

internal class ConfigActions(
    val set: (String, Float) -> Unit,
    val reset: (String) -> Unit,
    val discrete: (String, Int) -> Unit = { _, _ -> },
    val flag: (String, Boolean) -> Unit = { _, _ -> }
)

/** The regular profile tone controls in the film-strip structure. */
private fun toneStripState(state: CaptureUiState): FilmSimQuickState {
    val params = TonemapCatalog.all.associate { d ->
        val value = if (d.param == null) state.renderExposureTenths / 10f else TonemapCatalog.valueOf(state, d.param).toFloat()
        d.jsonKey to FilmSimQuickParam(
            key = d.jsonKey, shortLabel = d.shortLabel, value = value, defaultValue = d.defaultValue,
            minimum = d.minimum, maximum = d.maximum, step = d.step, decimals = d.decimals,
            displayValue = if (d.param == null) renderExposureLabel(state.renderExposureTenths)
            else formatFilmStripValue(value, d.minimum, d.decimals),
            isDefault = value == d.defaultValue
        )
    }
    val groups = TonemapCatalog.all.groupBy { it.group }.map { (group, items) ->
        FilmSimQuickSubsection(group.name, group.name, items.map { FilmStripItem.Numeric(it.jsonKey) })
    }
    return FilmSimQuickState("Tone", null, false, sections = listOf(FilmSimQuickSection("tone", "TONE", groups)), params = params)
}

private fun toneActions(state: CaptureUiState, dispatch: CaptureDispatch) = ConfigActions(
    set = { key, value ->
        val d = TonemapCatalog.all.first { it.jsonKey == key }
        if (d.param == null) dispatch(SetRenderExposureTenths(com.rawr.camera.model.renderExposureTenthsOf(value)))
        else {
            val delta = value.roundToInt() - TonemapCatalog.valueOf(state, d.param)
            if (delta != 0) dispatch(ScrubTone(d.param, delta))
        }
    },
    reset = { key ->
        val d = TonemapCatalog.all.first { it.jsonKey == key }
        if (d.param == null) dispatch(SetRenderExposureTenths(0))
        else {
            val delta = d.defaultValue.roundToInt() - TonemapCatalog.valueOf(state, d.param)
            if (delta != 0) dispatch(ScrubTone(d.param, delta))
        }
    }
)

private fun agxActions(dispatch: CaptureDispatch) = ConfigActions(
    set = { key, value -> dispatchAgx(dispatch, key, value) },
    reset = { key -> dispatchAgx(dispatch, key, null) }
)

internal fun filmActions(onFilmEvent: (CaptureFilmEvent) -> Unit) = ConfigActions(
    set = { key, value ->
        onFilmEvent(CaptureFilmEvent.ScrubNumeric(com.rawr.camera.settings.model.FilmSimNumericParameter.valueOf(key), value))
    },
    reset = { key ->
        onFilmEvent(CaptureFilmEvent.ResetNumeric(com.rawr.camera.settings.model.FilmSimNumericParameter.valueOf(key)))
    },
    discrete = { key, index ->
        onFilmEvent(CaptureFilmEvent.ScrubDiscrete(com.rawr.camera.settings.model.FilmSimDiscreteField.valueOf(key), index))
    },
    flag = { key, enabled ->
        onFilmEvent(CaptureFilmEvent.SetFlag(com.rawr.camera.settings.model.FilmSimFlag.valueOf(key), enabled))
    }
)

private fun configCells(q: FilmSimQuickState): List<X14uCell> = buildList {
    q.sections.forEachIndexed { s, section ->
        section.items.forEachIndexed { i, item ->
            val start = i == 0 && (s > 0 || isNotEmpty())
            when (item) {
                is FilmStripItem.Numeric -> q.params[item.key]?.let {
                    add(X14uCell(item.key, it.displayValue, it.shortLabel, changed = !it.isDefault, groupStart = start))
                }
                is FilmStripItem.Discrete -> q.discretes[item.key]?.let {
                    add(X14uCell(item.key, it.displayValue, it.shortLabel, groupStart = start))
                }
                is FilmStripItem.Flag -> q.flags[item.key]?.let {
                    add(X14uCell(item.key, if (it.enabled) "On" else "Off", it.shortLabel, changed = it.enabled, groupStart = start))
                }
            }
        }
    }
}

// ---- Film settings by section (Nov 26) -------------------------------------------------------------------------
// The row holds one cell per section (FILM, DIR, PRINT, FILTERS, DIFFUSION, GRAIN, HALATION, SCANNER, OUTPUT); the
// slot holds that section's settings as chips (an effect's switch first) over the chosen setting's ruler / choices.
// While an effect is off its settings are dimmed; picking one turns the effect on.

/** Effect switches: each governs the settings after it in its section (until the next switch). */
internal val FilmMasterFlags = setOf(
    "GrainEnabled", "HalationEnabled", "ScannerEnabled", "CameraDiffusionEnabled", "PrintDiffusionEnabled"
)
private const val FILM_SECTION_PREFIX = "sec:"
private val FilmSectionShortLabels = mapOf("diffusion" to "DIFFUS.", "halation" to "HALAT.", "scanner" to "SCAN")

internal fun FilmStripItem.itemKey(): String = when (this) {
    is FilmStripItem.Numeric -> key
    is FilmStripItem.Discrete -> key
    is FilmStripItem.Flag -> key
}

/** The section's items, each with the switch that governs it (null: none, or it is a switch). */
internal fun filmSectionItems(section: com.rawr.camera.model.FilmSimQuickSection): List<Pair<FilmStripItem, String?>> {
    var master: String? = null
    return section.items.map { item ->
        if (item is FilmStripItem.Flag && item.key in FilmMasterFlags) {
            master = item.key
            item to null
        } else item to master
    }
}

internal fun filmItemValue(q: FilmSimQuickState, item: FilmStripItem): String? = when (item) {
    is FilmStripItem.Numeric -> q.params[item.key]?.displayValue
    is FilmStripItem.Discrete -> q.discretes[item.key]?.displayValue
    is FilmStripItem.Flag -> q.flags[item.key]?.let { if (it.enabled) "On" else "Off" }
}

internal fun filmItemLabel(q: FilmSimQuickState, item: FilmStripItem, section: com.rawr.camera.model.FilmSimQuickSection): String {
    val short = when (item) {
        is FilmStripItem.Numeric -> q.params[item.key]?.shortLabel
        is FilmStripItem.Discrete -> q.discretes[item.key]?.shortLabel
        is FilmStripItem.Flag -> q.flags[item.key]?.shortLabel
    } ?: item.itemKey()
    // A setting named like its section (grain's amount is "GRAIN") reads as its amount; the switch keeps the name.
    val named = if (short.equals(section.label, ignoreCase = true) &&
        !(item is FilmStripItem.Flag && item.key in FilmMasterFlags)) "AMOUNT" else short
    return named.lowercase().replaceFirstChar { it.uppercase() }
}

private fun filmSectionCells(q: FilmSimQuickState): List<X14uCell> = q.sections.map { section ->
    val masters = section.items.filterIsInstance<FilmStripItem.Flag>().filter { it.key in FilmMasterFlags }
    val value = when {
        masters.isNotEmpty() -> if (masters.any { q.flags[it.key]?.enabled == true }) "On" else "Off"
        section.items.all { it is FilmStripItem.Flag } -> section.items.filter { q.flags[it.itemKey()]?.enabled == true }
            .mapNotNull { q.flags[it.itemKey()]?.shortLabel }.joinToString(" ").ifEmpty { "Off" }
        else -> section.items.firstNotNullOfOrNull { filmItemValue(q, it) } ?: "—"
    }
    val changed = section.items.any { item ->
        when (item) {
            is FilmStripItem.Numeric -> q.params[item.key]?.isDefault == false
            is FilmStripItem.Flag -> item.key in FilmMasterFlags && q.flags[item.key]?.enabled == true
            else -> false
        }
    }
    X14uCell(FILM_SECTION_PREFIX + section.key, value, FilmSectionShortLabels[section.key] ?: section.label, changed = changed)
}

/** A section's editor: its settings as chips over the chosen one's ruler / choices ([chosen] null: the first setting). */
private fun filmSectionEditor(
    key: String,
    q: FilmSimQuickState,
    actions: ConfigActions,
    chosen: String?,
    onChoose: (String) -> Unit
): X14uEditor {
    val section = q.sections.firstOrNull { FILM_SECTION_PREFIX + it.key == key } ?: return X14uEditor.Message("")
    val items = filmSectionItems(section)
    if (items.isEmpty()) return X14uEditor.Message("")
    fun isMaster(item: FilmStripItem) = item is FilmStripItem.Flag && item.key in FilmMasterFlags
    val current = chosen?.takeIf { k -> items.any { it.first.itemKey() == k && !isMaster(it.first) } }
        ?: items.firstOrNull { !isMaster(it.first) }?.first?.itemKey()
    val off = { master: String? -> master != null && q.flags[master]?.enabled != true }
    val labels = items.map { (item, _) ->
        val label = filmItemLabel(q, item, section)
        val value = filmItemValue(q, item)
        if (value == null) label else "$label $value"
    }
    val top = X14uEditor.Chips(
        labels = labels,
        selected = items.indexOfFirst { it.first.itemKey() == current },
        dim = items.indices.filter { off(items[it].second) }.toSet(),
        onPick = { i ->
            val (item, master) = items[i]
            if (isMaster(item)) {
                actions.flag(item.itemKey(), q.flags[item.itemKey()]?.enabled != true)
            } else {
                if (master != null && off(master)) actions.flag(master, true)
                onChoose(item.itemKey())
            }
        }
    )
    val below = current?.let { configEditor(it, q, actions) }
    return X14uEditor.Stacked(top, below)
}

internal fun configEditor(key: String, q: FilmSimQuickState, actions: ConfigActions): X14uEditor {
    q.params[key]?.let { p ->
        val step = if (p.step > 0f) p.step else .01f
        val count = (((p.maximum - p.minimum) / step).roundToInt() + 1).coerceIn(2, 2001)
        val index = ((p.value - p.minimum) / step).roundToInt().coerceIn(0, count - 1)
        val every = when {
            count <= 21 -> 5
            count <= 61 -> 10
            count <= 201 -> 25
            else -> 100
        }
        return X14uEditor.Ruler(
            count = count,
            index = index,
            valueText = p.displayValue,
            label = { i -> if (i % every == 0) formatFilmStripValue(p.minimum + i * step, p.minimum, p.decimals) else null },
            major = { i -> i % every == 0 },
            spacing = 7.dp,
            onReset = { actions.reset(key) },
            onIndex = { new, _ -> actions.set(key, (p.minimum + new * step).coerceIn(p.minimum, p.maximum)) }
        )
    }
    q.discretes[key]?.let { d -> return X14uEditor.Chips(d.options, d.selectedIndex) { actions.discrete(key, it) } }
    q.flags[key]?.let { f -> return X14uEditor.Chips(listOf("Off", "On"), if (f.enabled) 1 else 0) { actions.flag(key, it == 1) } }
    return X14uEditor.Message("")
}

// ---- Editor views ----------------------------------------------------------------------------------------------

@Composable
internal fun X14uEditorView(editor: X14uEditor, orientation: Orientation) {
    when (editor) {
        is X14uEditor.Ruler -> Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            val classic = isClassicStyle()
            if (editor.auto != null) {
                X14uAutoButton(active = editor.auto, enabled = true, orientation = orientation, onClick = editor.onAuto)
                Spacer(Modifier.width(if (classic) 8.dp else 6.dp))
            }
            // Keyed by the scale so swapping rulers (WB Kelvin <-> tint) starts the new one fresh.
            // Classic: the ruler behind a glass window with knurled ends (the user's mockup).
            androidx.compose.runtime.key(editor.count, editor.spacing, editor.axisSelected) {
                X14uRuler(editor,
                    if (classic) Modifier.weight(1f).padding(vertical = 6.dp).classicWindow() else Modifier.weight(1f))
            }
            if (editor.axisLabels != null) {
                Spacer(Modifier.width(6.dp))
                X14uStackedSwitch(editor.axisLabels, editor.axisSelected, editor.onAxis)
            }
            if (editor.switchLabels != null) {
                Spacer(Modifier.width(6.dp))
                X14uStackedSwitch(editor.switchLabels, editor.switchSelected, editor.onSwitch)
            }
        }
        is X14uEditor.Chips -> X14uChoiceChips(editor.labels, editor.selected, editor.enabled, orientation, Modifier.fillMaxWidth(), editor.onPick, editor.dim, editor.even)
        is X14uEditor.Message -> Text(
            editor.text, fontFamily = X14uFont, fontSize = dpText(12f), color = CaptureColors.Muted,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
        )
        is X14uEditor.Stacked -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            X14uChoiceChips(editor.top.labels, editor.top.selected, editor.top.enabled, orientation,
                Modifier.fillMaxWidth().height(32.dp), editor.top.onPick, editor.top.dim)
            if (editor.below != null) Box(Modifier.fillMaxWidth().weight(1f)) { X14uEditorView(editor.below, orientation) }
        }
    }
}

/**
 * X14U (Dec 21): stacked pills (WB rail: WB over TINT), the selected one lit like a lit A button. User (Dec 21,
 * 17:07, option A of the mockup): 56 x 26 dp, 6 dp apart, label 12 sp centred; each pill takes taps over its whole
 * half of the rail's height, so a thumb landing between or beside them still counts.
 */
@Composable
private fun X14uStackedSwitch(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    val pillWidth = if (classic) 60.dp else 56.dp
    val pillHeight = if (classic) 28.dp else 26.dp
    Column(Modifier.fillMaxHeight().width(pillWidth)) {
        labels.forEachIndexed { i, label ->
            val on = i == selected
            val first = i == 0
            val last = i == labels.lastIndex
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .captureClickable(shape = androidx.compose.ui.graphics.RectangleShape) {
                        if (!on) {
                            haptics.selection()
                            onPick(i)
                        }
                    }
                    .semantics {
                        contentDescription = label
                        this.selected = on
                    },
                // The pills meet in the middle, 6 dp apart; the rest of each half is tap area.
                contentAlignment = when {
                    first && !last -> Alignment.BottomCenter
                    last && !first -> Alignment.TopCenter
                    else -> Alignment.Center
                }
            ) {
                val pill = RoundedCornerShape(50)
                Box(
                    Modifier
                        .padding(top = if (first) 0.dp else 3.dp, bottom = if (last) 0.dp else 3.dp)
                        .size(pillWidth, pillHeight)
                        .then(
                            // Classic / Bronze (Dec 21, user): brushed metal like the P / F plates, the picked one with
                            // the accent rim; Minimal keeps the tinted fill.
                            if (classic) Modifier.clip(pill)
                                .drawBehind { drawMetalPlate(Offset.Zero, size, ClassicColors.metal(0x2A)) }
                                .border(if (on) 1.5.dp else 1.dp, if (on) CaptureColors.Accent else Color.White.copy(alpha = .2f), pill)
                            else Modifier.background(
                                if (on) CaptureColors.Accent.copy(alpha = .22f) else Color.White.copy(alpha = .12f), pill)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        fontFamily = X14uFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = dpText(12f),
                        lineHeight = dpText(12f),
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                        // Centred on the glyphs, not the font's padded line box.
                        style = TextStyle(
                            platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                            lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                                androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                                androidx.compose.ui.text.style.LineHeightStyle.Trim.Both
                            )
                        ),
                        color = when {
                            on -> CaptureColors.Accent
                            classic -> ClassicColors.Engraved
                            else -> Color.White.copy(alpha = .85f)
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun X14uTextRoundButton(text: String, active: Boolean, orientation: Orientation, onClick: () -> Unit) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    Box(
        Modifier
            .size(if (classic) 44.dp else 36.dp)
            .then(
                if (classic) Modifier.drawBehind { drawMetalKnob(center, this.size.minDimension / 2f) }
                else Modifier.background(if (active) CaptureColors.Accent.copy(alpha = .22f) else Color.White.copy(alpha = .12f), CircleShape)
            )
            .captureClickable(shape = CircleShape) {
                haptics.selection()
                onClick()
            }
            .semantics { contentDescription = text },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, fontFamily = X14uFont, fontWeight = FontWeight.Medium, fontSize = dpText(if (text.length > 2) 9.5f else 12f),
            maxLines = 1, color = when {
                active -> CaptureColors.Accent
                classic -> ClassicColors.KnobText.copy(alpha = .9f)
                else -> Color.White.copy(alpha = .85f)
            }
        )
    }
}

@Composable
private fun X14uAutoButton(active: Boolean, enabled: Boolean, orientation: Orientation, onClick: () -> Unit) {
    val haptics = LocalCaptureHaptics.current
    val classic = isClassicStyle()
    // Classic: a metal "A" button beside the window, as in the user's mockup.
    Box(
        Modifier
            .size(if (classic) 44.dp else 36.dp)
            .then(
                if (classic) Modifier.drawBehind { drawMetalKnob(center, this.size.minDimension / 2f) }
                else Modifier.background(if (active) CaptureColors.Accent.copy(alpha = .22f) else Color.White.copy(alpha = .12f), CircleShape)
            )
            .captureClickable(shape = CircleShape, enabled = enabled) {
                haptics.selection()
                onClick()
            }
            .semantics { contentDescription = "Auto" },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "A",
            fontFamily = X14uFont,
            fontSize = dpText(15f),
            color = when {
                active -> CaptureColors.Accent
                classic -> ClassicColors.KnobText
                else -> Color.White
            },
            modifier = Modifier.uprightInLandscape(orientation)
        )
    }
}

@Composable
internal fun X14uChoiceChips(
    labels: List<String>,
    selected: Int,
    enabled: Boolean,
    orientation: Orientation,
    modifier: Modifier,
    onPick: (Int) -> Unit,
    dim: Set<Int> = emptySet(),
    forceEven: Boolean? = null
) {
    // Style C (user's choice): one dark track with the selected choice highlighted. Short sets share the width
    // evenly; long ones (profiles, presets) keep their own widths and scroll inside the track.
    val haptics = LocalCaptureHaptics.current
    val even = forceEven ?: (labels.size in 2..6 && labels.all { it.length <= 7 })
    val track = RoundedCornerShape(50)
    val classic = isClassicStyle()
    Box(modifier, contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .then(if (even) Modifier.fillMaxWidth() else Modifier)
                .height(36.dp)
                // Classic: the choices sit in a dark glass track with a hairline rim.
                .background(if (classic) ClassicColors.Glass else Color(0xD91C1A17), track)
                .then(if (classic) Modifier.border(.6.dp, Color.White.copy(alpha = .1f), track) else Modifier)
                .padding(3.dp)
                .then(if (even) Modifier else Modifier.horizontalScroll(rememberScrollState())),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            labels.forEachIndexed { index, label ->
                val isSelected = index == selected
                val shape = RoundedCornerShape(50)
                Box(
                    Modifier
                        // The track stays as it is in landscape (user's choice).
                        .then(if (even) Modifier.weight(1f) else Modifier.widthIn(min = 44.dp))
                        .fillMaxHeight()
                        .then(
                            if (isSelected) Modifier.background(if (classic) Color(0xFF1E1D1C) else Color(0xFF2F2A24), shape).border(1.dp, CaptureColors.Accent, shape)
                            else Modifier
                        )
                        .captureClickable(shape = shape, enabled = enabled) {
                            haptics.selection()
                            onPick(index)
                        }
                        .semantics {
                            contentDescription = label
                            role = Role.RadioButton
                            this.selected = isSelected
                        }
                        .padding(horizontal = if (even) 4.dp else 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        fontFamily = X14uFont,
                        fontSize = dpText(13f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = when {
                            !enabled -> Color.White.copy(alpha = .3f)
                            index in dim -> (if (isSelected) CaptureColors.Accent else Color.White).copy(alpha = .3f)
                            isSelected -> CaptureColors.Accent
                            else -> Color.White.copy(alpha = .8f)
                        }
                    )
                }
            }
        }
    }
}

/**
 * Stock-style ruler: the current value above the needle, faded labels on some ticks, ticks fading to the edges.
 * Drag left for higher values; a fast swipe moves several steps per step of travel. Double tap resets.
 */
@Composable
private fun X14uRuler(editor: X14uEditor.Ruler, modifier: Modifier) {
    val count = editor.count
    if (count <= 0) return
    val haptics = LocalCaptureHaptics.current
    val measurer = rememberTextMeasurer()
    var dragging by remember { mutableStateOf(false) }
    var gestureIndex by remember { mutableStateOf(editor.index.coerceIn(0, count - 1)) }
    var residual by remember { mutableStateOf(0f) }
    val latest by rememberUpdatedState(editor)
    val shown = if (dragging) gestureIndex else editor.index.coerceIn(0, count - 1)
    val labelStyle = TextStyle(fontFamily = X14uFont, fontSize = dpText(10f))
    val valueStyle = TextStyle(fontFamily = X14uFont, fontSize = dpText(14f))
    val enabled = editor.enabled
    // Classic: the scale printed on a drum turning behind the window: marks crowd and fade toward the ends.
    val drum = isClassicStyle()
    Box(modifier.fillMaxHeight()) {
        Text(
            editor.valueText,
            fontFamily = X14uFont,
            fontSize = dpText(14f),
            // Classic: the value lit in the accent through the window, as in the mockup.
            color = when {
                !enabled -> Color.White.copy(alpha = .4f)
                isClassicStyle() || editor.valueAccent -> CaptureColors.Accent
                else -> Color.White
            },
            maxLines = 1,
            // Upright in landscape too, like the ticks and labels (as stock): turned, it ran over the needle.
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
        )
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(onDoubleTap = {
                        haptics.selection()
                        latest.onReset()
                    })
                }
                .pointerInput(enabled, count) {
                    if (!enabled) return@pointerInput
                    var lastTime = 0L
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            gestureIndex = latest.index.coerceIn(0, count - 1)
                            residual = 0f
                            lastTime = 0L
                            latest.onDragStart()
                        },
                        onDragEnd = { dragging = false; residual = 0f },
                        onDragCancel = { dragging = false; residual = 0f }
                    ) { change, delta ->
                        change.consume()
                        val stepPx = latest.spacing.toPx()
                        val dt = if (lastTime == 0L) 16L else (change.uptimeMillis - lastTime).coerceAtLeast(1L)
                        lastTime = change.uptimeMillis
                        // Fast swipes cover more values per pixel; slow drags move one tick at a time.
                        val speed = abs(delta) / dt / density
                        val boost = if (speed > .6f) (1f + (speed - .6f) * 2.5f).coerceAtMost(6f) else 1f
                        residual -= delta * boost
                        while (abs(residual) >= stepPx) {
                            val direction = if (residual > 0) 1 else -1
                            val next = (gestureIndex + direction).coerceIn(0, count - 1)
                            residual -= direction * stepPx
                            if (next == gestureIndex) {
                                residual = 0f
                                break
                            }
                            val previous = gestureIndex
                            gestureIndex = next
                            latest.onIndex(next, previous)
                            if (latest.major(next)) haptics.detent() else haptics.sliderTick()
                        }
                    }
                }
                .semantics { contentDescription = editor.valueText }
        ) {
            val stepPx = editor.spacing.toPx()
            val cx = size.width / 2f
            val labelY = 6.dp.toPx()
            val tickBottom = size.height - 10.dp.toPx()
            val offset = if (dragging) -residual.coerceIn(-stepPx, stepPx) else 0f
            // The drum: a mark [d] along the scale shows at R sin(d / R), up to 1.25 rad either side, between the knurled
            // ends (30 dp each inside the 3 dp rim, plus a margin): nothing printed reaches them (Nov 18).
            val drumHalf = if (drum) size.width / 2f - 37.dp.toPx() else size.width / 2f
            val drumRadius = drumHalf / kotlin.math.sin(1.25f)
            val visible = if (drum) (drumRadius * 1.25f / stepPx).toInt() + 2 else (size.width / 2f / stepPx).toInt() + 2
            // The value printed over the needle, on the labels' line: labels keep clear of its real width (Nov 19: a
            // fixed 34 dp let "3.2x" run into "3.7x · 86 mm" on the zoom ruler).
            val valueLayout = measurer.measure(editor.valueText, valueStyle)
            val valueHalf = valueLayout.size.width / 2f
            // Labels go down after the ticks, nearest the needle first; one that would touch a label already placed is
            // left out (the Classic drum crowds them toward the ends).
            val labels = ArrayList<Triple<Float, Float, androidx.compose.ui.text.TextLayoutResult>>()
            val accentLabels = HashSet<androidx.compose.ui.text.TextLayoutResult>()
            val ticks = ArrayList<RulerTick>()
            for (i in (shown - visible).coerceAtLeast(0)..(shown + visible).coerceAtMost(count - 1)) {
                val along = (i - shown) * stepPx + offset
                val angle = along / drumRadius
                if (drum && abs(angle) > 1.25f) continue
                val x = if (drum) cx + drumRadius * kotlin.math.sin(angle) else cx + along
                if (x < 0f || x > size.width) continue
                val isMajor = editor.major(i)
                val h = if (isMajor) 15.dp.toPx() else 10.dp.toPx()
                val fade = if (drum) kotlin.math.cos(angle).coerceIn(.15f, 1f)
                    else 1f - (abs(x - cx) / (size.width / 2f)).coerceIn(0f, 1f) * .8f
                val thin = if (drum) .45f + .55f * kotlin.math.cos(angle) else 1f
                val accentMark = editor.accent(i)
                ticks.add(RulerTick(x, tickBottom - h, isMajor, fade, thin, accentMark))
                editor.label(i)?.let { text ->
                    val layout = measurer.measure(text, labelStyle)
                    if (drum && abs(x - cx) + layout.size.width / 2f > drumHalf) return@let
                    labels.add(Triple(x, fade, layout))
                    if (accentMark) accentLabels.add(layout)
                }
            }
            val placed = ArrayList<Pair<Float, Float>>()
            var labelBottom = 0f
            val labelGap = 6.dp.toPx()
            labels.sortBy { abs(it.first - cx) }
            for ((x, fade, layout) in labels) {
                val half = layout.size.width / 2f
                if (abs(x - cx) < half + valueHalf + labelGap) continue
                if (placed.any { (px, ph) -> abs(x - px) < half + ph + labelGap }) continue
                placed.add(x to half)
                drawText(
                    layout,
                    color = (if (layout in accentLabels) CaptureColors.Accent else Color.White)
                        .copy(alpha = (if (enabled) (if (layout in accentLabels) .8f else .5f) else .2f) * fade),
                    topLeft = Offset(x - half, labelY)
                )
                labelBottom = maxOf(labelBottom, labelY + layout.size.height)
            }
            // Dec 12 (user: in Night's WB editor the value was tangled in the ticks): in a short ruler a tick stops
            // below the value or a label printed over it instead of running through it; a stub under 3 dp is left out.
            // Tall rulers are unchanged: their ticks already end below the text.
            val textGap = 2.dp.toPx()
            val valueClear = 4.dp.toPx() + valueLayout.size.height + textGap
            for (t in ticks) {
                var top = t.top
                if (abs(t.x - cx) < valueHalf + 3.dp.toPx()) top = maxOf(top, valueClear)
                if (placed.any { (px, ph) -> abs(t.x - px) < ph + 2.dp.toPx() }) top = maxOf(top, labelBottom + textGap)
                if (tickBottom - top < 3.dp.toPx()) continue
                drawLine(
                    (if (t.accent) CaptureColors.Accent else Color.White)
                        .copy(alpha = (if (enabled) (if (t.major) .9f else .55f) else .2f) * t.fade),
                    Offset(t.x, top),
                    Offset(t.x, tickBottom),
                    strokeWidth = (if (t.major) 1.6.dp.toPx() else 1.dp.toPx()) * t.thin
                )
            }
            if (editor.endIcons) {
                val iconY = tickBottom - 26.dp.toPx()
                val iconInset = if (drum) cx - drumHalf + 6.dp.toPx() else 0f
                drawFlower(Offset(iconInset + 10.dp.toPx(), iconY), Color.White.copy(alpha = .6f))
                drawMountain(Offset(size.width - iconInset - 12.dp.toPx(), iconY), Color.White.copy(alpha = .6f))
            }
            // The needle starts under the value printed above it (Nov 18: in the shorter Classic windows it ran into it).
            val valueBottom = 4.dp.toPx() + 2.dp.toPx() + valueLayout.size.height
            val needleTop = maxOf(tickBottom - 25.dp.toPx(), valueBottom).coerceAtMost(tickBottom - 8.dp.toPx())
            drawLine(
                CaptureColors.Accent,
                Offset(cx, needleTop),
                Offset(cx, tickBottom + 2.dp.toPx()),
                strokeWidth = 2.dp.toPx()
            )
        }
    }
}

/** One ruler tick, drawn after the labels so it can stop below the text over it. */
private class RulerTick(
    val x: Float, val top: Float, val major: Boolean, val fade: Float, val thin: Float, val accent: Boolean = false
)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFlower(center: Offset, color: Color) {
    val r = 2.4.dp.toPx()
    for (k in 0 until 5) {
        val a = Math.toRadians(k * 72.0 - 90.0)
        drawCircle(color, r, Offset(center.x + (r * 1.1f * Math.cos(a)).toFloat(), center.y + (r * 1.1f * Math.sin(a)).toFloat()))
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMountain(center: Offset, color: Color) {
    val w = 7.dp.toPx()
    val h = 6.dp.toPx()
    val path = Path().apply {
        moveTo(center.x - w, center.y + h / 2)
        lineTo(center.x - w / 3, center.y - h / 2)
        lineTo(center.x + w / 6, center.y + h / 6)
        lineTo(center.x + w / 2, center.y - h / 4)
        lineTo(center.x + w, center.y + h / 2)
        close()
    }
    drawPath(path, color)
    drawPath(path, color, style = Stroke(1.dp.toPx()))
}

// ---- Idle control area -----------------------------------------------------------------------------------------

/** Idle control area: Photo / Video (tap or swipe, stock size), or the last take's summary. */
@Composable
private fun X14uIdleControlArea(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    video: VideoControlState,
    showNumbers: Boolean,
    enabled: Boolean,
    /** Classic video: the slim band (no handle). */
    folded: Boolean = false
) {
    val haptics = LocalCaptureHaptics.current
    val extras = LocalCaptureExtras.current
    val classic = isClassicStyle()
    val current = currentX14uMode(state, extras.proUi, extras.pano, extras.burst, extras.night)
    // Every mode, in the user's order (long-press one and drag it to move it, as the preset cards).
    val modeContext = LocalContext.current
    remember(modeContext) { X14uModeOrder.init(modeContext) }
    val stripModes = X14uModeOrder.visible
    var dismissed by remember { mutableStateOf<VideoTakeSummary?>(null) }
    // Dec 11: the mode stays Pro while a hot pixel teach is armed (cancel with its badge).
    val stripEnabled = enabled && !com.rawr.camera.night.HotPixelTeach.armed
    val take = video.lastTake
    LaunchedEffect(take) {
        if (take != null) {
            kotlinx.coroutines.delay(if (take.hadProblems) 10_000L else 6_000L)
            dismissed = take
        }
    }
    val showTake = take != null && take !== dismissed && !video.recording &&
        state.captureMode == CaptureMode.Video && (take.hadProblems || video.diagnostics)
    when {
        video.recording && video.diagnostics && showNumbers -> X14uDiagnosticsLine(video)
        showTake -> X14uTakeSummary(take!!) { dismissed = take }
        else -> {
            var travel by remember { mutableStateOf(0f) }
            Column(
                Modifier
                    .fillMaxSize()
                    .pointerInput(stripEnabled, current, stripModes) {
                        if (!stripEnabled) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragStart = { travel = 0f },
                            onDragEnd = {
                                val threshold = 40.dp.toPx()
                                val index = stripModes.indexOf(current)
                                val target = when {
                                    travel < -threshold -> stripModes.getOrNull(index + 1)
                                    travel > threshold -> stripModes.getOrNull(index - 1)
                                    else -> null
                                }
                                if (target != null && target != current) {
                                    haptics.selection()
                                    selectX14uMode(target, state, dispatch, extras)
                                }
                                travel = 0f
                            }
                        ) { change, delta ->
                            change.consume()
                            travel += delta
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (!folded) {
                    Box(Modifier.size(20.dp, 3.dp).background(Color.White.copy(alpha = .3f), RoundedCornerShape(2.dp)))
                    Spacer(Modifier.height(10.dp))
                }
                X14uModeRow(stripModes, current, stripEnabled, classic) { mode ->
                    haptics.selection()
                    selectX14uMode(mode, state, dispatch, extras)
                }
            }
        }
    }
}

private fun timingLine(timing: com.rawr.camera.model.VideoTimingState, fps: Int): String =
    "FPS %.1f/%d · DROP %d · GPU %.0f/%.0f ms · ENC %.0f ms".format(
        timing.actualFps, fps, timing.dropped, timing.gpuMs, timing.gpuPeakMs, timing.encoderMs
    )

@Composable
private fun X14uDiagnosticsLine(video: VideoControlState) {
    val timing = video.timing
    Text(
        timing?.let { timingLine(it, video.fps) } ?: "Measuring…",
        fontFamily = X14uFont,
        fontSize = dpText(12f),
        color = if ((timing?.dropped ?: 0) > 0) CaptureColors.Danger else Color.White.copy(alpha = .9f),
        maxLines = 2,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun X14uTakeSummary(take: VideoTakeSummary, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxSize().captureClickable(shape = RoundedCornerShape(8.dp)) { onDismiss() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val t = take.timing
        Text(
            if (take.hadProblems) "Last take: ${t.dropped} dropped" + (t.dropReason?.let { " ($it)" } ?: "") else "Last take: OK",
            fontFamily = X14uFont,
            fontWeight = FontWeight.Medium,
            fontSize = dpText(13f),
            color = if (take.hadProblems) CaptureColors.Danger else CaptureColors.Success
        )
        Text(
            "%d:%02d · %.1f of %d fps · GPU peak %.0f ms · enc %.0f ms".format(
                take.seconds / 60, take.seconds % 60, t.actualFps, take.targetFps, t.gpuPeakMs, t.encoderPeakMs
            ),
            fontFamily = X14uFont,
            fontSize = dpText(11f),
            color = Color.White.copy(alpha = .75f),
            maxLines = 1
        )
    }
}

@Composable
private fun X14uRecordTimer(video: VideoControlState, orientation: Orientation, onTap: () -> Unit, modifier: Modifier) {
    val dropped = video.timing?.dropped ?: 0L
    val color = when (video.health) {
        VideoHealth.Good -> CaptureColors.Success
        VideoHealth.Tight -> Amber
        VideoHealth.Dropping -> CaptureColors.Danger
    }
    Row(
        modifier
            // The pill turns as a whole (background and all) in landscape.
            .uprightLayoutInLandscape(orientation)
            .background(Color.Black.copy(alpha = .4f), RoundedCornerShape(12.dp))
            .captureClickable(shape = RoundedCornerShape(12.dp), enabled = video.diagnostics) { onTap() }
            .semantics {
                contentDescription = "Video recording ${video.status}" + if (dropped > 0) ", $dropped frames dropped" else ""
            }
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(video.status, color = Color.White, fontFamily = X14uFont, fontWeight = FontWeight.Medium, fontSize = dpText(13f),
            maxLines = 1, style = ViewfinderTextStyle)
        if (dropped > 0) {
            Text("· $dropped dropped", color = CaptureColors.Danger, fontFamily = X14uFont, fontWeight = FontWeight.Medium,
                fontSize = dpText(12f), maxLines = 1, style = ViewfinderTextStyle)
        }
    }
}

// ---- Shutter row -----------------------------------------------------------------------------------------------

@Composable
private fun X14uShutterRow(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    quick: ViewfinderQuickState,
    latestImageUri: Uri?,
    onOpenLatestImage: () -> Unit,
    onOpenRenderer: () -> Unit,
    onOpenFilmSimSettings: () -> Unit,
    onOpenMultiframeSettings: () -> Unit,
    onOpenLensSettings: (String) -> Unit,
    onQuickEvent: (CaptureQuickEvent) -> Unit,
    videoControls: VideoControlState,
    onToggleVideoRecording: () -> Unit,
    enabled: Boolean,
    modifier: Modifier,
    pano: PanoShutter? = null,
    /** Burst mode: the hold-to-shoot shutter and Burst's own focus and format buttons. */
    burst: Boolean = false,
    /** Video: hold the record button to record with settings locked (null: tap only). */
    videoHold: VideoHold? = null,
    /** Timed burst on: the shutter starts the run (and stops it while it goes). */
    timed: TimedShutter? = null,
    /** The side buttons' alpha (dim while recording; the record button stays bright). */
    sideAlpha: Float = 1f,
    /** X14U (Nov 29): the frame-count button (opens its ruler); null keeps the FILM pill. */
    onFrames: (() -> Unit)? = null,
    framesOpen: Boolean = false,
    /** Burst (Dec 2): how full the pre-capture buffer is (0…1), shown on the PRE button. */
    burstPreFill: Float = 0f,
    /** Burst with the intervalometer on (Dec 11): Photo's shutter and its merge / frames buttons. */
    burstTimed: Boolean = false,
    /** Dec 13: exposure bracketing on in Burst (tap = one set; frames and range beside the shutter). */
    bracket: Boolean = false,
    /** Night (Dec 4): the plan and TIME buttons; the shutter plans and takes the Night shot. */
    night: Boolean = false,
    /** Night: the press (start, or stop and merge while a run goes). */
    onNightPress: () -> Unit = {},
    nightRunning: Boolean = false,
    /** Photo and Pro (Dec 25): the viewfinder's picture, on the thumbnail from the press until the photo is saved. */
    pressSnapshot: (((android.graphics.Bitmap?) -> Unit) -> Unit)? = null
) {
    // Dec 14: a long-exposure merge taking its frames: the shutter is a stop button (LongBurstRun).
    val longBurstRunning by com.rawr.camera.integration.LongBurstRun.active.collectAsState()
    val isVideo = state.captureMode == CaptureMode.Video
    val extras = LocalCaptureExtras.current
    val orientation = state.orientation
    val turn = Modifier.uprightInLandscape(orientation)
    // The front-camera button returns to the last back lens.
    val front = state.capabilities.lenses.firstOrNull { isFrontLens(it.id, it.displayName) }
    var lastBack by remember { mutableStateOf<String?>(null) }
    val onFront = state.capabilities.lenses.firstOrNull { it.id == state.selectedLensId }
        ?.let { isFrontLens(it.id, it.displayName) } == true
    androidx.compose.runtime.SideEffect {
        if (!onFront && state.selectedLensId.isNotEmpty()) lastBack = state.selectedLensId
    }
    Row(modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).alpha(sideAlpha), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.Center) {
                // Burst: the last run's frames stack behind the newest one, with their count.
                if (burst && state.burst.lastCount > 1 && !state.burst.running) {
                    Box(Modifier.uprightInLandscape(orientation).offset(x = 5.dp, y = (-5).dp).size(CaptureDimens.Thumbnail)
                        .background(Color(0xFF3A3530), RoundedCornerShape(12.dp)))
                }
                Thumbnail(state = state, imageUri = latestImageUri, onClick = onOpenLatestImage, onLongClick = onOpenRenderer,
                    modifier = turn, pressSnapshot = pressSnapshot)
                if (burst && state.burst.lastCount > 1 && !state.burst.running) {
                    Text(
                        "${state.burst.lastCount}",
                        color = Color(0xFF1A1A1A), fontFamily = X14uFont, fontWeight = FontWeight.Medium,
                        fontSize = dpText(11f), maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomEnd).offset(x = 6.dp, y = 6.dp).uprightInLandscape(orientation)
                            .background(CaptureColors.Accent, RoundedCornerShape(9.dp)).padding(horizontal = 6.dp, vertical = 1.dp)
                    )
                }
            }
            // Pano: undo the last frame (during a set) instead of the front camera.
            if (pano != null) {
                X14uRoundButton(
                    X14uIcons.Undo,
                    "Undo the last pano frame",
                    orientation,
                    enabled = enabled && pano.onUndo != null,
                    size = 48.dp,
                    iconScale = .56f,
                    classicLabel = "UNDO"
                ) { pano.onUndo?.invoke() }
            } else X14uRoundButton(
                X14uIcons.CameraSwitch,
                if (onFront) "Switch to the back camera" else "Switch to the front camera",
                orientation,
                enabled = enabled && front != null,
                size = 48.dp,
                iconScale = .64f
            ) {
                val target = if (onFront) lastBack ?: state.capabilities.lenses.firstOrNull { !isFrontLens(it.id, it.displayName) }?.id
                else front?.id
                target?.let { dispatch(SelectLens(it)) }
            }
        }
        if (isVideo) {
            VideoRecordButton(
                state = videoControls,
                orientation = orientation,
                onClick = onToggleVideoRecording,
                countingDown = state.selfTimerRemainingMs != null,
                holdMs = videoHold?.holdMs ?: 0,
                onHoldLock = videoHold?.onLock,
                onHolding = { videoHold?.onHolding?.invoke(it) }
            )
        } else if (burst && !burstTimed && bracket) {
            X14uBracketShutter(
                burst = state.burst,
                frames = com.rawr.camera.burst.BracketSettings.values.collectAsState().value.frames,
                orientation = state.orientation,
                onShoot = { dispatch(com.rawr.camera.burst.BurstControl.start()) }
            )
        } else if (burst && !burstTimed) {
            X14uBurstShutter(
                burst = state.burst,
                fps = com.rawr.camera.burst.BurstSettings.fps.collectAsState().value,
                orientation = orientation,
                onStart = { dispatch(com.rawr.camera.burst.BurstControl.start()) },
                onStop = { dispatch(com.rawr.camera.architecture.StopBurst) }
            )
        } else {
            Shutter(
                dispatch = when {
                    pano != null -> { action -> if (action is TriggerCapture) pano.onShoot() else dispatch(action) }
                    night -> { action -> if (action is TriggerCapture) onNightPress() else dispatch(action) }
                    timed != null -> { action -> if (action is TriggerCapture) timed.onPress() else dispatch(action) }
                    // 50 mp on (checked at the press): the shot runs on the 50 MP lens (the viewfinder stays 12 MP with AF).
                    else -> { action -> if (action !is TriggerCapture || longBurstRunning || !extras.onFullSizeShot()) dispatch(action) }
                },
                modifier = Modifier,
                countingDown = state.selfTimerRemainingMs != null,
                longExposure = state.longExposure,
                stopSquare = pano?.locked == true || timed?.running == true || nightRunning || longBurstRunning
            )
        }
        Box(Modifier.weight(1f).alpha(sideAlpha), contentAlignment = Alignment.Center) {
            if (isVideo) {
                val muted = videoControls.audio.muted
                // Spread like the thumbnail and camera button on the other side.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    CompactSidePill(
                        icon = X14uIcons.LogCurve,
                        label = "LOG",
                        active = state.videoLogEnabled,
                        testTag = CaptureTestTags.TOPBAR_VIDEO_LOG,
                        contentDescription = "LOG ${if (state.videoLogEnabled) "on" else "off"}. Long press for video settings.",
                        onClick = { if (enabled) dispatch(ToggleVideoLog) },
                        onLongClick = extras.onOpenVideoSettings,
                        onLongClickLabel = "Video settings",
                        minWidth = SidePillWidth,
                        modifier = turn
                    )
                    CompactSidePill(
                        icon = if (muted) X14uIcons.MicOff else X14uIcons.Mic,
                        label = if (muted) "MUTED" else "AUDIO",
                        active = !muted,
                        testTag = "capture_x14u_audio",
                        contentDescription = if (muted) "Audio muted. Tap to record sound. Long press for audio settings."
                        else "Audio on. Tap to mute. Long press for audio settings.",
                        onClick = { if (enabled) extras.onToggleAudioMuted() },
                        onLongClick = extras.onOpenVideoSettings,
                        onLongClickLabel = "Audio settings",
                        minWidth = SidePillWidth,
                        modifier = turn
                    )
                }
            } else if (night) {
                X14uNightToggles(enabled = enabled && !nightRunning, pillModifier = turn, running = nightRunning)
            } else if (burst && !burstTimed && bracket) {
                X14uBracketToggles(enabled = !state.burst.running, pillModifier = turn)
            } else if (burst && !burstTimed) {
                X14uBurstToggles(enabled = !state.burst.running, pillModifier = turn, preFill = burstPreFill)
            } else {
                // Locked during a pano set: every frame keeps frame 1's merge and look.
                Box(Modifier.fillMaxWidth().alpha(if (pano?.locked == true) .45f else 1f)) {
                    PhotoLookToggles(
                        state, dispatch, onOpenFilmSimSettings, onOpenMultiframeSettings,
                        modifier = Modifier.fillMaxWidth(),
                        arrangement = Arrangement.SpaceEvenly,
                        pillModifier = turn,
                        showFilm = onFrames == null
                    ) {
                        // Frames (Nov 29): what the next merged photo takes; tap for its ruler, long press for the
                        // Multiframe settings. A lens cap below the setting shows as "8 MAX".
                        if (onFrames != null) {
                            val cap = quick.mergeFrameCap
                            val capped = cap != null && cap < quick.mergeFrames
                            CompactSidePill(
                                icon = Icons.Outlined.Layers,
                                // Classic / Bronze knobs show it on two lines, centred on the cap.
                                label = (if (capped) "$cap MAX" else "${quick.mergeFrames} FRAMES")
                                    .let { if (isClassicStyle()) it.replace(" ", "\n") else it },
                                // Dec 12 (user): lit whenever merge is on (the frames are in use), like the merge button.
                                active = state.experimentalMultiframeEnabled,
                                testTag = "x14u_frames",
                                contentDescription = "Merge frames ${if (capped) cap else quick.mergeFrames}. Tap for the ruler. Long press for settings.",
                                onClick = onFrames,
                                onLongClick = onOpenMultiframeSettings,
                                onLongClickLabel = "Multiframe settings",
                                modifier = turn.alpha(if (state.experimentalMultiframeEnabled) 1f else .45f),
                                minWidth = SidePillWidth
                            )
                        }
                    }
                    if (pano?.locked == true) Box(Modifier.matchParentSize().pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    })
                }
            }
        }
    }
}

/** Where the Look / Exposure panels were left: the Look tab and the last setting picked per tab (SharedPreferences). */
private class PanelMemory(private val prefs: android.content.SharedPreferences) {
    var lookTab: String
        get() = prefs.getString("lookTab", "PROFILE") ?: "PROFILE"
        set(value) = prefs.edit().putString("lookTab", value).apply()
    var aeTab: String
        get() = prefs.getString("aeTab", AE_TABS.first()) ?: AE_TABS.first()
        set(value) = prefs.edit().putString("aeTab", value).apply()

    fun keyFor(panel: String): String? = prefs.getString("key.$panel", null)

    fun remember(panel: String, key: String) = prefs.edit().putString("key.$panel", key).apply()
}

@Composable
private fun rememberPanelMemory(): PanelMemory {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember { PanelMemory(context.getSharedPreferences("x14u_panels", android.content.Context.MODE_PRIVATE)) }
}

internal class TimedShutter(val onPress: () -> Unit, val running: Boolean)

internal class VideoHold(val holdMs: Int, val onLock: () -> Unit, val onHolding: (Boolean) -> Unit)

/**
 * Hold-to-lock video: what a locked recording took over (exposure mode, focus mode, WB mode), given back when it
 * stops. Shutter and ISO: M; shutter only: S; ISO only: I (each keeps the live value it switches at).
 */
internal class X14uVideoLock {
    private var saved: Triple<ExposureMode, FocusMode, WhiteBalanceMode>? = null
    var active by mutableStateOf(false)
        private set
    var chips by mutableStateOf(emptyList<String>())
        private set

    fun lock(state: CaptureUiState, dispatch: CaptureDispatch, settings: com.rawr.camera.video.VideoLockSettings.Values) {
        saved = Triple(state.exposureControl.mode, state.focus.mode, state.whiteBalanceMode)
        val modes = state.capabilities.supportedExposureModes
        val target = when {
            settings.shutter && settings.iso -> ExposureMode.Manual
            settings.shutter -> ExposureMode.ShutterPriority
            settings.iso -> ExposureMode.IsoPriority
            else -> null
        }
        val list = mutableListOf<String>()
        if (target != null && target in modes) {
            if (state.exposureControl.mode != target) dispatch(SetExposureMode(target))
            if (settings.shutter) list += "S"
            if (settings.iso) list += "ISO"
        }
        if (settings.focus && state.focus.mode == FocusMode.Af) {
            dispatch(SetFocusMode(FocusMode.AfLock))
            list += "AF"
        } else if (settings.focus && state.focus.mode != FocusMode.Af) list += "AF"
        if (settings.whiteBalance) {
            if (state.whiteBalanceMode != WhiteBalanceMode.ManualTempTint && state.capabilities.manualWhiteBalanceSupported) {
                dispatch(LockWhiteBalance(state.whiteBalanceTemperatureK, state.whiteBalanceTint, hold = true))
            }
            list += "WB"
        }
        chips = list
        active = true
    }

    fun release(state: CaptureUiState, dispatch: CaptureDispatch) {
        saved?.let { (exposure, focus, wb) ->
            if (exposure != state.exposureControl.mode && exposure in state.capabilities.supportedExposureModes) {
                dispatch(SetExposureMode(exposure))
            }
            if (focus != state.focus.mode) dispatch(SetFocusMode(focus))
            if (wb != WhiteBalanceMode.ManualTempTint && wb != state.whiteBalanceMode) dispatch(SetWhiteBalanceMode(wb))
        }
        saved = null
        chips = emptyList()
        active = false
    }
}

/**
 * The mode names in even slots (Nov 19). Tap = that mode. Long-press and drag = move it along the strip (the others make
 * room); the order is kept (X14uModeOrder).
 */
@Composable
internal fun X14uModeRow(
    modes: List<X14uMode>,
    current: X14uMode,
    enabled: Boolean,
    classic: Boolean,
    onSelect: (X14uMode) -> Unit
) {
    val haptics = LocalCaptureHaptics.current
    // Dec 5 (user): the strip fits its room (Video 16:9 steps the slot in past the picture's bottom corner marks and the
    // last mode was cut off): the slots narrow to fit, down to 62 dp (Dec 10: 54 dp squeezed "Motion" with seven modes);
    // past that the strip scrolls (about six in view), the current mode kept in view.
    androidx.compose.foundation.layout.BoxWithConstraints(contentAlignment = Alignment.Center) {
    // Dec 12 (user: "Long exp." at full size crowded Burst and Pano): a long name gets a slot half again as wide, so the
    // gaps between names stay even.
    fun wide(m: X14uMode) = m.label.length > 7 && ' ' in m.label && m.label.length <= 9
    val extra = modes.count(::wide) * 0.45f
    val fitSlot = maxWidth / (modes.size + extra).coerceAtLeast(1f)
    val slot = fitSlot.coerceIn(62.dp, 66.dp)
    val scrolls = fitSlot < 62.dp
    val scroll = androidx.compose.foundation.rememberScrollState()
    val stepPx = with(LocalDensity.current) { slot.toPx() }
    val order = remember(modes) { modes.toMutableStateList() }
    // Followed in screen coordinates (RowReorder): moving a mode no longer jumps back and forth.
    val reorderScope = androidx.compose.runtime.rememberCoroutineScope()
    val reorder = remember(stepPx, scrolls) { RowReorder<X14uMode>(stepPx, reorderScope, scroll = scroll.takeIf { scrolls }) }
    val modesNow by rememberUpdatedState(modes)
    val selectNow by rememberUpdatedState(onSelect)
    val currentNow by rememberUpdatedState(current)
    if (scrolls) LaunchedEffect(current, stepPx) {
        val index = order.indexOf(current).coerceAtLeast(0)
        scroll.animateScrollTo((index * stepPx - (constraints.maxWidth - stepPx) / 2f).toInt().coerceAtLeast(0))
    }
    Row(
        Modifier.then(if (scrolls) Modifier.horizontalScroll(scroll, enabled = reorder.dragging == null) else Modifier),
        verticalAlignment = Alignment.CenterVertically
    ) {
        order.forEach { mode ->
            key(mode) {
                val isSelected = current == mode
                val dragging = reorder.dragging == mode
                Box(
                    Modifier
                        .zIndex(if (dragging) 1f else 0f)
                        .pointerInput(mode, enabled) {
                            if (!enabled) return@pointerInput
                            detectTapGestures { if (mode != currentNow) selectNow(mode) }
                        }
                        .then(with(reorder) {
                            Modifier.reorderSlot(
                                key = mode,
                                enabled = enabled,
                                order = order,
                                onStart = { haptics.selection() },
                                onMove = { from, to ->
                                    order.add(to, order.removeAt(from))
                                    haptics.selection()
                                },
                                onEnd = { if (order.toList() != modesNow) X14uModeOrder.set(order.toList()) },
                                onCancel = {
                                    order.clear()
                                    order.addAll(modesNow)
                                }
                            )
                        })
                        .graphicsLayer {
                            translationX = reorder.translation(mode)
                            val k = if (dragging) 1.12f else 1f
                            scaleX = k
                            scaleY = k
                        }
                        .width(if (wide(mode)) slot * 1.45f else slot)
                        .height(36.dp)
                        .semantics {
                            role = Role.Tab
                            this.selected = isSelected
                            contentDescription = mode.label + ". Long-press and drag to move."
                        },
                    contentAlignment = Alignment.Center
                ) {
                    // Dec 12 (user: the full name): "Long exposure" on two lines in its slot; the slots stay one
                    // width, which dragging a mode along the strip relies on.
                    val twoLines = mode.label.length > 9 && ' ' in mode.label
                    // "Long exp." (Dec 12, user): one line at the other modes' size, in its wider slot.
                    Text(
                        if (twoLines) mode.label.replaceFirst(' ', '\n') else mode.label,
                        softWrap = false,
                        fontFamily = X14uFont,
                        fontSize = dpText(if (twoLines) 12.5f else 15f),
                        lineHeight = dpText(13.5f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = if (twoLines) 2 else 1,
                        color = when {
                            isSelected -> if (enabled) CaptureColors.Accent else CaptureColors.Accent.copy(alpha = .4f)
                            classic -> ClassicColors.Engraved.copy(alpha = if (enabled) .85f else .25f)
                            else -> Color.White.copy(alpha = if (enabled) .85f else .25f)
                        }
                    )
                }
            }
        }
    }
}
}

/** X14U (Nov 29): the frames one merged photo takes, 2 to 30 (a lens cap shows in the value: "15 · 8 max"). */
private fun framesRuler(quick: ViewfinderQuickState, onQuickEvent: (CaptureQuickEvent) -> Unit): X14uEditor {
    val frames = quick.mergeFrames.coerceIn(2, com.rawr.camera.settings.model.MAX_BURST_FRAMES)
    val cap = quick.mergeFrameCap
    return X14uEditor.Ruler(
        count = com.rawr.camera.settings.model.MAX_BURST_FRAMES - 1,
        index = frames - 2,
        valueText = if (cap != null && cap < frames) "$frames · $cap max" else "$frames frames",
        label = { i -> (i + 2).takeIf { it == 2 || it % 5 == 0 }?.toString() },
        major = { i -> (i + 2) % 5 == 0 },
        spacing = 12.dp,
        enabled = !quick.locked,
        onReset = { onQuickEvent(CaptureQuickEvent.SetMergeFrames(6)) },
        onIndex = { new, _ -> onQuickEvent(CaptureQuickEvent.SetMergeFrames(new + 2)) }
    )
}

/** Dec 12 (user): the row of choices a button by the shutter opened ([X14uPickerState]); a pick closes it. */
@Composable
private fun pickerEditor(): X14uEditor? {
    val k = X14uPickerState.key ?: return null
    return when (k) {
        X14uPickerState.NIGHT_TIME -> {
            val plan by com.rawr.camera.night.NightSettings.plan.collectAsState()
            val time by com.rawr.camera.night.NightSettings.timeS.collectAsState()
            val times = com.rawr.camera.night.NightPlanner.times(plan)
            X14uEditor.Chips(times.map(com.rawr.camera.night.NightSettings::timeChip), times.indexOf(time)) { i ->
                com.rawr.camera.night.NightSettings.setTime(times[i])
                X14uPickerState.key = null
            }
        }
        X14uPickerState.BURST_FPS -> {
            val fps by com.rawr.camera.burst.BurstSettings.fps.collectAsState()
            val speeds = com.rawr.camera.burst.BurstSettings.SPEEDS
            X14uEditor.Chips(speeds.map { "$it fps" }, speeds.indexOf(fps)) { i ->
                com.rawr.camera.burst.BurstSettings.setFps(speeds[i])
                X14uPickerState.key = null
            }
        }
        // Dec 13: the bracket panel takes the exposure row and this slot (X14uBracketPanel).
        X14uPickerState.BURST_BRACKET -> null
        X14uPickerState.BURST_PRE -> {
            val pre by com.rawr.camera.burst.BurstSettings.pre.collectAsState()
            val secs = com.rawr.camera.burst.BurstSettings.PRE_SECONDS
            X14uEditor.Chips(secs.map { if (it == 0) "Off" else "$it s" }, secs.indexOf(pre)) { i ->
                com.rawr.camera.burst.BurstSettings.setPre(secs[i])
                X14uPickerState.key = null
            }
        }
        else -> null
    }
}

/** X14U (Dec 22): a TONE row cell of a look's tone mapper as its ruler or chips. */
private fun quickToneEditor(c: ToneQuickCell, enabled: Boolean, set: (Float) -> Unit): X14uEditor {
    c.options?.let { opts -> return X14uEditor.Chips(opts, c.selected, enabled) { i -> set(i.toFloat()) } }
    val count = ((c.max - c.min) / c.step).roundToInt().coerceIn(1, 4000) + 1
    val index = ((c.raw - c.min) / c.step).roundToInt().coerceIn(0, count - 1)
    fun at(i: Int) = c.min + i * c.step
    fun text(v: Float) = String.format(java.util.Locale.US, "%.${c.decimals}f", v * c.scale) + c.unit
    val every = (count / 10).coerceAtLeast(1)
    return X14uEditor.Ruler(
        count = count,
        index = index,
        valueText = text(c.raw),
        label = { i -> if (i == 0 || i == count - 1) text(at(i)).trim() else null },
        major = { i -> i % every == 0 },
        spacing = if (count > 200) 4.dp else 8.dp,
        enabled = enabled,
        onReset = { set(c.default) },
        onIndex = { new, _ -> set(at(new)) }
    )
}
