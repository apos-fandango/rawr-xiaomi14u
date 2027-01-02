package com.rawr.camera.video

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.LruCache
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawr.camera.burst.Badge
import com.rawr.camera.burst.BarItem
import com.rawr.camera.burst.BurstStore
import com.rawr.camera.burst.developWith
import com.rawr.camera.ui.CaptureColors
import com.rawr.camera.ui.CaptureTheme
import com.rawr.camera.ui.X14uSegments
import com.rawr.camera.ui.X14uSheet
import com.rawr.camera.ui.X14uSheetDivider
import com.rawr.camera.ui.X14uSheetLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * X14U (Jan 2, 2027; the user's idea, approved mockup): the RAW videos: play, develop a frame, convert to CinemaDNG,
 * delete, without a file manager. Opened by Video's gallery button while RAW video is on, and from Settings. Laid out as
 * the burst viewer.
 */
class RawClipsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CaptureTheme { RawClipsScreen(onExit = ::finish) } }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, RawClipsActivity::class.java)
    }
}

private val Bg = Color(0xFF0B0B0B)
private val Card = Color(0xFF161514)
private val Line = Color(0xFF2A2A2A)
private val Muted = Color(0xFF8D8A85)
private val Ink = Color(0xFF1A1A1A)
private val Mono = FontFamily.Monospace

private typealias Clip = RawVideoConversion.Clip

private fun day(at: Long): String = SimpleDateFormat("d MMM · HH:mm:ss", Locale.getDefault()).format(Date(at))

/** "Converted", "Not converted", or how far an interrupted conversion came. */
private fun convertedText(dngs: Int, frames: Int?): String = when {
    dngs == 0 -> "Not converted"
    frames != null && dngs < frames -> "$dngs of $frames DNGs"
    else -> "Converted"
}

@Composable
private fun RawClipsScreen(onExit: () -> Unit) {
    val context = LocalContext.current
    val conversion by RawVideoConversion.state.collectAsState()
    var clips by remember { mutableStateOf<List<Clip>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Clip?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { RawClips.cleanup(context) } }
    // Again when a conversion ends: it may have deleted its clip.
    LaunchedEffect(reload, conversion.running) {
        val found = withContext(Dispatchers.IO) { RawVideoConversion.clips(context) }
        clips = found
        if (open != null && found.none { it.uri == open?.uri }) open = null
    }
    val all = clips.orEmpty()
    Box(Modifier.fillMaxSize().background(Bg)) {
        val shown = open
        if (shown == null) {
            BackHandler(onBack = onExit)
            ClipList(clips, conversion, reload, list, onExit, onOpen = { open = it }) { chosen ->
                deleteClips(context, chosen)
                reload++
            }
        } else {
            BackHandler { open = null }
            val at = all.indexOfFirst { it.uri == shown.uri }
            ClipView(
                shown, conversion, reload,
                previous = all.getOrNull(at - 1)?.takeIf { at > 0 }?.let { { open = it } },
                next = all.getOrNull(at + 1)?.takeIf { at >= 0 }?.let { { open = it } },
                onBack = { open = null }
            ) {
                deleteClips(context, listOf(shown))
                open = null
                reload++
            }
        }
    }
}

