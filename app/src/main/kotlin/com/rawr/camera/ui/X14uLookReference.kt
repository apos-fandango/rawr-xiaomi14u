package com.rawr.camera.ui

import android.app.Application
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.rawr.camera.renderer.RenderJob
import com.rawr.camera.renderer.RendererCanvas
import com.rawr.camera.renderer.RendererPreviewSession
import com.rawr.camera.renderer.RendererViewport
import com.rawr.camera.rextone.RextoneSession
import com.rawr.camera.settings.model.LookReference
import com.rawr.camera.settings.model.SettingsValues
import com.rawr.camera.storage.PickFiles
import com.rawr.camera.storage.launchPicker
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * X14U Rextone REF (Dec 22, user's mockup): the editors' picture can show a reference DNG instead of the live
 * viewfinder, with the look in use on it, rendered by the renderer's own preview session (Ed's [RextoneSession], #230).
 * Up to [LookReference.MAX] pictures of about 12.5 MP each, the same for every look, kept on this phone only. A strip
 * under the picture picks one (hold to remove, + adds a DNG); the grid button shows every reference at once with the
 * look (Ed's contact sheet).
 */
internal class LookRefStage(
    val session: RextoneSession,
    val references: List<LookReference>,
    val available: Set<String>,
    val selectedId: String?,
    val select: (String) -> Unit,
    val add: () -> Unit,
    val remove: (LookReference) -> Unit,
    val job: RenderJob?,
    val preview: RendererPreviewSession?
)

private val DNG_TYPES = arrayOf("image/x-adobe-dng", "image/dng", "image/x-dng")

/** Ed's rememberRextoneStage, on the capture screen's settings (a flow, read only while REF is on). */
@Composable
internal fun rememberLookRefStage(
    settings: StateFlow<SettingsValues>,
    onReferences: (List<LookReference>) -> Unit
): LookRefStage {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun toast(text: String?) { if (!text.isNullOrBlank()) Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    val session = remember { RextoneSession(context.applicationContext as Application, ::toast) }
    DisposableEffect(session) { onDispose { session.close() } }
    val values by settings.collectAsState()
    val latest by rememberUpdatedState(values)
    val refs = values.rextoneReferences
    var selectedId by remember { mutableStateOf(lastReferenceShown) }
    val jobs by session.available.collectAsState()
    val job by session.job.collectAsState()
    val preview by session.preview.collectAsState()
    val have = remember(jobs) { jobs.filter { it.isReference }.map { it.id }.toSet() }
    LaunchedEffect(refs) { if (selectedId == null || refs.none { it.id == selectedId }) selectedId = refs.firstOrNull()?.id }
    LaunchedEffect(selectedId) {
        lastReferenceShown = selectedId
        if (!session.select(selectedId)) toast("This picture is no longer on the phone. Remove it and pick it again.")
    }
    val look = values.effectiveLook()
    LaunchedEffect(look, values.rawrBaseTone, values.srgbTone, values.rec709Tone, values.agxTone, values.userLutProfiles, job?.id) {
        session.applyLook(latest)
    }
    val picker = rememberLauncherForActivityResult(PickFiles()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            var list = latest.rextoneReferences
            val room = (LookReference.MAX - list.size).coerceAtLeast(0)
            if (uris.size > room) toast("Only ${LookReference.MAX} pictures fit; the first $room were added")
            for (uri in uris.take(room)) {
                runCatching { session.add(uri, latest) }
                    .onSuccess { ref ->
                        list = list + ref
                        onReferences(list)
                        selectedId = ref.id
                    }
                    .onFailure { toast(it.message ?: "Could not use this file") }
            }
        }
    }
    return LookRefStage(
        session, refs, have, selectedId, { selectedId = it },
        {
            if (refs.size >= LookReference.MAX) toast("Up to ${LookReference.MAX} pictures")
            else picker.launchPicker(context, DNG_TYPES)
        },
        { ref -> onReferences(latest.rextoneReferences - ref); scope.launch { session.delete(ref.id) } },
        job, preview
    )
}

/** The reference shown last, so REF opens on it again (this app run). */
private var lastReferenceShown: String? = null

/**
 * The reference histograms behind the curves (user, Dec 22: R, G and B too): luminance and linear R, G, B of the
 * reference, 72 quarter-stop bins over -10..+8 stops around mid-grey (exposed like Ed's scene histogram), made once and
 * kept next to the copy. A reference doesn't change while it is edited, so its histogram doesn't either.
 */
@Composable
internal fun lookRefHistogram(stage: LookRefStage): LookHistogram? {
    val context = LocalContext.current
    val id = stage.selectedId
    val values by produceState<IntArray?>(null, id, stage.available) {
        value = id?.let { referenceHistogram(context, it) }
    }
    // The finished picture's histogram: counted on the rendered reference whenever a new frame of it is shown.
    val preview = stage.preview
    val frame = preview?.state?.collectAsState()?.value?.frame?.bitmap
    val result by produceState<Pair<FloatArray, Float>?>(null, frame) {
        value = frame?.let { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { resultHistogram(it) } }
    }
    val v = values ?: return null
    val n = LookHistogram.BINS
    if (v.size != 4 * n + 5) return null
    val bins = (0 until 4).map { c ->
        val total = (0 until n).sumOf { v[c * n + it] }.toFloat().takeIf { it > 0f } ?: 1f
        FloatArray(n) { v[c * n + it] / total }
    }
    return LookHistogram(
        bins, FloatArray(4) { v[4 * n + it] / 1e6f },
        clipStops = v[4 * n + 4] / 1000f,
        result = result?.first, resultClipped = result?.second ?: 0f
    )
}

/** Display luma (Rec. 709 weights on the 8-bit values) in [LookHistogram.RESULT_BINS] bins, and the share with a channel at 255. */
private fun resultHistogram(frame: Bitmap): Pair<FloatArray, Float>? {
    if (frame.isRecycled) return null
    val scale = 192f / maxOf(frame.width, frame.height)
    val small = if (scale < 1f) runCatching {
        Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), false)
    }.getOrNull() ?: return null else frame
    val px = IntArray(small.width * small.height)
    small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
    val bins = FloatArray(LookHistogram.RESULT_BINS)
    var clipped = 0
    for (c in px) {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        val y = (0.2126f * r + 0.7152f * g + 0.0722f * b).toInt().coerceIn(0, 255)
        bins[minOf(LookHistogram.RESULT_BINS - 1, y * LookHistogram.RESULT_BINS / 256)] += 1f
        if (r == 255 || g == 255 || b == 255) clipped++
    }
    val total = px.size.toFloat().coerceAtLeast(1f)
    for (i in bins.indices) bins[i] /= total
    return bins to clipped / total
}

