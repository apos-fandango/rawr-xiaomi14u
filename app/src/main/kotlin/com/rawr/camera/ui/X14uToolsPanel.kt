package com.rawr.camera.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.SetGrid
import com.rawr.camera.architecture.SetSingleScope
import com.rawr.camera.architecture.SetWhiteBalanceMode
import com.rawr.camera.architecture.ToggleFalseColor
import com.rawr.camera.architecture.ToggleOverlayArmed
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.GridMode
import com.rawr.camera.model.Orientation
import com.rawr.camera.model.OverlayMode
import com.rawr.camera.model.ScopeType
import com.rawr.camera.model.WaveformMode
import com.rawr.camera.model.WhiteBalanceMode
import com.rawr.camera.settings.model.MyPanelItem
import com.rawr.camera.settings.model.MyPanelSettings
import com.rawr.camera.settings.model.PhotoAspect
import com.rawr.camera.settings.model.VideoStabilize
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.outlined.Timer
import com.rawr.camera.ui.icons.outlined.CenterFocusStrong
import com.rawr.camera.ui.icons.outlined.Palette
import com.rawr.camera.ui.icons.outlined.Settings
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

// ---- Grid families (one menu entry each; spiral / triangles cycle their orientation on a second tap) ---------------

internal val X14uGridFamilies: List<Pair<String, List<GridMode>>> = listOf(
    "Off" to listOf(GridMode.Off),
    "Thirds" to listOf(GridMode.Thirds),
    "Points" to listOf(GridMode.ThirdsPoints),
    "Golden ratio" to listOf(GridMode.GoldenRatio),
    "Spiral" to listOf(GridMode.SpiralBottomLeft, GridMode.SpiralBottomRight, GridMode.SpiralTopRight, GridMode.SpiralTopLeft),
    "Triangles" to listOf(GridMode.GoldenTriangles, GridMode.GoldenTrianglesMirrored),
    "Diagonals" to listOf(GridMode.Diagonals),
    "4×4" to listOf(GridMode.FourByFour),
    "Cross" to listOf(GridMode.Cross)
)

private fun gridLabel(mode: GridMode): String = X14uGridFamilies.firstOrNull { mode in it.second }?.first ?: "Thirds"

private val WbPresets = listOf(
    WhiteBalanceMode.Auto, WhiteBalanceMode.Daylight, WhiteBalanceMode.CloudyDaylight, WhiteBalanceMode.Shade,
    WhiteBalanceMode.Incandescent, WhiteBalanceMode.Fluorescent, WhiteBalanceMode.WarmFluorescent, WhiteBalanceMode.Twilight
)

/** X14U (Dec 2): the Peaking tile's levels (setting id to label). */
private val PEAKING_LEVELS = listOf("peaking.low" to "Low", "peaking.normal" to "Normal", "peaking.high" to "High")

private fun peakingShort(id: String): String = when (id) {
    "peaking.low" -> "Low"
    "peaking.high" -> "High"
    else -> "Normal"
}

private enum class HistogramChoice(val label: String, val short: String, val scope: ScopeType?, val mode: WaveformMode?) {
    Off("Off", "Off", null, null),
    // Luma only: the RGB versions cost too much while recording (frame drops, Nov 2026).
    Histogram("Histogram", "Luma", ScopeType.Waveform, WaveformMode.Histogram),
    Waveform("Waveform", "Wave", ScopeType.Waveform, WaveformMode.Luma)
}

private fun CaptureUiState.histogramChoice(): HistogramChoice = when {
    activeScopes.isEmpty() -> HistogramChoice.Off
    // The vectorscope is gone from X14U (the compact box is wide, not square).
    activeScopes.first() == ScopeType.Vectorscope -> HistogramChoice.Off
    waveformMode == WaveformMode.Histogram || waveformMode == WaveformMode.HistogramRgb -> HistogramChoice.Histogram
    else -> HistogramChoice.Waveform
}

/** X14U shows luma scopes only: a saved RGB histogram or waveform turns into its luma version. */
internal fun lumaScopeMode(mode: WaveformMode): WaveformMode = when (mode) {
    WaveformMode.HistogramRgb -> WaveformMode.Histogram
    WaveformMode.RgbOverlay -> WaveformMode.Luma
    else -> mode
}

private val PANO_OVERLAPS = listOf(20, 30, 40)

private typealias PanoProjection = com.rawr.camera.settings.model.PanoProjection

/** The Projection tile's big text. */
private fun panoProjectionShort(p: PanoProjection): String = when (p) {
    PanoProjection.Auto -> "Auto"
    PanoProjection.Rectilinear -> "Rect."
    PanoProjection.Cylindrical -> "Cyl."
    PanoProjection.Panini -> "Panini"
    PanoProjection.Spherical -> "Sph."
}