private suspend fun deleteClips(context: Context, chosen: List<Clip>) {
    val gone = withContext(Dispatchers.IO) { RawClips.delete(context, chosen) }
    if (gone < chosen.size) Toast.makeText(context, "Couldn't delete ${chosen.size - gone} of ${chosen.size}", Toast.LENGTH_LONG).show()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipList(
    clips: List<Clip>?, conversion: RawVideoConversion.State, reload: Int,
    list: androidx.compose.foundation.lazy.LazyListState, onExit: () -> Unit, onOpen: (Clip) -> Unit,
    onDelete: suspend (List<Clip>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ticked by remember { mutableStateOf(setOf<Clip>()) }
    val selecting = ticked.isNotEmpty()
    var confirm by remember { mutableStateOf(false) }
    val free by produceState(0L, clips, conversion.running) { value = withContext(Dispatchers.IO) { RawClips.freeBytes() } }
    fun busy(clip: Clip) = conversion.running && conversion.clip == clip.name
    fun tick(clip: Clip) {
        if (busy(clip)) Toast.makeText(context, "Still converting this one", Toast.LENGTH_SHORT).show()
        else ticked = if (clip in ticked) ticked - clip else ticked + clip
    }
    BackHandler(enabled = selecting) { ticked = emptySet() }
    val rows = clips.orEmpty()
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                val possible = rows.filterNot(::busy).toSet()
                Text("Cancel", color = Color.White, fontSize = 16.sp, modifier = Modifier.width(72.dp).clickable { ticked = emptySet() })
                Text("${ticked.size} selected", color = CaptureColors.Accent, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                Text(if (ticked == possible) "None" else "All", color = Color.White, fontSize = 16.sp, textAlign = TextAlign.End,
                    modifier = Modifier.width(72.dp).clickable { ticked = if (ticked == possible) emptySet() else possible })
            } else {
                Text("←  Back", color = Color.White, fontSize = 16.sp, maxLines = 1,
                    modifier = Modifier.width(72.dp).clickable(onClick = onExit))
                Text("RAW videos", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(72.dp))
            }
        }
        if (clips == null) return@Column
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nothing yet. Turn on Record RAW in Settings, Video Encoder.", color = Muted, fontSize = 13.sp, maxLines = 1)
            }
            return@Column
        }
        Text("${rows.size} ${if (rows.size == 1) "clip" else "clips"} · ${BurstStore.sizeText(rows.sumOf { it.bytes })} · " +
            "${BurstStore.sizeText(free)} free", color = Muted, fontSize = 12.sp, maxLines = 1, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp))
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(rows, key = { it.uri.toString() }) { clip ->
                val on = clip in ticked
                Row(
                    Modifier.fillMaxWidth().background(Card, RoundedCornerShape(14.dp))
                        .border(if (on) 2.dp else 1.dp, if (on) CaptureColors.Accent else Line, RoundedCornerShape(14.dp))
                        .combinedClickable(onClick = { if (selecting) tick(clip) else onOpen(clip) }, onLongClick = { tick(clip) })
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) { ClipRow(clip, conversion, reload, selecting, on) }
            }
        }
        if (selecting) Text(
            "Delete ${ticked.size} · ${BurstStore.sizeText(ticked.sumOf { it.bytes })}",
            color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                .background(CaptureColors.Accent, RoundedCornerShape(14.dp))
                .clickable { confirm = true }.testTag("raw_clips_delete").padding(vertical = 14.dp)
        )
    }
    if (confirm && selecting) DeleteDialog(ticked.toList(), onDismiss = { confirm = false }) {
        val chosen = ticked.toList()
        confirm = false
        ticked = emptySet()
        scope.launch { onDelete(chosen) }
    }
}

@Composable
private fun DeleteDialog(clips: List<Clip>, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (clips.size == 1) "Delete this RAW clip?" else "Delete these ${clips.size} RAW clips?") },
    text = { Text("Frees ${BurstStore.sizeText(clips.sumOf { it.bytes })}. Converted DNGs stay.") },
    confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
)

@Composable
private fun androidx.compose.foundation.layout.RowScope.ClipRow(
    clip: Clip, conversion: RawVideoConversion.State, reload: Int, selecting: Boolean, on: Boolean
) {
    val context = LocalContext.current
    val details by produceState<RawClips.Details?>(null, clip.uri, clip.bytes) {
        value = withContext(Dispatchers.IO) { RawClips.details(context, clip) }
    }
    val picture by produceState<Bitmap?>(null, clip.uri, clip.bytes) {
        value = withContext(Dispatchers.IO) { RawClips.thumbnail(context, clip)?.let { BurstStore.decode(it, 500) } }
    }
    val dngs by produceState<Int?>(null, clip.uri, conversion.running, reload) {
        value = withContext(Dispatchers.IO) { RawVideoConversion.dngs(context, clip) }
    }
    Box(Modifier.size(112.dp, 84.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C1A17)), contentAlignment = Alignment.BottomEnd) {
        picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        details?.let {
            Text(RawClips.clock(it.seconds), color = Color.White, fontSize = 11.sp, modifier = Modifier.padding(5.dp)
                .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
        }
    }
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) {
        Text(details?.startedAt?.takeIf { it > 0 }?.let(::day) ?: clip.name, color = Color.White, fontSize = 15.sp, maxLines = 1)
        Text(listOfNotNull(details?.let { "${it.fps} fps" }, BurstStore.sizeText(clip.bytes)).joinToString(" · "), color = Muted, fontSize = 12.sp)
        if (conversion.running && conversion.clip == clip.name) {
            Text(if (conversion.total > 0) "Converting ${conversion.done} of ${conversion.total}" else "Converting", color = CaptureColors.Accent, fontSize = 12.sp, maxLines = 1)
            Progress(conversion.done / conversion.total.coerceAtLeast(1).toFloat())
        } else dngs?.let { Text(convertedText(it, details?.frames), color = Muted, fontSize = 12.sp, maxLines = 1) }
    }
    if (selecting) Box(
        Modifier.padding(end = 6.dp).size(24.dp).background(if (on) CaptureColors.Accent else Color.Transparent, CircleShape)
            .border(1.5.dp, if (on) CaptureColors.Accent else Muted, CircleShape),
        contentAlignment = Alignment.Center
    ) { if (on) Text("✓", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
}

@Composable
private fun Progress(fraction: Float) {
    Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).background(Line, RoundedCornerShape(2.dp))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(3.dp).background(CaptureColors.Accent, RoundedCornerShape(2.dp)))
    }
}