private suspend fun referenceHistogram(context: android.content.Context, id: String): IntArray? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val store = com.rawr.camera.renderer.RendererStore.get(context.applicationContext)
            val job = store.jobs.value.firstOrNull { it.id == id } ?: return@runCatching null
            val input = store.inputFile(job).takeIf { it.exists() } ?: return@runCatching null
            val cache = java.io.File(input.parentFile, "scene_hist_rgb.txt")
            runCatching { cache.readText().split(',').map { it.trim().toInt() }.toIntArray() }.getOrNull()
                ?.takeIf { it.size == 4 * LookHistogram.BINS + 5 }?.let { return@runCatching it }
            val bins = com.rawr.camera.renderer.library.ConvertNative.sceneHistogramRgb(input.path, 256) ?: return@runCatching null
            runCatching { cache.writeText(bins.joinToString(",")) }
            bins
        }.getOrNull()
    }

/** LIVE / REF over the picture's top left corner. */
@Composable
internal fun X14uLookRefSwitch(ref: Boolean, onRef: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val classic = isClassicStyle()
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val text = if (classic) ClassicColors.Engraved else Color.White
    Row(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF0C0B0A).copy(alpha = .75f)).testTag("x14u_look_ref_switch"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf("LIVE" to false, "REF" to true).forEach { (label, value) ->
            val on = ref == value
            Text(label, fontFamily = CaptureMono, fontSize = dpText(11f), color = if (on) Color(0xFF111111) else text,
                modifier = Modifier
                    .background(if (on) accent else Color.Transparent)
                    .clickable { if (!on) { haptics.selection(); onRef(value) } }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("x14u_look_ref_${label.lowercase()}"))
        }
    }
}