private class X14uTile(
    val key: String,
    val label: String,
    val on: Boolean,
    val icon: ImageVector? = null,
    /** Big text instead of an icon (aspect ratio, WB). */
    val text: String? = null,
    /** Second line under the label (current choice). */
    val value: String? = null,
    val onTap: () -> Unit
)

/**
 * X14U (Nov 29): the grip moving through the tools panel. The panel fills in its tiles and open choice row each
 * time it draws; the capture screen moves [focus] and taps or picks. Dec 27 (user: the first tile always looked
 * selected): the ring ([ring]) waits for the grip. Its first lever step, dial click or Rec press only shows it, so
 * nothing changes on a tile that wasn't marked; a finger on the panel puts it away again.
 */
internal class X14uToolsNav {
    var active by androidx.compose.runtime.mutableStateOf(false)
    var focus by androidx.compose.runtime.mutableIntStateOf(0)
    private var shown by androidx.compose.runtime.mutableStateOf(false)
    /** The ring is on the tile at [focus]. */
    val ring: Boolean get() = active && shown
    /** The grip itself is opening the panel: the ring is there from the start. */
    var openedByGrip = false
    internal var taps: List<() -> Unit> = emptyList()
    internal var choiceCount = 0
    internal var choiceSelected = -1
    internal var choicePick: (Int) -> Unit = {}
    /** My panel: each tile's setting, changed by so many choices (the dial); empty on the Tools page. */
    internal var steps: List<(Int) -> Unit> = emptyList()

    /** The panel opened or closed: from the first tile again. */
    fun reset() {
        focus = 0
        shown = openedByGrip
        openedByGrip = false
    }
    fun hide() { shown = false }
    /** Shows the ring if it isn't there yet; true if that was all this input does. */
    private fun appeared(): Boolean {
        if (shown) return false
        shown = true
        return true
    }
    fun move(dir: Int) {
        if (!appeared() && taps.isNotEmpty()) focus = (focus + dir).mod(taps.size)
    }
    fun tap() { if (!appeared()) taps.getOrNull(focus)?.invoke() }
    /** The dial on My panel: the ringed setting itself; false where the dial moves the ring (Tools). */
    fun stepValue(by: Int): Boolean {
        val step = steps.getOrNull(focus) ?: return false
        if (!appeared()) step(by)
        return true
    }
    /** The open choice row one step on (picked at once, the row stays open). */
    fun stepChoice(dir: Int) {
        if (choiceCount <= 0) return
        val next = (choiceSelected.coerceAtLeast(0) + dir).coerceIn(0, choiceCount - 1)
        if (next != choiceSelected) choicePick(next)
    }
}

/**
 * X14U tools panel (swipe down on the viewfinder, or the top-bar arrow): 4 × 3 tiles like stock. On/off tiles toggle;
 * tiles with choices (Grid, Aspect, Histogram, White balance) open them in the bottom row.
 */