/** Frames developed ahead of the one playing, by this many threads (a 12 MP frame takes one some 50 to 100 ms). */
private const val PLAY_THREADS = 5
private const val PLAY_AHEAD = 15
private const val PLAY_SIDE = 900

@Composable
private fun ClipView(
    clip: Clip, conversion: RawVideoConversion.State, reload: Int, previous: (() -> Unit)?, next: (() -> Unit)?,
    onBack: () -> Unit, onDelete: suspend () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    var unreadable by remember(clip.uri) { mutableStateOf(false) }
    val details by produceState<RawClips.Details?>(null, clip.uri) {
        value = null
        value = withContext(Dispatchers.IO) { RawClips.details(context, clip) }
        unreadable = value == null
    }
    val dngs by produceState<Int?>(null, clip.uri, conversion.running, reload) {
        value = withContext(Dispatchers.IO) { RawVideoConversion.dngs(context, clip) }
    }
    val n = details?.frames ?: 0
    val fps = details?.fps ?: 30
    var position by remember(clip.uri) { mutableIntStateOf(0) }
    var playing by remember(clip.uri) { mutableStateOf(false) }
    var picture by remember(clip.uri) { mutableStateOf<Bitmap?>(null) }
    var sheet by remember(clip.uri) { mutableStateOf(false) }
    var confirm by remember(clip.uri) { mutableStateOf(false) }
    val converting = conversion.running && conversion.clip == clip.name

    // Standing still or scrubbing: the newest position, one after another (older ones are skipped), then a sharper one.
    LaunchedEffect(clip.uri, n) {
        if (n > 0) snapshotFlow { position.takeIf { !playing } }.conflate().collect { at ->
            if (at != null) withContext(Dispatchers.IO) { RawClips.picture(context, clip, at, PLAY_SIDE) }?.let { if (!playing) picture = it }
        }
    }
    LaunchedEffect(clip.uri, n) {
        if (n > 0) snapshotFlow { position.takeIf { !playing } }.collectLatest { at ->
            delay(300L)
            if (at != null) withContext(Dispatchers.IO) { RawClips.picture(context, clip, at, 2048) }?.let { if (!playing && position == at) picture = it }
        }
    }
    // Playing: developed as it goes, by the clock; what the phone can't make in time is skipped, the speed stays right.
    LaunchedEffect(clip.uri, playing) {
        if (!playing || n < 2) return@LaunchedEffect
        if (position >= n - 1) position = 0
        val from = position
        val ready = ConcurrentHashMap<Int, Bitmap>()
        val due = AtomicInteger(from)
        val claim = Any()
        var free = from
        coroutineScope {
            val workers = List(PLAY_THREADS) {
                launch(Dispatchers.IO) {
                    while (isActive) {
                        val i = synchronized(claim) { maxOf(free, due.get()).also { free = it + 1 } }
                        if (i >= n) break
                        while (isActive && i > due.get() + PLAY_AHEAD) delay(4L)
                        if (!isActive) break
                        RawClips.picture(context, clip, i, PLAY_SIDE)?.let { if (i >= due.get()) ready[i] = it }
                    }
                }
            }
            var waited = 0
            while (ready.size < minOf(6, n - from) && waited < 100) { delay(15L); waited++ }
            val start = withFrameNanos { it }
            var last = from
            while (true) {
                val now = withFrameNanos { it }
                val at = from + ((now - start) / 1e9 * fps).toInt()
                val best = ready.keys.filter { it <= at }.maxOrNull()
                if (best != null && best >= last) {
                    ready[best]?.let { picture = it }
                    last = best
                    position = best
                    ready.keys.removeAll { it <= best }
                }
                due.set(minOf(at + 1, n - 1))
                if (last >= n - 1 || at > n + fps) break
            }
            workers.forEach { it.cancel() }
        }
        position = n - 1
        playing = false
    }

    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(vertical = if (landscape) 4.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", color = Color.White, fontSize = 26.sp, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 8.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                val d = details
                val clock = d?.startedAt?.takeIf { it > 0 }?.let { SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(it)) }
                Text(listOfNotNull(if (clock != null) "RAW $clock" else "RAW", d?.let { "${RawClips.clock(it.seconds)} × ${it.fps} fps" }).joinToString(" · "),
                    color = Color.White, fontFamily = Mono, fontSize = if (landscape) 10.5.sp else 13.sp, maxLines = 1)
                Text(listOfNotNull(d?.let { "${it.frames} frames" }, BurstStore.sizeText(clip.bytes), dngs?.let { convertedText(it, d?.frames) })
                    .joinToString(" · "), color = Muted, fontSize = 11.sp, maxLines = 1)
            }
            listOf("«" to previous, "»" to next).forEach { (sign, go) ->
                Text(sign, color = Color.White.copy(alpha = if (go != null) 1f else .25f), fontSize = 24.sp,
                    modifier = Modifier.clickable(enabled = go != null) { go?.invoke() }.padding(horizontal = 9.dp))
            }
        }
    }
    val frame: @Composable (Modifier) -> Unit = { placement ->
        Box(placement, contentAlignment = Alignment.Center) {
            picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                ?: Text(if (unreadable) "This clip can't be read" else "…", color = Muted, fontSize = 13.sp)
            if (n > 0) Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Badge("${RawClips.clock(position / fps.toDouble(), tenths = true)} / ${RawClips.clock(n / fps.toDouble(), tenths = true)}", Color.White)
            }
            if (converting) Column(
                Modifier.align(Alignment.BottomCenter).padding(10.dp).fillMaxWidth()
                    .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (conversion.total > 0) "Converting · ${conversion.done} of ${conversion.total}" else "Converting",
                        color = Color.White, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    Text("Stop", color = CaptureColors.Accent, fontSize = 13.sp,
                        modifier = Modifier.clickable { RawVideoConversion.cancel() }.padding(start = 8.dp))
                }
                Progress(conversion.done / conversion.total.coerceAtLeast(1).toFloat())
            }
        }
    }
    val controls: @Composable () -> Unit = {
        if (n > 0) {
            Ruler(n, fps, position) { playing = false; position = it }
            Spacer(Modifier.height(if (landscape) 6.dp else 8.dp))
            Strip(clip, n, position, if (landscape) 48 else 52) { playing = false; position = it }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = if (landscape) 2.dp else 6.dp), horizontalArrangement = Arrangement.SpaceAround) {
            BarItem(if (playing) "❚❚" else "▶", if (playing) "Pause" else "Play", enabled = n > 1) { playing = !playing }
            BarItem("◎", "Develop", enabled = n > 0) {
                playing = false
                scope.launch {
                    val dng = withContext(Dispatchers.IO) { RawClips.frameDng(context, clip, position) }
                    if (dng == null || !developWith(context, dng)) toast("Couldn't open the RAW")
                }
            }
            BarItem("⇥", "Convert", accent = sheet, enabled = n > 0 && !converting) {
                playing = false
                if (conversion.running) toast("Still converting another clip") else sheet = true
            }
            BarItem("✕", "Delete", enabled = !converting) { playing = false; confirm = true }
        }
        Spacer(Modifier.height(4.dp))
    }
    if (landscape) Row(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
        frame(Modifier.weight(.63f).fillMaxHeight())
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(.37f).fillMaxHeight()) {
            header()
            Spacer(Modifier.weight(1f))
            controls()
        }
    } else Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp)) {
        header()
        frame(Modifier.fillMaxWidth().weight(1f).padding(vertical = 6.dp))
        controls()
    }
    if (sheet) Box(
        if (landscape) Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(10.dp)
        else Modifier.fillMaxSize().navigationBarsPadding().padding(10.dp),
        contentAlignment = if (landscape) Alignment.BottomEnd else Alignment.BottomCenter
    ) {
        Box(if (landscape) Modifier.fillMaxWidth(.4f).verticalScroll(rememberScrollState()) else Modifier) {
            ConvertSheet(clip, n, again = (dngs ?: 0) > 0, onClose = { sheet = false })
        }
    }
    if (confirm) DeleteDialog(listOf(clip), onDismiss = { confirm = false }) {
        confirm = false
        scope.launch { onDelete() }
    }
}

