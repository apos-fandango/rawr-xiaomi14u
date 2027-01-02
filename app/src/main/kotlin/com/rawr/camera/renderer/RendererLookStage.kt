package com.rawr.camera.renderer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.ControlSurfaceStyle
import com.rawr.camera.settings.architecture.ApplyAgxLook
import com.rawr.camera.settings.architecture.SetAgxPreset
import com.rawr.camera.settings.architecture.SetEditorLook
import com.rawr.camera.settings.architecture.SetLook
import com.rawr.camera.settings.model.AgxLookData
import com.rawr.camera.settings.model.AgxPreset
import com.rawr.camera.settings.model.GradingCurves
import com.rawr.camera.settings.model.LookControl
import com.rawr.camera.settings.model.LookSettings
import com.rawr.camera.settings.model.LookTonemap
import com.rawr.camera.settings.model.SettingsValues
import com.rawr.camera.settings.model.activeSavedLook
import com.rawr.camera.settings.model.savingActiveLook
import com.rawr.camera.settings.model.savingLookAsNew
import com.rawr.camera.settings.model.selectingLook
import com.rawr.camera.settings.ui.LookConfirmDialog

import com.rawr.camera.settings.ui.LookNameDialog
import com.rawr.camera.ui.CaptureColors
import com.rawr.camera.ui.LocalCaptureHaptics
import com.rawr.camera.ui.LocalControlSurfaceStyle
import com.rawr.camera.ui.ToneChips
import com.rawr.camera.ui.ToneCurveGraph
import com.rawr.camera.ui.ToneEqualizerStrip
import com.rawr.camera.ui.ToneLut
import com.rawr.camera.ui.ToneRow
import com.rawr.camera.ui.ToneSection
import com.rawr.camera.ui.ToneWheels
import com.rawr.camera.ui.eqControl
import com.rawr.camera.ui.rememberCaptureHaptics
import com.rawr.camera.ui.toneRows
import com.rawr.camera.ui.wheelControl

/** The Tone Mapping list: the camera's tone mappers, then film. */
private const val FILM = "Film Sim"

/** Rows that only matter in video. */
private val videoRows = setOf("localToneInVideo", "dehazeInVideo")

/** Rows drawn as their group's ON / OFF. */
private val masterRows = setOf("localToneOn", "dehazeOn", LookControl.LimitOn.key)

/** What the photo's [look] is called: its saved look, "Modified" when it has changes of its own. */
internal fun SettingsValues.editorLookLabel(): String {
    val saved = activeSavedLook() ?: return "Custom"
    return if (effectiveLook() == saved.look) saved.name else "${saved.name} · Modified"
}

/** [look] with [mapper] as its tone mapper; null = film. */
internal fun LookSettings.withEditorMapper(mapper: LookTonemap?, luts: List<String>): LookSettings = when (mapper) {
    null -> copy(filmOn = true)
    LookTonemap.AgX -> copy(filmOn = false, tonemap = mapper, agx = agx ?: AgxLookData.Rawr)
    // The first LUT, so the choice shows something; its own list follows.
    LookTonemap.TechnicalLut -> copy(filmOn = false, tonemap = mapper,
        technicalLutId = technicalLutId?.takeIf { it in luts } ?: luts.firstOrNull())
    else -> copy(filmOn = false, tonemap = mapper)
}

private fun ToneRow.state(): Any? = when (this) {
    is ToneRow.Slider -> value
    is ToneRow.Switch -> on
    is ToneRow.Choice -> selected
    is ToneRow.Header -> null
}

/**
 * X14U (Jan 2, 2027; user, mockup approved): the RENDER page with looks on. The sliders it had were retired with looks
 * and did nothing; here are the look itself and every setting the camera's look editor has, from that editor's own rows
 * and drawn controls. Changes stay in this photo; a saved look changes only by Save as new or Update.
 * [opened]: the look the photo was opened with, which Revert brings back when no saved look is known.
 */