@Composable
internal fun X14uToolsPanel(
    state: CaptureUiState,
    dispatch: CaptureDispatch,
    video: Boolean,
    frontLens: Boolean,
    choice: String?,
    onChoice: (String?) -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Stock-sized tiles: 87 dp rows at the stock reference height. */
    tileHeight: androidx.compose.ui.unit.Dp = 86.dp,
    /** The lens's camera profiles (photo or video set, by mode) and picking one (null = the camera's own). */
    dcp: com.rawr.camera.model.DcpQuickState? = null,
    onSelectDcp: (String?) -> Unit = {},
    /** Pano: its set (Overlap and Projection tiles first); null in the other modes. */
    panoSet: PanoSet? = null,
    /** Photo / Photo+: the timed burst (its tile opens the panel); null where it doesn't run. */
    timedBurst: com.rawr.camera.burst.TimedBurstSettings.Values? = null,
    onTimedBurst: () -> Unit = {},
    nav: X14uToolsNav? = null,
    /** X14U (Dec 26, user): the page shown, Tools or My panel, and changing it (the tabs at the foot). */
    page: MyPanelSettings.Page = MyPanelSettings.Page.Tools,
    onPage: (MyPanelSettings.Page) -> Unit = {},
    /** My panel's settings from outside the Tools (AE, DETAIL, look, lens…); null = not available in this mode. */
    panelEntry: (MyPanelItem) -> X14uPanelEntry? = { null }
) {
    val extras = LocalCaptureExtras.current
    val tools = extras.tools
    val haptics = LocalCaptureHaptics.current
    val context = LocalContext.current
    val orientation = state.orientation
    fun locationPermitted() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) extras.onSetLocationTagging(true)
    }
    val toggleChoice: (String) -> Unit = { key -> onChoice(if (choice == key) null else key) }
    val wb = state.whiteBalanceMode
    val tiles = buildList {
        // Pano: the settings that stay out of its row (Nov 16, option A).
        if (panoSet != null) {
            add(X14uTile("projection", "Projection", tools.panoProjection != PanoProjection.Auto,
                text = panoProjectionShort(tools.panoProjection)) { toggleChoice("projection") })
            add(X14uTile("overlap", "Overlap", panoSet.overlap != 30, text = "${panoSet.overlap}%") { toggleChoice("overlap") })
        }
        add(X14uTile("grid", "Grid", state.grid != GridMode.Off, X14uIcons.Grid, value = gridLabel(state.grid)) { toggleChoice("grid") })
        if (!video) {
            add(X14uTile("aspect", "Aspect", tools.photoAspect != PhotoAspect.Native,
                text = if (tools.photoAspect == PhotoAspect.Native) "4:3" else tools.photoAspect.label) { toggleChoice("aspect") })
        }
        // Video: Off · Level · Lock · Follow (horizon); stills just toggle the level.
        if (video) {
            add(X14uTile("level", "Level", tools.level || tools.horizonLock || tools.horizonFollow, X14uIcons.Level,
                value = if (tools.horizonLock) "lock" else if (tools.horizonFollow) "follow" else null) {
                toggleChoice("level")
            })
        } else add(X14uTile("level", "Level", tools.level, X14uIcons.Level) { extras.onToggleLevel() })
        // Video, back lenses: Off · Standard · Strong.
        if (video && !frontLens) {
            add(X14uTile("stab", "Stabilise", tools.stabilize != VideoStabilize.Off, X14uIcons.Stabilize,
                value = tools.stabilize.short.ifEmpty { null }) { toggleChoice("stab") })
        }
        if (timedBurst != null) {
            add(X14uTile("timed", "Timed\nburst", timedBurst.enabled, Icons.Outlined.Timer,
                value = if (timedBurst.enabled) timedBurstShort(timedBurst) else null) { onTimedBurst() })
        }
        val histogram = state.histogramChoice()
        add(X14uTile("hist", "Histogram", histogram != HistogramChoice.Off, X14uIcons.Histogram,
            value = histogram.short) { toggleChoice("hist") })
        // X14U (Dec 2): Peaking opens its row (Off · Low · Normal · High), like Histogram.
        val peakingOn = OverlayMode.Peaking in state.armedOverlays
        add(X14uTile("peaking", "Peaking", peakingOn, Icons.Outlined.CenterFocusStrong,
            value = if (peakingOn) peakingShort(tools.peakingSensitivityId) else null) { toggleChoice("peaking") })
        add(X14uTile("rawhl", "Raw\nhighlights", OverlayMode.RawHighlights in state.armedOverlays, X14uIcons.Sun) {
            dispatch(ToggleOverlayArmed(OverlayMode.RawHighlights))
        })
        add(X14uTile("shadows", "Tonemap\nshadows", OverlayMode.TonemapShadows in state.armedOverlays, X14uIcons.Moon) {
            dispatch(ToggleOverlayArmed(OverlayMode.TonemapShadows))
        })
        add(X14uTile("falsecolor", "False\ncolour", state.falseColorManual, Icons.Outlined.Palette) { dispatch(ToggleFalseColor) })
        add(X14uTile("wb", "White bal.", wb != WhiteBalanceMode.Auto,
            text = if (wb == WhiteBalanceMode.ManualTempTint) "${state.whiteBalanceTemperatureK}K"
            else if (wb == WhiteBalanceMode.Auto) "AWB" else wb.shortLabel) { toggleChoice("wb") })
        // Camera profile (DCP) of this lens: Default (the camera's own colour) or an imported profile.
        val dcpProfiles = dcp?.profiles.orEmpty()
        if (dcpProfiles.isNotEmpty()) {
            val chosen = dcpProfiles.firstOrNull { it.file == dcp?.selectedFile }
            add(X14uTile("dcp", "DCP", chosen != null,
                text = chosen?.let { shortDcpName(it.name).take(7) } ?: "Def.") { toggleChoice("dcp") })
        }
        val locationOn = tools.location && locationPermitted()
        add(X14uTile("location", "Location", locationOn, X14uIcons.Pin) {
            when {
                locationOn -> extras.onSetLocationTagging(false)
                locationPermitted() -> extras.onSetLocationTagging(true)
                else -> locationPermission.launch(
                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                )
            }
        })
        add(X14uTile("settings", "Settings", false, Icons.Outlined.Settings) { onOpenSettings() })
        if (frontLens && !video) {
            add(X14uTile("mirror", "Mirror\nfront", state.selectedLensId in tools.mirroredLenses, X14uIcons.Mirror) {
                extras.onToggleLensMirror(state.selectedLensId)
            })
        }
    }
    val rows = tiles.chunked(4)
    val mine = page == MyPanelSettings.Page.Mine
    val scale = tileHeight / 86.dp
    // The choices of a tile, by its key.
    val toolChoices: (String?) -> Triple<List<String>, Int, (Int) -> Unit> = { key ->
        when (key) {
            "grid" -> Triple(X14uGridFamilies.map { it.first }, X14uGridFamilies.indexOfFirst { state.grid in it.second }) { i: Int ->
                val modes = X14uGridFamilies[i].second
                // Tapping the current spiral / triangles again turns it to the next orientation.
                val next = if (state.grid in modes) modes[(modes.indexOf(state.grid) + 1) % modes.size] else modes.first()
                dispatch(SetGrid(next))
            }
            "aspect" -> Triple(PhotoAspect.entries.map { it.label }, tools.photoAspect.ordinal) { i: Int ->
                extras.onSetPhotoAspect(PhotoAspect.entries[i])
            }
            "level" -> Triple(listOf("Off", "Level", "Lock", "Follow"),
                if (tools.horizonFollow) 3 else if (tools.horizonLock) 2 else if (tools.level) 1 else 0) { i: Int ->
                when (i) {
                    0 -> { extras.onSetHorizonMode(false, false); if (tools.level) extras.onToggleLevel() }
                    1 -> { extras.onSetHorizonMode(false, false); if (!tools.level) extras.onToggleLevel() }
                    2 -> extras.onSetHorizonMode(true, false)
                    else -> extras.onSetHorizonMode(false, true)
                }
            }
            "stab" -> Triple(VideoStabilize.entries.map { it.label }, tools.stabilize.ordinal) { i: Int ->
                extras.onSetStabilize(VideoStabilize.entries[i])
            }
            "peaking" -> {
                val on = OverlayMode.Peaking in state.armedOverlays
                Triple(listOf("Off") + PEAKING_LEVELS.map { it.second },
                    if (!on) 0 else 1 + PEAKING_LEVELS.indexOfFirst { it.first == tools.peakingSensitivityId }.let { if (it < 0) 1 else it }) { i: Int ->
                    if (i == 0) {
                        if (on) dispatch(ToggleOverlayArmed(OverlayMode.Peaking))
                    } else {
                        extras.onSetPeakingSensitivity(PEAKING_LEVELS[i - 1].first)
                        if (!on) dispatch(ToggleOverlayArmed(OverlayMode.Peaking))
                    }
                }
            }
            "hist" -> Triple(HistogramChoice.entries.map { it.label }, state.histogramChoice().ordinal) { i: Int ->
                val c = HistogramChoice.entries[i]
                dispatch(SetSingleScope(c.scope, c.mode ?: state.waveformMode))
            }
            "projection" -> Triple(PanoProjection.entries.map { it.label }, tools.panoProjection.ordinal) { i: Int ->
                extras.onSetPanoProjection(PanoProjection.entries[i])
            }
            "overlap" -> Triple(PANO_OVERLAPS.map { "$it%" }, PANO_OVERLAPS.indexOf(panoSet?.overlap ?: 30)) { i: Int ->
                panoSet?.overlap = PANO_OVERLAPS[i]
            }
            "dcp" -> {
                val files = listOf<String?>(null) + dcp?.profiles.orEmpty().map { it.file }
                Triple(listOf("Default") + dcp?.profiles.orEmpty().map { shortDcpName(it.name) },
                    files.indexOf(dcp?.selectedFile).coerceAtLeast(0)) { i: Int ->
                    if (files[i] != dcp?.selectedFile) onSelectDcp(files[i])
                }
            }
            else -> Triple(WbPresets.map { it.label }, WbPresets.indexOf(wb)) { i: Int -> dispatch(SetWhiteBalanceMode(WbPresets[i])) }
        }
    }
    // My panel: a Tools setting as an entry (on / off tiles as Off · On).
    val toolEntry: (MyPanelItem) -> X14uPanelEntry? = { item ->
        tiles.firstOrNull { it.key == item.key }?.let { tile ->
            if (item in setOf(MyPanelItem.Peaking, MyPanelItem.Histogram, MyPanelItem.Grid, MyPanelItem.Aspect) ||
                (item == MyPanelItem.Level && video)) {
                val (labels, at, pick) = toolChoices(tile.key)
                X14uPanelEntry(if (item == MyPanelItem.Histogram) state.histogramChoice().short else tile.text ?: labels.getOrElse(at) { "–" },
                    tile.on, true, labels, at, pick)
            } else X14uPanelEntry(if (tile.on) "On" else "Off", tile.on, true, listOf("Off", "On"), if (tile.on) 1 else 0) { i ->
                if ((i == 1) != tile.on) tile.onTap()
            }
        }
    }
    val slots = MyPanelSettings.slots
    val entries = if (mine) slots.map { item -> item?.let { if (it.group == "VIEW") toolEntry(it) else panelEntry(it) } } else emptyList()
    var editSlot by remember { mutableStateOf<Int?>(null) }
    val moveScope = rememberCoroutineScope()
    val move = remember { X14uPanelMove(moveScope) }
    // The grip can change the page too.
    LaunchedEffect(mine) { if (!mine) move.stop() }
    // As in Tools: two choices change at once, more open in the tile's row.
    val tapEntry: (Int) -> Unit = { i ->
        move.stop()
        val entry = entries.getOrNull(i)
        val key = slots.getOrNull(i)?.key
        if (entry != null && key != null && entry.enabled) {
            if (entry.labels.size == 2) {
                onChoice(null)
                entry.pick(1 - entry.selected.coerceIn(0, 1))
            } else toggleChoice(key)
        }
    }
    val live = entries.indices.filter { entries[it]?.enabled == true }
    nav?.taps = if (!mine) tiles.map { it.onTap } else if (editSlot != null) emptyList() else live.map { i -> { tapEntry(i) } }
    nav?.steps = if (!mine || editSlot != null) emptyList() else live.map { i -> { by: Int -> entries[i]?.step(by) ?: Unit } }
    val navSlot = if (mine && nav?.ring == true && live.isNotEmpty()) live[nav.focus.coerceIn(0, live.lastIndex)] else -1
    val navFocusKey = if (nav?.ring == true) tiles.getOrNull(nav.focus.coerceIn(0, (tiles.size - 1).coerceAtLeast(0)))?.key else null
    val shape = RoundedCornerShape(14.dp)
    // Classic / Bronze (Nov 19): smoked glass in a thin metal rim, engraved grooves between the tiles, the open
    // tile's choices in a recessed window as the rulers. Minimal: the plain dark sheet.
    val classic = isClassicStyle()
    // My panel's tiles are lower: a value and its name, no icon.
    val rowHeight = if (mine) 60.dp * scale else tileHeight
    val groove: @Composable (vertical: Boolean) -> Unit = { vertical ->
        if (classic) {
            if (vertical) Row(Modifier.height(rowHeight).padding(vertical = 8.dp)) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(Color.Black.copy(alpha = .85f)))
                Box(Modifier.width(1.dp).fillMaxHeight().background(Color.White.copy(alpha = .06f)))
            } else Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color.Black.copy(alpha = .85f)))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = .06f)))
            }
        } else if (vertical) Box(Modifier.width(0.5.dp).height(rowHeight).background(Color.White.copy(alpha = .08f)))
        else Box(Modifier.fillMaxWidth().height(0.5.dp).background(Color.White.copy(alpha = .08f)))
    }
    Column(
        modifier
            // Classic / Bronze: the content inside the 3 dp rim, so the grip's ring has the same gap on every side.
            .then(if (classic) Modifier.classicPanel().padding(3.dp) else Modifier.background(Color(0xF2282421), shape))
            .pointerInput(nav) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    nav?.hide()
                }
            }
            .pointerInput(Unit) { detectTapGestures { move.stop() } }
            .pointerInput(Unit) {
                var travel = 0f
                detectVerticalDragGestures(onDragStart = { travel = 0f }, onDragEnd = {
                    if (travel < -40.dp.toPx()) onClose()
                }) { change, dy ->
                    travel += dy
                    change.consume()
                }
            }
            .testTag("x14u_tools_panel")
    ) {
        // The open tile's options take the place of its own row, so they show where the tile was tapped.
        val choiceRow: @Composable (Triple<List<String>, Int, (Int) -> Unit>, androidx.compose.ui.unit.Dp) -> Unit = { choices, choiceHeight ->
            val (labels, selectedIndex, pick) = choices
            nav?.choiceCount = labels.size
            nav?.choiceSelected = selectedIndex
            nav?.choicePick = pick
            X14uChoiceRow(labels, selectedIndex, orientation,
                Modifier.fillMaxWidth().height(choiceHeight)
                    .then(if (classic) Modifier.padding(horizontal = 8.dp, vertical = if (orientation == Orientation.Landscape || choiceHeight < tileHeight) 6.dp else 16.dp).classicWindow(knurlWidth = 10.dp)
                        .padding(horizontal = 13.dp) else Modifier)
            ) { i ->
                haptics.selection()
                pick(i)
                // Any pick (the current one too) closes the row, so the tiles under it come back.
                // Spiral / triangles: reopen Grid and tap them again to turn them.
                onChoice(null)
            }
        }
        val editing = editSlot
        if (mine && editing != null) {
            X14uMyPanelPicker(editing, orientation, scale) { editSlot = null }
        } else if (mine) {
            val open = slots.indexOfFirst { it != null && it.key == choice }
            (0 until MyPanelSettings.SLOTS / 4).forEach { r ->
                val entry = entries.getOrNull(open)
                // Landscape: the choices stand upright, so their row is as high as in Tools.
                if (open >= 0 && open / 4 == r && entry != null) choiceRow(Triple(entry.labels, entry.selected, entry.pick),
                    if (orientation == Orientation.Landscape) tileHeight else rowHeight)
                // The lifted one is drawn over the others.
                else Row(Modifier.zIndex(if (move.lifted?.div(PANEL_COLUMNS) == r) 1f else 0f).fillMaxWidth()) {
                    (0 until 4).forEach { c ->
                        val i = r * 4 + c
                        if (c > 0) groove(true)
                        Box(Modifier.zIndex(if (move.lifted == i) 1f else 0f).weight(1f).height(rowHeight)) {
                            X14uMyPanelTile(i, slots.getOrNull(i), entries.getOrNull(i), orientation, focused = i == navSlot,
                                move = move,
                                grooveWidth = if (classic) 2.dp else 0.5.dp,
                                onTap = { tapEntry(i) },
                                onEdit = {
                                    move.stop()
                                    onChoice(null)
                                    editSlot = i
                                },
                                onLift = {
                                    onChoice(null)
                                    move.lift(i)
                                })
                        }
                    }
                }
                if (r < MyPanelSettings.SLOTS / 4 - 1) groove(false)
            }
        } else {
            val choiceRowIndex = if (choice == null) -1 else rows.indexOfFirst { row -> row.any { it.key == choice } }
            val shownRows = rows
            shownRows.forEachIndexed { r, row ->
                if (r == choiceRowIndex) choiceRow(toolChoices(choice), tileHeight) else Row(Modifier.fillMaxWidth()) {
                    (0 until 4).forEach { c ->
                        val tile = row.getOrNull(c)
                        // Vertical hairlines (Classic: grooves) between columns, matching the ones between rows.
                        if (c > 0) groove(true)
                        Box(Modifier.weight(1f).height(tileHeight)) {
                            if (tile != null) X14uTileView(tile, open = tile.key == choice, orientation = orientation,
                                focused = tile.key == navFocusKey) {
                                haptics.selection()
                                tile.onTap()
                            }
                        }
                    }
                }
                if (r < shownRows.size - 1) groove(false)
            }
        }
        groove(false)
        X14uToolsPages(page, onPage = {
            editSlot = null
            move.stop()
            onPage(it)
        }, height = 42.dp * scale)
    }
}