@Composable
private fun ConvertSheet(clip: Clip, frames: Int, again: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    var compressed by remember { mutableStateOf(RawVideoConversion.compressed(context)) }
    var deleteAfter by remember { mutableStateOf(false) }
    val free by produceState(-1L) { value = withContext(Dispatchers.IO) { RawClips.freeBytes() } }
    val needed = RawClips.needed(clip.bytes, frames, compressed)
    // A gigabyte is left for the phone. The DNGs of an earlier conversion go first, so they only help.
    val fits = free < 0 || free > needed + 1_000_000_000L
    X14uSheet("CONVERT TO CINEMADNG", onClose) {
        X14uSheetLabel("DNGs")
        X14uSegments(listOf("Compressed", "For older apps"), if (compressed) 0 else 1, { compressed = it == 0 })
        X14uSheetLabel("After converting, the .rraw file")
        X14uSegments(listOf("Keep", "Delete"), if (deleteAfter) 1 else 0, { deleteAfter = it == 1 })
        X14uSheetDivider()
        Text(
            if (!fits) "Needs ${BurstStore.sizeText(needed)}, only ${BurstStore.sizeText(free)} free"
            else if (again) "$frames DNGs, ${BurstStore.sizeText(needed)} · replaces the earlier ones"
            else "$frames DNGs · needs ${BurstStore.sizeText(needed)}" + if (free >= 0) ", ${BurstStore.sizeText(free)} free" else "",
            color = if (fits) Color.White.copy(alpha = .7f) else CaptureColors.Accent, fontSize = 12.sp, maxLines = 1
        )
        X14uSegments(listOf("Cancel", "Convert"), null, { i ->
            onClose()
            if (i == 1) {
                RawVideoConversion.setCompressed(context, compressed)
                if (!RawVideoConversion.start(context, clip, deleteAfter))
                    Toast.makeText(context, "Still converting another clip", Toast.LENGTH_SHORT).show()
            }
        }, enabled = { it == 0 || fits }, emphasis = 1)
    }
}