@Composable
internal fun RendererLookStage(
    v: SettingsValues, opened: LookSettings, dispatch: SettingsDispatch,
    film: @Composable () -> Unit, agx: @Composable () -> Unit,
    lutProfile: @Composable () -> Unit, importLut: @Composable () -> Unit
) {
    val look = v.effectiveLook()
    val latest by rememberUpdatedState(look)
    val saved = v.activeSavedLook()
    val base = saved?.look ?: opened
    val luts = v.userLutProfiles.filter { it.stages.isNotEmpty() }.map { ToneLut(it.id, it.name.ifBlank { "LUT" }) }
    val edit: ((LookSettings) -> LookSettings) -> Unit = { f ->
        val next = f(latest)
        if (next != latest) dispatch.invoke(SetLook(next))
    }
    fun use(next: SettingsValues) =
        dispatch.invoke(SetEditorLook(next.effectiveLook(), next.activeLookId, next.lookLibrary))
    var dialog by remember { mutableStateOf<String?>(null) }

    val looks = v.lookLibrary.enabled
    EditorChoice("Look", v.editorLookLabel(), looks.map { it.name }) { use(v.selectingLook(looks[it].id)) }
    if (look != base) Row(Modifier.fillMaxWidth().testTag("renderer_look_actions"),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable fun action(label: String, onClick: () -> Unit) =
            TextButton(onClick = onClick, modifier = Modifier.testTag("renderer_look_${label.lowercase().replace(' ', '_')}")) {
                Text(label, style = EditorHeadingStyle, color = CaptureColors.AccentSoft, maxLines = 1)
            }
        action("Save as new") { dialog = "save" }
        if (saved != null && !saved.builtIn) action("Update") { dialog = "update" }
        action("Revert") { edit { base } }
    }
    when (dialog) {
        "save" -> LookNameDialog("Save look", "", "Save", { dialog = null }) { use(v.savingLookAsNew(it)) }
        "update" -> if (saved != null) LookConfirmDialog("Update look?",
            "Overwrite '${saved.name}' with this photo's look? The camera uses it too.", "Update", { dialog = null }) {
            use(v.savingActiveLook())
        }
    }

    val mappers = LookTonemap.entries.toList()
    EditorChoice("Tone Mapping", if (look.filmOn) FILM else look.tonemap.label, mappers.map { it.label } + FILM) { i ->
        edit { it.withEditorMapper(mappers.getOrNull(i), luts.map { l -> l.id }) }
    }

    var wheel by remember { mutableIntStateOf(0) }
    var eqMode by remember { mutableIntStateOf(0) }
    var eqColour by remember { mutableIntStateOf(0) }
    var channel by remember { mutableIntStateOf(0) }
    fun rows(l: LookSettings, section: ToneSection, part: String?) =
        toneRows(l, section, part, luts, wheel, eqMode, eqColour).filter { it.key !in videoRows }
    fun changed(section: ToneSection, part: String?) = rows(look, section, part).map { it.state() } != rows(base, section, part).map { it.state() }

    @Composable fun DrawRow(r: ToneRow) = when (r) {
        is ToneRow.Slider -> EditorNumber(r.label, r.value * r.scale, r.min * r.scale, r.max * r.scale, r.step * r.scale,
            r.default * r.scale, digits = r.decimals, unit = r.unit) { x ->
            // Back at the default is the default itself, so the look reads as unchanged again.
            val atDefault = kotlin.math.abs(x / r.scale - r.default) < r.step / 4f
            edit { r.set(it, if (atDefault) r.default else x / r.scale) }
        }
        is ToneRow.Switch -> EditorToggle(r.label, r.on) { on -> if (on != r.on) edit { r.toggle(it) } }
        is ToneRow.Choice -> EditorChoice(r.label, r.options.getOrNull(r.selected) ?: "None", r.options) { i -> edit { r.pick(it, i) } }
        is ToneRow.Header -> Unit
    }
    @Composable fun Draw(list: List<ToneRow>) = list.filter { it.key !in masterRows }.forEach { DrawRow(it) }
    /** A group whose stage has a switch of its own. */
    @Composable fun Switched(title: String, section: ToneSection, part: String) {
        val list = rows(look, section, part)
        val master = list.first { it.key in masterRows } as ToneRow.Switch
        EditorGroup(title, master.on, { on -> if (on != master.on) edit { master.toggle(it) } }, changed(section, part)) { Draw(list) }
    }

    // The camera editor's drawn controls in this editor's plain style, whatever the camera's own style is.
    CompositionLocalProvider(LocalControlSurfaceStyle provides ControlSurfaceStyle.Basic,
        LocalCaptureHaptics provides rememberCaptureHaptics()) {
        Switched("Local tone", ToneSection.Spatial, "Local tone")
        Switched("Dehaze", ToneSection.Spatial, "Dehaze")
        if (look.filmOn) film() else {
            when (look.tonemap) {
                LookTonemap.Ntrl -> Unit
                LookTonemap.AgX -> EditorGroup("AgX", changed = look.tonemap != base.tonemap || look.agx != base.agx) {
                    val presets = AgxPreset.entries
                    EditorChoice("AgX preset", v.agxLooks.firstOrNull { it.base == v.regularAgxPreset() && it.values == v.activeAgxValues() }?.name
                        ?: v.regularAgxPreset().lookLabel,
                        presets.map { it.lookLabel } + v.agxLooks.map { it.name }) {
                        dispatch.invoke(if (it < presets.size) SetAgxPreset(presets[it]) else ApplyAgxLook(v.agxLooks[it - presets.size].id))
                    }
                    agx()
                }
                LookTonemap.TechnicalLut -> EditorGroup(look.tonemap.label, changed = look.technicalLutId != base.technicalLutId) {
                    if (luts.isNotEmpty()) Draw(rows(look, ToneSection.Tonemap, null).filter { it.key == "technicalLut" })
                    if (look.technicalLutId != null) lutProfile()
                    importLut()
                }
                else -> EditorGroup(look.tonemap.label,
                    changed = changed(ToneSection.Tonemap, null) || look.baseCurve != base.baseCurve) {
                    if (look.tonemap == LookTonemap.CustomCurve) {
                        ToneCurveGraph(look.baseCurvePoints, LookSettings.BASE_CURVE_NEUTRAL, 0f..1f, LookSettings.BASE_CURVE_MAX,
                            CaptureColors.AccentSoft, .25f) { points -> edit { it.withBaseCurve(points) } }
                        CurveHint()
                    }
                    Draw(rows(look, ToneSection.Tonemap, null).filter { it.key != "tonemap" })
                }
            }
            val balance = rows(look, ToneSection.Colour, "Balance")
            EditorGroup("Color balance", changed = changed(ToneSection.Colour, "Balance")) {
                // The plain ones first; the shadows / midtones / highlights split and the masks folded.
                val split = { r: ToneRow -> listOf("cbChroma", "cbSaturation", "cbBrilliance").any { r.key.startsWith(it) } }
                val plain = listOf("cbContrast", "saturation", "vibrance", "chroma", "brilliance", "cbHueShift")
                Draw(plain.mapNotNull { key -> balance.firstOrNull { it.key == key } })
                EditorGroup("Shadows, midtones, highlights") { Draw(balance.filter(split)) }
                EditorGroup("Masks") { Draw(balance.filter { !split(it) && it.key !in plain }) }
            }
            EditorGroup("Color wheels", changed = (0..3).any { w ->
                listOf("Luminance", "Hue", "Chroma").any { look[wheelControl(w, it)] != base[wheelControl(w, it)] } }) {
                ToneWheels(look, wheel, { wheel = it }) { hue, chroma ->
                    edit { it.with(wheelControl(wheel, "Hue"), hue).with(wheelControl(wheel, "Chroma"), chroma) }
                }
                Draw(rows(look, ToneSection.Colour, "Wheels"))
            }
            EditorGroup("Color equalizer", changed = LookControl.entries.any { it.name.startsWith("Eq") && look[it] != base[it] }) {
                ToneChips(listOf("HUE", "SATURATION", "BRIGHTNESS"), eqMode) { eqMode = it }
                ToneEqualizerStrip(look, eqMode, eqColour, { eqColour = it }) { colour, x -> edit { it.with(eqControl(eqMode, colour), x) } }
                Draw(rows(look, ToneSection.Colour, "Equalizer"))
            }
            Switched("Gamut limit", ToneSection.Colour, "Limit")
            EditorGroup("Curves", changed = look.curves != base.curves) {
                ToneChips(listOf("L", "R", "G", "B"), channel) { channel = it }
                ToneCurveGraph(look.curves.channel(channel), GradingCurves.IDENTITY, GradingCurves.SPAN_MIN..GradingCurves.SPAN_MAX,
                    GradingCurves.MAX_POINTS,
                    listOf(CaptureColors.AccentSoft, Color(0xFFE5564B), Color(0xFF5BC26A), Color(0xFF5A8DEB))[channel], 2f, stops = true
                ) { points -> edit { it.copy(curves = it.curves.with(channel, points)) } }
                CurveHint()
            }
            if (luts.isNotEmpty()) EditorGroup("Look LUT", changed = changed(ToneSection.Lut, null)) {
                Draw(rows(look, ToneSection.Lut, null))
            }
        }
    }
}

@Composable
private fun CurveHint() = Text("Tap adds a point, double tap straightens. Drag a point out to remove it.",
    style = EditorLabelStyle.copy(fontSize = EditorHeadingStyle.fontSize), color = Color.White.copy(alpha = .55f),
    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
