package com.rawr.camera.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.rawr.camera.fixtures.CaptureFixtures
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.ControlSurfaceStyle
import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.Orientation
import com.rawr.camera.registerComposeTestActivity
import com.rawr.camera.settings.model.MyPanelItem
import com.rawr.camera.settings.model.MyPanelSettings
import java.io.File
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The mode dial, a mode's name with its cross, and My panel's tiles under a finger. Pictures go to build/reports/ui-shots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h800dp-xxhdpi")
class ModeDialTouchTest {
    init { registerComposeTestActivity() }

    @get:Rule val compose = createComposeRule()
    private var view: View? = null
    private val short = listOf(X14uMode.Motion, X14uMode.Photo, X14uMode.Video)

    @After fun restore() {
        X14uModeOrder.set(X14uModeOrder.DEFAULT)
        MyPanelSettings.reset()
        ClassicColors.bronze = false
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.runOnUiThread {
            val v = view!!
            val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bitmap))
            val out = File("build/reports/ui-shots").apply { mkdirs() }
            File(out, "$name.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        }
    }

    @Composable
    private fun Stage(style: ControlSurfaceStyle = ControlSurfaceStyle.Basic, content: @Composable () -> Unit) {
        view = LocalView.current
        CompositionLocalProvider(LocalControlSurfaceStyle provides style) {
            CaptureTheme { Box(Modifier.fillMaxWidth().background(Color(0xFF101010))) { content() } }
        }
    }

    /** The dial with a state of its own, as the capture screen keeps it; returns what was chosen. */
    private fun dial(enabled: Boolean = true): MutableList<X14uDialItem> {
        val chosen = mutableListOf<X14uDialItem>()
        compose.setContent {
            var at by remember { mutableStateOf(X14uDialItem(X14uMode.Photo, ExposureMode.Auto)) }
            Stage {
                X14uModeDial(short, at.mode, at.exposure ?: ExposureMode.Auto, ExposureMode.entries.toSet(), enabled,
                    Orientation.Portrait, onSelect = { chosen += it; at = it }, modifier = Modifier.height(79.dp), handle = true)
            }
        }
        compose.waitForIdle()
        return chosen
    }

    private val node get() = compose.onNodeWithTag("x14u_mode_dial")