/**
 * The picture in REF: the reference with the look (pinch to zoom, as the renderer's viewer), the strip under it, and
 * the grid button for the contact sheet ([sheet]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun X14uLookReferencePicture(
    stage: LookRefStage,
    settings: StateFlow<SettingsValues>,
    sheet: Boolean,
    onSheet: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val classic = isClassicStyle()
    val accent = CaptureColors.Accent
    val dim = if (classic) ClassicColors.EngravedDim else Color.White.copy(alpha = .55f)
    val track = if (classic) ClassicColors.Glass else X14uPanelStyle.Track
    Box(modifier.background(Color.Black).testTag("x14u_look_ref_picture")) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (sheet) LookRefSheet(stage, settings, { stage.select(it); onSheet(false) }, track, accent, Modifier.fillMaxSize())
                else LookRefViewer(stage, dim, Modifier.fillMaxSize())
            }
            if (!sheet) LookRefStrip(stage, track, accent, dim)
        }
        if (stage.references.isNotEmpty()) Box(
            Modifier.align(Alignment.TopEnd).padding(10.dp).size(40.dp).clip(CircleShape)
                .background(if (sheet) accent else Color(0xFF0C0B0A).copy(alpha = .75f))
                .clickable { onSheet(!sheet) }
                .semantics { contentDescription = if (sheet) "Back to the picture" else "Every reference with the look" }
                .testTag("x14u_look_ref_sheet"),
            contentAlignment = Alignment.Center
        ) {
            Text("▦", fontSize = dpText(19f), color = if (sheet) Color(0xFF111111) else if (classic) ClassicColors.Engraved else Color.White)
        }
    }
}

/** The reference picture with the look; with no reference yet, a button to add one. */
@Composable
private fun LookRefViewer(stage: LookRefStage, dim: Color, modifier: Modifier) {
    val job = stage.job
    val preview = stage.preview
    Box(modifier, contentAlignment = Alignment.Center) {
        if (job != null && preview != null) {
            val shown by preview.state.collectAsState()
            var zoom by remember(job.id) { mutableStateOf(1f) }
            var offset by remember(job.id) { mutableStateOf(Offset.Zero) }
            var canvas by remember(job.id) { mutableStateOf(IntSize(1, 1)) }
            var viewport by remember(job.id) { mutableStateOf(IntSize(1, 1)) }
            val view = RendererViewport(zoom, offset.x, offset.y, viewport.width, viewport.height, canvas.width, canvas.height)
            LaunchedEffect(preview, view) { preview.updateViewport(view) }
            RendererCanvas(Modifier.fillMaxSize(), job, shown, view, null, false,
                { z, o -> zoom = z; offset = o }, { viewport = it }, { canvas = it }, showActivity = false)
        } else if (stage.references.isEmpty()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add a DNG", fontFamily = X14uFont, fontSize = dpText(14f), color = CaptureColors.Accent,
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).border(1.dp, CaptureColors.Accent, RoundedCornerShape(18.dp))
                        .clickable(onClick = stage.add).padding(horizontal = 18.dp, vertical = 8.dp).testTag("x14u_look_ref_add_big"))
                Text("Pictures to judge looks on: up to ${LookReference.MAX}, about 12.5 MP each",
                    fontFamily = X14uFont, fontSize = dpText(11f), color = dim, textAlign = TextAlign.Center)
            }
        } else {
            Text("Opening the picture…", fontFamily = X14uFont, fontSize = dpText(12f), color = dim)
        }
    }
}