/**
 * Widths for choices that share a row: each its own length and the same share of the rest; null when that leaves less
 * than [gap] between two (the row scrolls then).
 */
internal fun evenChoiceWidths(lengths: List<Float>, available: Float, gap: Float): List<Float>? {
    if (lengths.isEmpty()) return null
    val share = (available - lengths.sum()) / lengths.size
    return if (share < gap) null else lengths.map { it + share }
}

/**
 * An open tile's choices, in the tile's own row. Dec 29 (user: seven for the tap focus hold): spread over the whole row
 * when they fit; only more than that scrolls.
 */
@Composable
internal fun X14uChoiceRow(
    labels: List<String>, selectedIndex: Int, orientation: Orientation, modifier: Modifier = Modifier, onPick: (Int) -> Unit
) {
    val ink = if (isClassicStyle()) ClassicColors.KnobText else Color.White
    val landscape = orientation == Orientation.Landscape
    val style = TextStyle(fontFamily = X14uFont, fontWeight = FontWeight.Medium, fontSize = dpText(if (landscape) 13f else 16f))
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val edge = 4.dp
        val widths = remember(labels, style, maxWidth, landscape, density) {
            with(density) {
                // Landscape: each choice turns as a whole, so along the row it takes its height.
                evenChoiceWidths(labels.map { l -> measurer.measure(l, style, maxLines = 1).size.let { if (landscape) it.height else it.width }.toFloat() },
                    (maxWidth - edge * 2).toPx(), 8.dp.toPx())?.map { it.toDp() }
            }
        }
        Row(
            if (widths != null) Modifier.fillMaxWidth().padding(horizontal = edge)
            else Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (widths != null) Arrangement.Start else Arrangement.spacedBy(4.dp)
        ) {
            labels.forEachIndexed { i, label ->
                val on = i == selectedIndex
                Box(
                    (if (widths != null) Modifier.width(widths[i]) else Modifier)
                        .captureClickable(shape = RoundedCornerShape(14.dp), role = Role.RadioButton) { onPick(i) }
                        .semantics { selected = on }
                        .testTag("x14u_choice_$i"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        style = style,
                        fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        color = if (on) CaptureColors.Accent else ink.copy(alpha = .9f),
                        // Landscape: each choice turns as a whole (long names end in … within the row's height).
                        modifier = Modifier
                            .uprightLayoutInLandscape(orientation)
                            .padding(horizontal = if (widths != null) 0.dp else 10.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun X14uTileView(tile: X14uTile, open: Boolean, orientation: Orientation, focused: Boolean = false, onTap: () -> Unit) {
    val classic = isClassicStyle()
    val ink = if (classic) ClassicColors.KnobText else Color.White
    val color = when {
        open || tile.on -> CaptureColors.Accent
        else -> ink.copy(alpha = .92f)
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(if (open) Color.White.copy(alpha = .07f) else Color.Transparent)
            // The grip's focus (menu navigation): a thin accent ring inside the tile.
            .then(if (focused) Modifier.padding(3.dp).border(1.5.dp, CaptureColors.Accent, RoundedCornerShape(10.dp)) else Modifier)
            .captureClickable(shape = RoundedCornerShape(0.dp), role = Role.Button) { onTap() }
            .semantics { contentDescription = "${tile.label.replace('\n', ' ')} ${tile.value ?: tile.text ?: if (tile.on) "on" else "off"}" }
            .testTag("x14u_tool_${tile.key}"),
        contentAlignment = Alignment.Center
    ) {
        // Landscape: the tile's content turns as a whole, so its label wraps within the tile's height.
        Column(Modifier.uprightLayoutInLandscape(orientation), horizontalAlignment = Alignment.CenterHorizontally) {
            val landscape = orientation == Orientation.Landscape
            if (tile.text != null) {
                Text(tile.text, fontFamily = X14uFont, fontSize = dpText(if (landscape) 18f else 21f), maxLines = 1, color = color)
            } else if (tile.icon != null) {
                Icon(tile.icon, contentDescription = null, tint = color, modifier = Modifier.size(26.dp))
            }
            val label = if (tile.value != null) "${tile.label} · ${tile.value}" else tile.label
            Text(
                label,
                fontFamily = X14uFont,
                fontSize = dpText(if (landscape) 11f else 12.5f),
                lineHeight = dpText(if (landscape) 13f else 15f),
                maxLines = 2,
                textAlign = TextAlign.Center,
                color = if (tile.on || open) CaptureColors.Accent else ink.copy(alpha = .75f),
                modifier = Modifier.padding(top = 7.dp, start = 4.dp, end = 4.dp)
            )
        }
        // Classic: an on tile also gets an index dot at its foot, as the A·M·S·I drum's marks.
        if (classic && tile.on) Box(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(4.dp)
                .background(CaptureColors.Accent, androidx.compose.foundation.shape.CircleShape)
        )
    }
}

// ---- Viewfinder guides ------------------------------------------------------------------------------------------

/** Dims what an aspect ratio cuts off (the ratio's long side follows the frame's long side, as the file does). */
@Composable
internal fun X14uAspectMask(aspect: PhotoAspect, modifier: Modifier) {
    if (aspect == PhotoAspect.Native) return
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val long = maxOf(w, h)
        val short = minOf(w, h)
        val r = aspect.ratio
        val current = long / short
        if (abs(current - r) < .005f) return@Canvas
        val tall = h >= w
        // The visible window, centred.
        val (vw, vh) = if (r > current) {
            if (tall) (long / r) to h else w to (long / r)
        } else {
            if (tall) w to (short * r) else (short * r) to h
        }
        val left = (w - vw) / 2f
        val top = (h - vh) / 2f
        val scrim = Color.Black.copy(alpha = .6f)
        if (top > 0f) {
            drawRect(scrim, Offset.Zero, Size(w, top))
            drawRect(scrim, Offset(0f, top + vh), Size(w, h - top - vh))
        }
        if (left > 0f) {
            drawRect(scrim, Offset(0f, top), Size(left, vh))
            drawRect(scrim, Offset(left + vw, top), Size(w - left - vw, vh))
        }
        drawRect(Color.White.copy(alpha = .45f), Offset(left, top), Size(vw, vh), style = Stroke(1.dp.toPx()))
    }
}

/**
 * The phone's attitude from the gravity sensor (accelerometer if there is none), smoothed and with lock hysteresis by
 * [LevelTracker] (shared with the pitch / roll the photos record, upstream #126).
 */
@Composable
private fun rememberLevelReading(): LevelReading? {
    val context = LocalContext.current
    var reading by remember { mutableStateOf<LevelReading?>(null) }
    // Only while the capture screen is showing: Settings (another activity) on top pauses it (Nov 20: the level kept
    // clicking behind Settings).
    androidx.lifecycle.compose.LifecycleResumeEffect(context) {
        val manager = context.getSystemService(android.hardware.SensorManager::class.java)
        val sensor = manager?.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
        val tracker = LevelTracker()
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(event: android.hardware.SensorEvent) {
                tracker.update(event.values[0], event.values[1], event.values[2])?.let { reading = it }
            }
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) = Unit
        }
        if (sensor != null) manager.registerListener(listener, sensor, android.hardware.SensorManager.SENSOR_DELAY_GAME)
        onPauseOrDispose {
            manager?.unregisterListener(listener)
            reading = null
        }
    }
    return reading
}

/** Up / down tilt: the horizon line moves this far per degree, up to [LEVEL_PITCH_MAX_DEG]. */
private const val LEVEL_PITCH_DP_PER_DEG = 3f
private const val LEVEL_PITCH_MAX_DEG = 20f
private const val LEVEL_CLICK_HOLD_MS = 250L
private const val LEVEL_CLICK_GAP_MS = 1000L

/**
 * Horizon level (Nov 19, option A "floating horizon"). The line is the horizon: it turns with the phone's roll (amber,
 * green when straight) and moves up or down with the camera's tilt (aimed up = the horizon lower in the frame). The
 * fixed side marks and centre mark show where a level horizon sits; they turn green when the camera isn't tilted up or
 * down. Locks at 0.8° and lets go past 1.5° (no flicker, one click). Aiming at the ground or sky (60–75° of tilt) the
 * line fades into a bubble that centres when the phone is flat.
 */
@Composable
internal fun X14uLevel(modifier: Modifier) {
    val r = rememberLevelReading() ?: return
    val haptics = LocalCaptureHaptics.current
    val flat = r.flat
    // The click: straight (horizon view) or flat (bubble view).
    val level = if (flat) r.tiltLevel else r.rollLevel
    // One click once the phone has stayed straight for a moment, at most one per second: near the horizon/bubble
    // change (60-75 degrees of tilt) the reading switches between roll and tilt and used to click on every switch.
    var lastClickMs by remember { mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(level) {
        if (!level) return@LaunchedEffect
        kotlinx.coroutines.delay(LEVEL_CLICK_HOLD_MS)
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastClickMs >= LEVEL_CLICK_GAP_MS) {
            haptics.selection()
            lastClickMs = now
        }
    }
    val amber = Color(0xFFE8A33A)
    val green = Color(0xFF5BD16A)
    val lineAlpha = 1f - r.flatBlend
    val bubbleAlpha = r.flatBlend
    Canvas(modifier) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val stroke = 1.6.dp.toPx()
        if (lineAlpha > 0.01f) {
            val half = minOf(size.width, size.height) * .22f
            val gap = 10.dp.toPx()
            val marks = (if (r.pitchLevel) green else Color.White).copy(alpha = .8f * lineAlpha)
            // Where a level horizon sits, for the nearest way the phone is held.
            rotate(r.quadrant.toFloat(), c) {
                drawLine(marks, Offset(c.x - half - gap - 14.dp.toPx(), c.y), Offset(c.x - half - gap, c.y), stroke)
                drawLine(marks, Offset(c.x + half + gap, c.y), Offset(c.x + half + gap + 14.dp.toPx(), c.y), stroke)
                drawLine(marks.copy(alpha = .6f * lineAlpha), Offset(c.x - 5.dp.toPx(), c.y), Offset(c.x + 5.dp.toPx(), c.y),
                    1.dp.toPx())
            }
            // The live horizon: turned by the roll, moved along its own "down" by the tilt.
            val shift = LEVEL_PITCH_DP_PER_DEG.dp.toPx() *
                r.elevationDeg.coerceIn(-LEVEL_PITCH_MAX_DEG, LEVEL_PITCH_MAX_DEG)
            rotate(r.quadrant + r.rollDeg, c) {
                val y = c.y + shift
                drawLine((if (r.rollLevel) green else amber).copy(alpha = lineAlpha), Offset(c.x - half, y),
                    Offset(c.x + half, y), stroke)
                drawLine(Color.White.copy(alpha = .85f * lineAlpha), Offset(c.x, y - 8.dp.toPx()),
                    Offset(c.x, y + 8.dp.toPx()), 1.dp.toPx())
            }
        }
        if (bubbleAlpha > 0.01f) {
            val ring = 26.dp.toPx()
            val white = Color.White.copy(alpha = .7f * bubbleAlpha)
            drawCircle(white, ring, c, style = Stroke(1.4.dp.toPx()))
            drawCircle(white, 5.dp.toPx(), c, style = Stroke(1.dp.toPx()))
            // 10° of tilt moves the dot to the ring.
            val len = sqrt(r.bubbleXDeg * r.bubbleXDeg + r.bubbleYDeg * r.bubbleYDeg)
            val reach = ring * (len / 10f).coerceAtMost(1f) / len.coerceAtLeast(1e-4f)
            drawCircle((if (r.tiltLevel) green else amber).copy(alpha = bubbleAlpha), 6.dp.toPx(),
                Offset(c.x + r.bubbleXDeg * reach, c.y + r.bubbleYDeg * reach))
        }
    }
}
