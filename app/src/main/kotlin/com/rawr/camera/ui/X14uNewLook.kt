package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.rawr.camera.model.LookQuickItem
import com.rawr.camera.model.Orientation
import com.rawr.camera.settings.model.AgxLookData
import com.rawr.camera.settings.model.LookSettings
import com.rawr.camera.settings.model.LookTonemap

/** What a new look starts from: a tone mapper (a clean look on it) or a copy of a saved look. */
internal sealed interface NewLookStart {
    data class Mapper(val tonemap: LookTonemap) : NewLookStart
    data class Copy(val id: String) : NewLookStart
}

/** The look [start] gives ([lutId]: a Technical LUT's first LUT; [looks]: the saved looks by id). */
internal fun NewLookStart.look(looks: Map<String, LookSettings>, lutId: String?): LookSettings? = when (this) {
    is NewLookStart.Copy -> looks[id]
    is NewLookStart.Mapper -> LookSettings(
        tonemap = tonemap,
        agx = if (tonemap == LookTonemap.AgX) AgxLookData.Rawr else null,
        technicalLutId = if (tonemap == LookTonemap.TechnicalLut) lutId else null
    )
}

/**
 * X14U Rextone (Dec 22, user's mockup): the Looks strip's +. A panel in the editor's place: Tone look or Film look,
 * then what it starts from: a tone mapper (a clean look on it) or a copy of one of the looks (hidden ones left out,
 * the one in use first). Each tap shows on the viewfinder; Edit › opens the editor on the new look, ✕ puts back the
 * look there was.
 */
@Composable
internal fun X14uNewLookPanel(
    film: Boolean,
    /** The new look's number for each kind ("L4", "F3"). */
    toneNumber: String,
    filmNumber: String,
    /** Film looks can be made (Rextone keeps film recipes as film looks). */
    filmAvailable: Boolean,
    mappers: List<LookTonemap>,
    toneLooks: List<LookQuickItem>,
    filmLooks: List<LookQuickItem>,
    activeId: String?,
    picked: NewLookStart?,
    orientation: Orientation,
    onKind: (Boolean) -> Unit,
    onPick: (NewLookStart) -> Unit,
    onCancel: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val classic = isClassicStyle()
    val accent = CaptureColors.Accent
    val heading = if (classic) ClassicColors.Copper else Color.White.copy(alpha = .6f)
    Column(
        modifier
            .then(if (classic) Modifier.classicPanel(corner = 0.dp, opaque = true) else Modifier.background(X14uPanelStyle.Panel.copy(alpha = 1f)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("x14u_new_look")
    ) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            X14uTextRoundButton("✕", false, orientation, onCancel)
            Text("NEW LOOK", fontFamily = X14uFont, fontSize = dpText(14f), modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                color = if (classic) ClassicColors.Copper else Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text("Edit ›", fontFamily = X14uFont, fontSize = dpText(14f), color = accent,
                modifier = Modifier.clickable(enabled = picked != null) { onEdit() }.padding(horizontal = 10.dp, vertical = 10.dp)
                    .testTag("x14u_new_look_edit"))
        }
        X14uSegments(
            labels = listOf("Tone look · $toneNumber", "Film look · $filmNumber"),
            selected = if (film) 1 else 0,
            onSelect = { onKind(it == 1) },
            enabled = { it == 0 || filmAvailable }
        )
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            @Composable
            fun label(text: String) = Text(text, fontFamily = CaptureMono, fontSize = dpText(11f), color = heading,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp))
            if (!film) {
                label("FROM A TONE MAPPER")
                X14uTiles(
                    count = mappers.size, columns = 3,
                    isOn = { picked == NewLookStart.Mapper(mappers[it]) },
                    title = { mappers[it].label },
                    subtitle = { null },
                    onTap = { onPick(NewLookStart.Mapper(mappers[it])) }
                )
            }
            val list = (if (film) filmLooks else toneLooks).sortedBy { if (it.id == activeId) 0 else 1 }
            if (list.isNotEmpty()) {
                label(if (film) "COPY A FILM LOOK" else "OR COPY A LOOK")
                X14uTiles(
                    count = list.size, columns = 3,
                    isOn = { picked == NewLookStart.Copy(list[it].id) },
                    title = { list[it].name },
                    subtitle = { list[it].number + if (list[it].id == activeId) " · in use" else "" },
                    onTap = { onPick(NewLookStart.Copy(list[it].id)) }
                )
            }
        }
    }
}