/** Tap to show, hold to remove (asks), + adds a DNG. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LookRefStrip(stage: LookRefStage, track: Color, accent: Color, dim: Color) {
    var removing by remember { mutableStateOf<LookReference?>(null) }
    removing?.let { ref ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove this picture?") },
            text = { Text(ref.name) },
            confirmButton = { TextButton(onClick = { stage.remove(ref); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } }
        )
    }
    Row(
        Modifier.fillMaxWidth().height(62.dp).background(track).horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp).testTag("x14u_look_ref_strip"),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        stage.references.forEach { ref ->
            val selected = ref.id == stage.selectedId
            val present = ref.id in stage.available
            val picture by produceState<Bitmap?>(null, ref.id, present) { value = if (present) stage.session.thumbnail(ref.id) else null }
            Box(
                Modifier.size(52.dp, 46.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFF1C1A17))
                    .border(2.dp, if (selected) accent else Color.Transparent, RoundedCornerShape(5.dp))
                    .combinedClickable(onClick = { stage.select(ref.id) }, onLongClick = { removing = ref })
                    .semantics { contentDescription = ref.name }
                    .testTag("x14u_look_ref_${ref.id}")
            ) {
                picture?.let {
                    Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                        alpha = if (selected) 1f else .72f)
                }
            }
        }
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(5.dp)).border(1.dp, dim, RoundedCornerShape(5.dp))
                .clickable(onClick = stage.add).semantics { contentDescription = "Add a DNG" }.testTag("x14u_look_ref_add"),
            contentAlignment = Alignment.Center
        ) { Text("+", fontSize = dpText(20f), color = dim) }
    }
}

/**
 * Ed's contact sheet: every reference with the look, rendered one after the other a moment after the look stops
 * changing; the picture already shown is shrunk instead of rendered again. Tap one to open it.
 */
@Composable
private fun LookRefSheet(
    stage: LookRefStage,
    settings: StateFlow<SettingsValues>,
    onPick: (String) -> Unit,
    track: Color,
    accent: Color,
    modifier: Modifier
) {
    val tiles = remember { mutableStateMapOf<String, Bitmap>() }
    val values by settings.collectAsState()
    val latest by rememberUpdatedState(values)
    val look = values.effectiveLook()
    LaunchedEffect(look, values.rawrBaseTone, values.srgbTone, values.rec709Tone, values.agxTone, stage.references, stage.available) {
        if (tiles.isNotEmpty()) kotlinx.coroutines.delay(600)
        val shown = stage.selectedId?.let { id ->
            stage.preview?.state?.value?.takeIf { it.activity.isEmpty() && !it.failed }?.frame?.bitmap?.let { id to it }
        }
        if (shown != null) {
            val (id, frame) = shown
            tiles[id] = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val scale = 480f / maxOf(frame.width, frame.height)
                if (scale >= 1f) frame
                else Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
            }
        }
        for (ref in stage.references) {
            if (ref.id !in stage.available || (shown != null && ref.id == shown.first)) continue
            runCatching { stage.session.sheetTile(ref.id, latest) }.getOrNull()?.let { tiles[ref.id] = it }
        }
    }
    LazyVerticalGrid(
        GridCells.Fixed(3), modifier.background(track).padding(top = 60.dp).testTag("x14u_look_ref_sheet_grid"),
        contentPadding = PaddingValues(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items(stage.references.size) { i ->
            val ref = stage.references[i]
            val selected = ref.id == stage.selectedId
            val thumbnail by produceState<Bitmap?>(null, ref.id) { value = stage.session.thumbnail(ref.id) }
            val tile = tiles[ref.id]
            Box(
                Modifier.fillMaxWidth().aspectRatio(.8f).clip(RoundedCornerShape(4.dp)).background(Color(0xFF1C1A17))
                    .then(if (selected) Modifier.zIndex(1f).border(2.dp, accent, RoundedCornerShape(4.dp)) else Modifier)
                    .clickable { onPick(ref.id) }.testTag("x14u_look_ref_sheet_${ref.id}"),
                contentAlignment = Alignment.Center
            ) {
                (tile ?: thumbnail)?.let {
                    Image(it.asImageBitmap(), ref.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                        alpha = if (tile != null) 1f else .5f)
                } ?: Text("…", color = Color.White.copy(alpha = .5f))
            }
        }
    }
}