/** The clip's length as a ruler, as in the burst viewer: tap or drag to go there. */
@Composable
private fun Ruler(frames: Int, fps: Int, position: Int, onPosition: (Int) -> Unit) {
    fun at(x: Float, width: Float) = (x / width * frames).toInt().coerceIn(0, frames - 1)
    val accent = CaptureColors.Accent
    Column(Modifier.fillMaxWidth().background(Color(0xFF141312), RoundedCornerShape(14.dp)).border(1.dp, Line, RoundedCornerShape(14.dp))
        .padding(horizontal = 12.dp, vertical = 8.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(56.dp).testTag("raw_clip_ruler")
                .pointerInput(frames) { detectTapGestures { onPosition(at(it.x, size.width.toFloat())) } }
                .pointerInput(frames) { detectDragGestures { change, _ -> onPosition(at(change.position.x, size.width.toFloat())) } }
        ) {
            val ticks = minOf(frames, 100)
            val step = size.width / ticks
            val bottom = size.height * .82f
            for (i in 0 until ticks) {
                val x = step * (i + .5f)
                val tall = i % 10 == 0
                drawLine(Color(0xFFBDBDBD).copy(alpha = if (tall) .7f else .4f), Offset(x, if (tall) 8f else size.height * .2f), Offset(x, bottom), 1.dp.toPx())
            }
            val x = size.width * (position + .5f) / frames
            drawLine(accent, Offset(x, 0f), Offset(x, bottom + 2.dp.toPx()), 3.dp.toPx())
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("0:00", color = Muted, fontFamily = Mono, fontSize = 10.sp)
            Text(RawClips.clock(frames / fps.toDouble()), color = Muted, fontFamily = Mono, fontSize = 10.sp)
        }
    }
}

/** Up to sixty pictures from the whole clip. */
@Composable
private fun Strip(clip: Clip, frames: Int, position: Int, side: Int, onPosition: (Int) -> Unit) {
    val context = LocalContext.current
    val step = RawClips.stripStep(frames)
    val count = (frames + step - 1) / step
    val here = (position / step).coerceIn(0, count - 1)
    val state = rememberLazyListState()
    val made = remember(clip.uri) { LruCache<Int, Bitmap>(60) }
    LaunchedEffect(here) { state.animateScrollToItem((here - 3).coerceAtLeast(0)) }
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(count) { i ->
            val small by produceState(made.get(i), clip.uri, i) {
                if (value == null) value = withContext(Dispatchers.IO) { RawClips.picture(context, clip, i * step, 128) }?.also { made.put(i, it) }
            }
            Box(Modifier.size(side.dp).border(2.dp, if (i == here) CaptureColors.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                .padding(2.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF1C1A17)).clickable { onPosition(i * step) }) {
                small?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
    }
}