    @Test fun aTapTurnsToTheMark() {
        val chosen = dial()
        node.performTouchInput { click(center + Offset(38.dp.toPx(), 0f)) }
        compose.runOnIdle { assertEquals(listOf("I"), chosen.map { it.label }) }
        // I stands at the index now: S is two letters to the left.
        node.performTouchInput { click(center - Offset(75.dp.toPx(), 0f)) }
        compose.runOnIdle { assertEquals(listOf("I", "S"), chosen.map { it.label }) }
        // The mark in use does nothing.
        node.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(2, chosen.size) }
    }

    /** Dec 30: Stars' row with MILKY WAY, its choices under it; nothing cut off or touching (looked at in the picture). */
    @Test fun starsRowWithMilkyWay() {
        val levels = com.rawr.camera.night.NightSettings.MilkyWay.entries
        compose.setContent {
            Column(Modifier.background(Color(0xFF101010))) {
                listOf(ControlSurfaceStyle.Basic, ControlSurfaceStyle.Classic).forEach { style ->
                    Stage(style) {
                        Column {
                            listOf(Orientation.Portrait, Orientation.Landscape).forEach { o ->
                                X14uStarsRowSample(o, selected = o == Orientation.Landscape, Modifier.fillMaxWidth().height(56.dp))
                                Box(Modifier.fillMaxWidth().height(20.dp))
                            }
                            Box(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp)) {
                                X14uEditorView(X14uEditor.Chips(levels.map { it.label }, 2) {}, Orientation.Portrait)
                            }
                        }
                    }
                }
            }
        }
        shot("stars-row")
        levels.forEach { assertEquals(2, compose.onAllNodesWithContentDescription(it.label).fetchSemanticsNodes().size, it.label) }
    }

    @Test fun turningChoosesOnlyWhereItStops() {
        val chosen = dial()
        node.performTouchInput {
            down(center)
            repeat(20) { advanceEventTime(30); moveBy(Offset(-5.dp.toPx(), 0f)) }
        }
        compose.runOnIdle { assertTrue(chosen.isEmpty(), "chosen while turning: $chosen") }
        shot("dial-turning")
        node.performTouchInput { advanceEventTime(300); up() }
        compose.runOnIdle { assertEquals(listOf("Video"), chosen.map { it.label }) }
    }

    @Test fun offItStaysPut() {
        val chosen = dial(enabled = false)
        node.performTouchInput { click(center + Offset(38.dp.toPx(), 0f)) }
        node.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertTrue(chosen.isEmpty()) }
    }

    @Test fun aHeldModeMovesAlongTheDial() {
        val chosen = mutableListOf<X14uDialItem>()
        X14uModeOrder.set(X14uModeOrder.DEFAULT)
        compose.setContent {
            Stage {
                X14uModeDial(X14uModeOrder.modes.filter { it in short }, X14uMode.Photo, ExposureMode.Auto, ExposureMode.entries.toSet(),
                    true, Orientation.Portrait, onSelect = { chosen += it }, modifier = Modifier.height(79.dp), handle = true)
            }
        }
        node.performTouchInput {
            down(center + Offset(84.dp.toPx(), 0f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(16) { advanceEventTime(20); moveBy(Offset(-10.dp.toPx(), 0f)) }
        }
        shot("dial-carrying-video")
        node.performTouchInput { up() }
        compose.runOnIdle {
            val order = X14uModeOrder.modes
            assertTrue(order.indexOf(X14uMode.Video) < order.indexOf(X14uMode.Photo), "$order")
            assertTrue(chosen.isEmpty(), "chosen: $chosen")
        }
    }

    @Test fun theCrossGoesBack() {
        var back = 0
        compose.setContent {
            Stage { Box(Modifier.height(79.dp)) { X14uModeAway(X14uMode.Pano, true, Orientation.Portrait, onBack = { back++ }) } }
        }
        compose.onNodeWithText("Pano").assertIsDisplayed()
        compose.onNodeWithTag("x14u_mode_away_close").performClick()
        compose.runOnIdle { assertEquals(1, back) }
    }

    private fun turnedTo(mode: ExposureMode) = X14uDialState.choose(
        X14uDialItem(X14uMode.Photo, mode), X14uMode.Photo, CaptureUiState(capabilities = CaptureFixtures.baseline()), {}, CaptureExtras())

    @Test fun theLetterShowsForAMoment() {
        val aperture = mutableStateOf(true)
        val turned = mutableStateOf(Orientation.Portrait)
        val style = mutableStateOf(ControlSurfaceStyle.Basic)
        compose.setContent {
            Stage(style.value) {
                Box(Modifier.fillMaxWidth().height(300.dp).background(Color(0xFF6A5F50)), contentAlignment = Alignment.Center) {
                    X14uModeCard(aperture.value, ExposureMode.ShutterPriority, X14uBurstPress.Hold, turned.value)
                }
            }
        }
        compose.onNodeWithTag("x14u_mode_card").assertDoesNotExist()
        fun seen(mode: ExposureMode, vararg lines: String) {
            compose.runOnIdle { turnedTo(mode) }
            compose.waitForIdle()
            lines.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
            shot("card-${style.value}-$mode-${aperture.value}-${turned.value}")
        }
        seen(ExposureMode.Auto, "A", "Auto", "You set the aperture")
        compose.mainClock.advanceTimeBy(2_500)
        compose.onNodeWithTag("x14u_mode_card").assertDoesNotExist()
        compose.runOnIdle { aperture.value = false }
        seen(ExposureMode.Auto, "A", "Auto")
        compose.onNodeWithText("You set the aperture").assertDoesNotExist()
        compose.runOnIdle { style.value = ControlSurfaceStyle.Classic }
        seen(ExposureMode.ShutterPriority, "S", "Shutter priority", "You set the shutter")
        compose.runOnIdle { turned.value = Orientation.Landscape }
        seen(ExposureMode.Manual, "M", "Manual", "You set shutter and ISO")
        compose.runOnIdle { turned.value = Orientation.Portrait }
        seen(ExposureMode.IsoPriority, "I", "ISO priority", "You set the ISO")
        fun other(mode: X14uMode, vararg lines: String) {
            compose.runOnIdle { X14uDialState.announce(X14uDialItem(mode)) }
            compose.waitForIdle()
            lines.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
            shot("card-$mode")
        }
        other(X14uMode.Video, "Video", "Developed live from RAW")
        other(X14uMode.Motion, "Long exposure", "Water, clouds, light trails")
        other(X14uMode.Night, "Astro", "Night sky, on a tripod")
        other(X14uMode.Burst, "Burst", "Hold to keep shooting")
        other(X14uMode.Pano, "Pano", "Tap, then turn the phone")
    }

    /** A preset's details with Rextone on: five tiles, the last one across. */
    @Test fun aPresetsDetailsWithoutFilm() {
        val style = mutableStateOf(ControlSurfaceStyle.Basic)
        val held = com.rawr.camera.settings.model.PresetGroup.entries.toSet() - com.rawr.camera.settings.model.PresetGroup.Lens
        val item = PresetItem("p2", "P2", "Olympus Indoors", held, com.rawr.camera.settings.model.PresetCamera(),
            mapOf(com.rawr.camera.settings.model.PresetGroup.Look to "F3 Portra 400 Natural",
                com.rawr.camera.settings.model.PresetGroup.Processing to "HDR+ on · 16 frames · Rexturation"),
            com.rawr.camera.settings.model.presetGroupsShown(true, held))
        val left = mutableListOf<com.rawr.camera.settings.model.PresetGroup>()
        compose.setContent {
            Stage(style.value) {
                X14uPresetDetailsSheet(item, active = true, full = false, onUpdate = {}, onRename = {}, onRemoveGroup = { left += it },
                    onDuplicate = {}, onDelete = {}, onRestoreDefaults = {}, onClose = {}, modifier = Modifier.fillMaxWidth())
            }
        }
        compose.onNodeWithText("Film recipe").assertDoesNotExist()
        compose.onNodeWithText("HDR+ on · 16 frames · Rexturation").assertIsDisplayed()
        shot("preset-Basic")
        compose.runOnIdle { style.value = ControlSurfaceStyle.Classic }
        shot("preset-Classic")
        compose.onNodeWithText("Look").performClick()
        compose.onNodeWithText("Leave out").performClick()
        compose.runOnIdle { assertEquals(listOf(com.rawr.camera.settings.model.PresetGroup.Look), left.toList()) }
    }

    /** Classic's and Bronze's body around the larger picture: the metal's light band beside it, in one line down. */
    @Test fun theBodyAroundThePicture() {
        val on = mutableStateOf(true)
        compose.setContent {
            Stage(ControlSurfaceStyle.Classic) {
                Box(Modifier.size(411.dp, 780.dp)) {
                    if (on.value) with(androidx.compose.ui.platform.LocalDensity.current) {
                        val (top, size) = x14uPhotoFrame(411.dp, 51.dp, 577.dp, 380.dp)
                        val left = (411.dp - size.width) / 2
                        val picture = androidx.compose.ui.geometry.Rect(left.toPx(), top.toPx(), (left + size.width).toPx(), 577.dp.toPx())
                        X14uClassicBody(
                            ClassicBodyPlan(0f..48.dp.toPx(), 48.dp.toPx()..579.dp.toPx(), picture,
                                579.dp.toPx()..630.dp.toPx(), 630.dp.toPx()..706.dp.toPx()), Modifier.size(411.dp, 780.dp))
                        Box(Modifier.offset(left, top).size(size).background(Color(0xFF6B6458)))
                    }
                }
            }
        }
        for (bronze in listOf(false, true)) {
            compose.runOnIdle { on.value = false; ClassicColors.bronze = bronze }
            compose.waitForIdle()
            compose.runOnIdle { on.value = true }
            shot(if (bronze) "body-Bronze" else "body-Classic")
        }
    }

    @Test fun everyModeHasItsText() {
        val items = dialItems(X14uMode.entries)
        val texts = items.map { modeCardText(it, true, X14uBurstPress.Hold) }
        assertEquals(items.size, texts.map { it.first }.toSet().size)
        assertTrue(texts.all { it.second != null })
        assertEquals("Auto" to null, modeCardText(X14uDialItem(X14uMode.Photo, ExposureMode.Auto), false, X14uBurstPress.Hold))
        assertEquals("Tap to start the run", modeCardText(X14uDialItem(X14uMode.Burst), true, X14uBurstPress.Timed).second)
    }

    @Test fun picturesOfEveryStyle() {
        val style = mutableStateOf(ControlSurfaceStyle.Basic)
        val turned = mutableStateOf(Orientation.Portrait)
        compose.setContent {
            Stage(style.value) {
                Column {
                    @Composable
                    fun one(modes: List<X14uMode>, mode: X14uMode, e: ExposureMode = ExposureMode.Auto) =
                        X14uModeDial(modes, mode, e, ExposureMode.entries.toSet(), true, turned.value, {}, Modifier.height(79.dp), handle = true)
                    one(short, X14uMode.Photo)
                    one(X14uModeOrder.DEFAULT, X14uMode.Photo, ExposureMode.ShutterPriority)
                    one(X14uModeOrder.DEFAULT, X14uMode.Video)
                    one(X14uModeOrder.DEFAULT, X14uMode.Night)
                    Box(Modifier.height(79.dp)) { X14uModeAway(X14uMode.Pano, true, turned.value, {}) }
                    Box(Modifier.height(79.dp)) { X14uModeAway(X14uMode.Motion, true, turned.value, {}) }
                    Row {
                        X14uSettingsGear(true, turned.value, {})
                        X14uPresetPlate("P1", "Olympus Indoors", true, true, turned.value, {},
                            if (turned.value == Orientation.Portrait) Modifier.size(150.dp, 26.dp) else Modifier, changed = true)
                        X14uPresetPlate("L1", "Olympus", true, true, turned.value, {},
                            if (turned.value == Orientation.Portrait) Modifier.size(150.dp, 26.dp) else Modifier)
                    }
                }
            }
        }
        for (s in listOf(ControlSurfaceStyle.Basic, ControlSurfaceStyle.Classic, ControlSurfaceStyle.Bronze))
            for (o in listOf(Orientation.Portrait, Orientation.Landscape)) {
                compose.runOnIdle {
                    ClassicColors.bronze = s == ControlSurfaceStyle.Bronze
                    style.value = s
                    turned.value = o
                }
                shot("styles-$s-$o")
            }
    }

    @Test fun aHeldTileSwapsPlacesAndItsPencilOpensTheList() {
        MyPanelSettings.reset()
        val start = MyPanelSettings.slots
        val edits = mutableListOf<Int>()
        var taps = 0
        compose.setContent {
            Stage {
                val scope = rememberCoroutineScope()
                val move = remember { X14uPanelMove(scope) }
                Column {
                    repeat(2) { r ->
                        Row(Modifier.zIndex(if (move.lifted?.div(4) == r) 1f else 0f).fillMaxWidth()) {
                            repeat(4) { c ->
                                val i = r * 4 + c
                                Box(Modifier.zIndex(if (move.lifted == i) 1f else 0f).weight(1f).height(60.dp).testTag("cell$i")) {
                                    X14uMyPanelTile(i, MyPanelSettings.slots[i],
                                        X14uPanelEntry("On", false, true, listOf("Off", "On"), 1) {}, Orientation.Portrait, false, move, 0.dp,
                                        onTap = { taps++ }, onEdit = { edits += i; move.stop() }, onLift = { move.lift(i) })
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("cell0").performTouchInput {
            down(center)
        }
        // Time passes with touches only, unless it is moved on by hand.
        compose.mainClock.advanceTimeBy(900)
        shot("panel-lifted")
        compose.onNodeWithTag("cell0").performTouchInput {
            repeat(10) { advanceEventTime(20); moveBy(Offset(width / 10f, height / 10f)) }
        }
        shot("panel-dragging")
        compose.onNodeWithTag("cell0").performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(start[0], MyPanelSettings.slots[5])
            assertEquals(start[5], MyPanelSettings.slots[0])
            assertEquals(0, taps)
        }
        compose.onNodeWithTag("x14u_my_panel_pencil").performClick()
        compose.runOnIdle { assertEquals(listOf(5), edits) }
        // Settled: a tap changes the setting again.
        compose.onNodeWithTag("x14u_my_panel_${MyPanelItem.Balance.name}").performClick()
        compose.runOnIdle { assertEquals(1, taps) }
    }

    /** Dec 29: the seven choices of the tap focus hold share one row in every style, upright and turned; each is hit. */
    @Test fun sevenChoicesShareTheRow() {
        val labels = listOf("2s", "4s", "6s", "10s", "20s", "30s", "TAP")
        val style = mutableStateOf(ControlSurfaceStyle.Basic)
        val turned = mutableStateOf(Orientation.Portrait)
        val picks = mutableListOf<Int>()
        compose.setContent {
            Stage(style.value) {
                val classic = style.value != ControlSurfaceStyle.Basic
                val land = turned.value == Orientation.Landscape
                Column(Modifier.width(391.dp).then(if (classic) Modifier.classicPanel().padding(3.dp) else Modifier.background(Color(0xFF282421)))) {
                    listOf(labels to 6, listOf("Off", "Global", "Local") to 1, listOf("Off", "Low", "Medium", "Sharp", "Sharpest") to 1)
                        .forEachIndexed { row, (choices, at) ->
                            Box(Modifier.testTag("row$row")) {
                                X14uChoiceRow(choices, at, turned.value, Modifier.fillMaxWidth().height(if (land) 86.dp else 60.dp).then(
                                    if (classic) Modifier.padding(horizontal = 8.dp, vertical = 6.dp).classicWindow(knurlWidth = 10.dp)
                                        .padding(horizontal = 13.dp) else Modifier)) { if (row == 0) picks += it }
                            }
                        }
                }
            }
        }
        for (s in listOf(ControlSurfaceStyle.Basic, ControlSurfaceStyle.Classic, ControlSurfaceStyle.Bronze))
            for (o in listOf(Orientation.Portrait, Orientation.Landscape)) {
                compose.runOnUiThread {
                    ClassicColors.bronze = s == ControlSurfaceStyle.Bronze
                    style.value = s
                    turned.value = o
                }
                compose.waitForIdle()
                val row = compose.onNodeWithTag("row0").fetchSemanticsNode().boundsInRoot
                val cells = labels.indices.map { i ->
                    compose.onNode(hasTestTag("x14u_choice_$i") and hasAnyAncestor(hasTestTag("row0"))).fetchSemanticsNode().boundsInRoot
                }
                assertTrue(cells.all { it.left >= row.left && it.right <= row.right }, "$s $o: a choice is outside the row: $cells")
                cells.zipWithNext { a, b -> assertTrue(b.left >= a.right - 1f, "$s $o: choices overlap: $a $b") }
                shot("choices-$s-$o")
            }
        compose.onNode(hasTestTag("x14u_choice_6") and hasAnyAncestor(hasTestTag("row0"))).performClick()
        compose.runOnIdle { assertEquals(listOf(6), picks) }
    }

    @Test fun choicesThatDontFitScroll() {
        assertEquals(null, evenChoiceWidths(listOf(60f, 60f, 60f), 200f, 8f))
        assertEquals(listOf(30f, 50f, 70f), evenChoiceWidths(listOf(20f, 40f, 60f), 150f, 8f))
        assertEquals(null, evenChoiceWidths(emptyList(), 150f, 8f))
    }
}
