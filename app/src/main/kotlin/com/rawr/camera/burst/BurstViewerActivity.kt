package com.rawr.camera.burst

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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawr.camera.ui.CaptureColors
import com.rawr.camera.ui.CaptureTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * X14U burst library and viewer. Opened from the camera's thumbnail in Burst mode (the last burst) or from the
 * renderer library. Frames live in Rawr's own storage; Export copies the chosen ones to DCIM/Rawr Bursts/.
 */
class BurstViewerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        opened.value = intent.getStringExtra(EXTRA_FOLDER) to 0
        setContent { CaptureTheme { BurstScreen(opened.value, onExit = ::finish) } }
    }

    // Dec 19 (user): the job's notification opens the run it works on, also when the viewer is already open.
    private val opened = androidx.compose.runtime.mutableStateOf<Pair<String?, Int>>(null to 0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_FOLDER)?.let { opened.value = it to opened.value.second + 1 }
    }

    companion object {
        const val EXTRA_FOLDER = "folder"
        fun intent(context: Context, folder: String? = null): Intent =
            Intent(context, BurstViewerActivity::class.java).apply { folder?.let { putExtra(EXTRA_FOLDER, it) } }
    }
}

private val Bg = Color(0xFF0B0B0B)
private val Card = Color(0xFF161514)
private val Line = Color(0xFF2A2A2A)
private val Muted = Color(0xFF8D8A85)
private val PreTint = Color(0xFF8A6A63)
private val Mono = FontFamily.Monospace

/** Decoded frames, shared by the library and viewer (thumbnails ~360 px, views ~1200 px). */
private object FrameCache {
    val cache = object : LruCache<String, Bitmap>(160 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    suspend fun get(file: java.io.File, side: Int): Bitmap? {
        val key = "${file.path}@$side@${file.length()}"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) { BurstStore.decode(file, side) }?.also { cache.put(key, it) }
    }
}

@Composable
private fun FrameImage(
    file: java.io.File?, side: Int, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop,
    detailSide: Int? = null, imageModifier: Modifier = Modifier,
    /** Shown until this view's own decode is in (the playback frame, so scrubbing never flashes empty). */
    placeholder: Bitmap? = null
) {
    var bitmap by remember(file?.path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file?.path, file?.length(), side) { bitmap = file?.let { FrameCache.get(it, side) } }
    // Zoomed in: a sharper decode replaces the view-size one once it's in (the view-size one shows meanwhile).
    var detail by remember(file?.path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file?.path, file?.length(), detailSide) {
        detail = if (detailSide != null && file != null) FrameCache.get(file, detailSide) else null
    }
    Box(modifier.background(Color(0xFF1C1A17)), contentAlignment = Alignment.Center) {
        (detail ?: bitmap ?: placeholder)?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize().then(imageModifier), contentScale = contentScale)
        }
            ?: Text("…", color = Muted)
    }
}

@Composable
private fun BurstScreen(start: Pair<String?, Int>, onExit: () -> Unit) {
    val context = LocalContext.current
    var folder by remember { mutableStateOf(start.first) }
    // A later open request (the job's notification) shows its run.
    LaunchedEffect(start.second) { if (start.second > 0 && start.first != null) folder = start.first }
    var refresh by remember { mutableStateOf(0) }
    var bursts by remember { mutableStateOf<List<BurstInfo>>(emptyList()) }
    LaunchedEffect(refresh) {
        bursts = withContext(Dispatchers.IO) { BurstStore.cleanup(context); BurstStore.list(context) }
    }
    // X14U (Jan 2, ideas from Paulo's burst viewer): the list stays where it was while a run is open, with the one seen
    // last outlined; the viewer's « » go to the run above and below it in the list.
    val list = rememberLazyListState()
    var last by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize().background(Bg)) {
        val open = folder
        if (open == null) {
            BackHandler(onBack = onExit)
            BurstLibrary(bursts, list, last, onOpen = { folder = it }, onDelete = { folders ->
                bursts = bursts.filter { it.folder !in folders }
                scope.launch {
                    withContext(Dispatchers.IO) { folders.forEach { BurstStore.deleteBurst(context, it) } }
                    refresh++
                }
            }, onExit = onExit)
        } else {
            LaunchedEffect(open) { last = open }
            val folders = bursts.map { it.folder }
            fun to(step: Int): (() -> Unit)? = BurstStore.neighbour(folders, open, step)?.let { next -> { folder = next } }
            BackHandler { folder = null; refresh++ }
            androidx.compose.runtime.key(open) {
                BurstViewer(open, previous = to(-1), next = to(1), onBack = { folder = null; refresh++ })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BurstLibrary(bursts: List<BurstInfo>, list: androidx.compose.foundation.lazy.LazyListState, last: String?,
                         onOpen: (String) -> Unit, onDelete: (Set<String>) -> Unit, onExit: () -> Unit) {
    val context = LocalContext.current
    // Jan 2 (after Paulo's): hold a run to select it, tap others, Delete asks once. Before, a hold deleted one at a time.
    var ticked by remember { mutableStateOf(setOf<String>()) }
    val selecting = ticked.isNotEmpty()
    var confirmDelete by remember { mutableStateOf(false) }
    val size by androidx.compose.runtime.produceState<Long?>(null, ticked) {
        value = if (ticked.isEmpty()) null else withContext(Dispatchers.IO) { BurstStore.bytes(context, ticked) }
    }
    val working = BurstJobs.state.collectAsState().value?.let { BurstJobs.folder }
    fun tick(folder: String) {
        if (folder == working) Toast.makeText(context, "Still working on this one", Toast.LENGTH_SHORT).show()
        else ticked = if (folder in ticked) ticked - folder else ticked + folder
    }
    BackHandler(enabled = selecting) { ticked = emptySet() }
    // Back from a run reached with « », or opened straight from the camera: where it is in the list, if out of view.
    LaunchedEffect(last, bursts.isEmpty()) {
        val at = bursts.indexOfFirst { it.folder == last }
        if (at >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == at }) list.scrollToItem(at)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                val all = bursts.map { it.folder }.filter { it != working }.toSet()
                Text("Cancel", color = Color.White, fontSize = 16.sp,
                    modifier = Modifier.width(72.dp).clickable { ticked = emptySet() }.testTag("burst_list_cancel"))
                Text("${ticked.size} selected", color = CaptureColors.Accent, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
                Text(if (ticked == all) "None" else "All", color = Color.White, fontSize = 16.sp, maxLines = 1,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier.width(72.dp).clickable { ticked = if (ticked == all) emptySet() else all }.testTag("burst_list_all"))
            } else {
                Text("←  Back", color = Color.White, fontSize = 16.sp, maxLines = 1,
                    modifier = Modifier.width(72.dp).clickable(onClick = onExit))
                Text("Bursts and timed runs", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(72.dp))
            }
        }
        if (bursts.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nothing yet. Hold the shutter in Burst mode, or turn on Timed burst.", color = Muted)
            }
            return@Column
        }
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(bursts, key = { it.folder }) { info ->
                val on = info.folder in ticked
                val edge = when {
                    on -> CaptureColors.Accent
                    info.folder == last && !selecting -> Muted
                    else -> Color.Transparent
                }
                Row(
                    Modifier.fillMaxWidth().background(Card, RoundedCornerShape(14.dp))
                        .border(if (on) 2.dp else 1.dp, edge, RoundedCornerShape(14.dp))
                        .combinedClickable(onClick = { if (selecting) tick(info.folder) else onOpen(info.folder) },
                            onLongClick = { tick(info.folder) })
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(96.dp)) {
                        Box(Modifier.offset(x = 8.dp, y = (-6).dp).size(84.dp).background(Color(0xFF3A3530), RoundedCornerShape(10.dp)))
                        FrameImage(info.coverFrame?.view, 360,
                            Modifier.offset(y = 6.dp).size(84.dp).border(2.dp, Bg, RoundedCornerShape(10.dp))
                                .background(Bg, RoundedCornerShape(10.dp)))
                        Text("${info.frames.size}", color = Color(0xFF1A1A1A), fontSize = 11.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.align(Alignment.BottomEnd).background(CaptureColors.Accent, RoundedCornerShape(9.dp))
                                .padding(horizontal = 7.dp, vertical = 1.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(SimpleDateFormat("d MMM · HH:mm:ss", Locale.getDefault()).format(Date(info.startedAt)),
                            color = Color.White, fontSize = 15.sp)
                        if (info.isTimed) {
                            // Dec 18: Night's runs say so (Star trails / Astro), Burst's intervalometer runs "Timed".
                            Text("${info.kind.label.lowercase().replaceFirstChar { it.uppercase() }} · ${info.frames.size} × ${info.intervalS} s",
                                color = Muted, fontSize = 12.sp)
                        } else {
                            Text("%.1f s · %d fps".format(Locale.US, info.lengthSeconds, info.fps), color = Muted, fontSize = 12.sp)
                            if (info.preFrames > 0) Text("${info.preFrames} before the press", color = Muted, fontSize = 12.sp)
                        }
                        val days = info.rawDaysLeft()
                        Text(
                            when {
                                info.packed != null -> "Long burst · RAW only"
                                info.format == "Raw" -> "RAW only"
                                days == null -> if (info.frames.any { it.dng != null }) "RAW kept" else "JPEG"
                                else -> "RAW $days ${if (days == 1) "day" else "days"} left"
                            },
                            color = Muted, fontSize = 12.sp
                        )
                        info.packed?.let { Text(BurstStore.sizeText(it.length()), color = Muted, fontSize = 12.sp) }
                    }
                    if (selecting) Box(
                        Modifier.padding(end = 6.dp).size(24.dp)
                            .background(if (on) CaptureColors.Accent else Color.Transparent, CircleShape)
                            .border(1.5.dp, if (on) CaptureColors.Accent else Muted, CircleShape),
                        contentAlignment = Alignment.Center
                    ) { if (on) Text("✓", color = Color(0xFF1A1A1A), fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                }
            }
        }
        if (selecting) Text(
            "Delete ${ticked.size}" + (size?.let { " · ${BurstStore.sizeText(it)}" } ?: ""),
            color = Color(0xFF1A1A1A), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                .background(CaptureColors.Accent, RoundedCornerShape(14.dp))
                .clickable { confirmDelete = true }.testTag("burst_list_delete").padding(vertical = 14.dp)
        )
    }
    if (confirmDelete && selecting) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (ticked.size == 1) "Delete this one?" else "Delete these ${ticked.size}?") },
            text = { Text("All frames are deleted" + (size?.let { " (${BurstStore.sizeText(it)})" } ?: "") + ". Exported photos stay.") },
            confirmButton = { TextButton(onClick = { onDelete(ticked); ticked = emptySet(); confirmDelete = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BurstViewer(folder: String, previous: (() -> Unit)?, next: (() -> Unit)?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<BurstInfo?>(null) }
    var reload by remember { mutableStateOf(0) }
    // Frames may still be saving: re-read the folder for a while.
    LaunchedEffect(folder, reload) {
        repeat(40) {
            info = withContext(Dispatchers.IO) { BurstStore.load(context, folder) }
            val pending = info?.frames?.any { it.view == null } ?: true
            if (!pending && it > 0) return@LaunchedEffect
            delay(1500L)
        }
    }
    val burst = info ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Loading…", color = Muted) }
        return
    }
    if (burst.frames.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var position by remember(folder) { mutableStateOf(burst.frames.indexOfFirst { it.number == burst.cover }.coerceAtLeast(0)) }
    val index = position.coerceIn(0, burst.frames.lastIndex)
    var playing by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember(folder) { mutableStateOf(setOf<Int>()) }
    var confirmKeep by remember { mutableStateOf(false) }
    // A long burst's Keep runs as a job and turns the burst into files: read again when it ends.
    var rebuilt by remember(folder) { mutableStateOf(false) }
    val frame = burst.frames[index]
    val strip = rememberLazyListState()
    LaunchedEffect(index) { strip.animateScrollToItem((index - 3).coerceAtLeast(0)) }
    // Playback frames: every frame decoded small up front (progress on the frame), so Play shows each one at the
    // burst's own speed. It used to step on a timer while each 12 MP frame was still decoding, and skipped most.
    val views = burst.frames.map { it.view?.path }
    val playback = remember(folder, views) { mutableStateListOf<Bitmap?>().apply { repeat(burst.frames.size) { add(null) } } }
    var prepared by remember(folder, views) { mutableStateOf(0) }
    val allPrepared = prepared >= burst.frames.size
    // Dec 18 (user: every visit reloads the frames, long on big runs): playback is prepared in the background without
    // covering the frame; its progress shows only once Play is pressed, and playback starts when it's ready.
    var playWanted by remember(folder) { mutableStateOf(false) }
    LaunchedEffect(folder, views) {
        val files = burst.frames.map { it.view }
        // About 192 MB of 16-bit frames in all: the long side shrinks for long bursts (480..1600 px).
        val side = kotlin.math.sqrt(192.0 * 1024 * 1024 / files.size / 1.5).toInt().coerceIn(480, 1600)
        val gate = kotlinx.coroutines.sync.Semaphore(3)
        kotlinx.coroutines.coroutineScope {
            files.forEachIndexed { i, file ->
                launch(Dispatchers.IO) {
                    val bitmap = gate.withPermit { file?.let { BurstStore.decodePlayback(it, side, context.cacheDir) } }
                    withContext(Dispatchers.Main) {
                        playback[i] = bitmap
                        prepared++
                    }
                }
            }
        }
    }
    LaunchedEffect(allPrepared, playWanted) {
        if (allPrepared && playWanted) {
            playWanted = false
            playing = true
        }
    }
    // Paced by the display clock from the press of Play: frame k shows at k / fps, none skipped (all decoded).
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        val fps = burst.fps.coerceIn(1, 60).toDouble()
        val from = position
        val start = androidx.compose.runtime.withFrameNanos { it }
        while (playing) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val next = from + ((now - start) / 1e9 * fps).toInt()
            if (next >= burst.frames.lastIndex) {
                position = burst.frames.lastIndex
                playing = false
            } else if (next != position) position = next
        }
    }
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    // Export video / Stack: the open sheet, and a job running (its progress over the frame, Stop cancels it).
    var sheet by remember { mutableStateOf<String?>(null) }
    // Dec 11 (user: a 300-frame time-lapse export kept running unseen after turning the phone, three videos saved):
    // the job lives in BurstJobs (process-wide), so the screen shows it again after a rotation or a return, Stop
    // reaches it, and a second export can't start while one runs.
    val job = BurstJobs.state.collectAsState().value
    fun setJobCancel() { BurstJobs.cancel() }
    // Dec 14 (user, approved mockup): what was made from this burst (merges, stacks, videos): a "View exports" badge
    // on the frame once there is one; it opens the exports view (back returns to the frames). Re-read when a job ends.
    var exports by remember(folder) { mutableStateOf<List<BurstExports.Export>>(emptyList()) }
    var showExports by remember(folder) { mutableStateOf(false) }
    // Dec 18 (user: to see a stack's result they had to leave, come back, wait for playback again): a job that adds an
    // export opens the exports view on it (the newest is shown first).
    var jobRan by remember(folder) { mutableStateOf(false) }
    LaunchedEffect(job != null) { if (job != null) jobRan = true }
    LaunchedEffect(job == null, rebuilt) {
        if (job == null && rebuilt) {
            delay(300L)  // just asked for: the job may not have started yet
            if (BurstJobs.state.value == null) {
                rebuilt = false
                position = 0
                reload++
            }
        }
    }
    LaunchedEffect(folder, job == null, reload) {
        if (job == null) {
            val before = exports.size
            exports = withContext(Dispatchers.IO) { BurstExports.list(context, burst) }
            if (jobRan && exports.size > before) showExports = true
            jobRan = false
        }
    }
    if (showExports && exports.isNotEmpty()) {
        BackHandler { showExports = false }
        ExportsView(burst, exports, landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE, onBack = { showExports = false })
        return
    }
    val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
    val clockSeconds = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    fun frameTime(i: Int): String = if (burst.isTimed) clockSeconds.format(Date(burst.startedAt + i * burst.intervalS * 1000L))
        else "%+.2f s".format(Locale.US, (burst.frames[i].number - burst.pressNumber) / burst.fps.coerceAtLeast(1).toFloat())
    fun runJob(title: String, work: (progress: (Int, Int) -> Boolean) -> String) {
        sheet = null
        // Dec 18 (user: no notification, slow when minimised): without notification permission the job's notification
        // is hidden, and HyperOS treats the app as in the background. Asked here, where the job starts.
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context,
                android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            (context as? android.app.Activity)?.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4211)
        if (!BurstJobs.start(context.applicationContext, title, burst.folder, work)) toast("Still working on the last one")
    }

    // Dec 11 (user, approved mockup): landscape puts the frame on the left (63%) and the header, timeline, strip and
    // bar in a column on the right; portrait as before. The pieces are shared by both.
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val header: @Composable () -> Unit = {
        // Header: back, the run (kind, start, frames and speed) and a second line with its length and RAW.
        Row(Modifier.fillMaxWidth().padding(vertical = if (landscape) 4.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", color = Color.White, fontSize = 26.sp,
                modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 8.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    // Dec 18 (user): the run says what it is (STAR TRAILS / ASTRO from Night, TIMED, BURST).
                    if (burst.isTimed) "${burst.kind.label} ${clock.format(Date(burst.startedAt))} · ${burst.frames.size} × ${burst.intervalS} s"
                    else "BURST ${clock.format(Date(burst.startedAt))} · ${burst.frames.size} × ${burst.fps} fps",
                    // Jan 2: « » took room: one line also beside them in landscape's narrow column.
                    color = Color.White, fontFamily = Mono, fontSize = if (landscape) 10.5.sp else 13.sp, maxLines = 1
                )
                val days = burst.rawDaysLeft()
                Text(
                    if (burst.isTimed && burst.frames.size < 2) "1 frame"
                    else if (burst.isTimed) {
                        val runS = (burst.frames.size - 1).coerceAtLeast(0) * burst.intervalS
                        val run = if (runS >= 60) "${(runS + 30) / 60} min run" else "$runS s run"
                        "%s · plays as %.1f s at %d fps".format(Locale.US, run, burst.frames.size / burst.fps.coerceAtLeast(1).toFloat(), burst.fps)
                    } else listOfNotNull(
                        "%.1f s".format(Locale.US, burst.lengthSeconds),
                        if (burst.preFrames > 0) "${burst.preFrames} before the shutter" else null,
                        when {
                            burst.packed != null || burst.format == "Raw" -> "RAW only"
                            days != null -> "RAW $days ${if (days == 1) "day" else "days"}"
                            burst.frames.any { it.dng != null } -> "RAW kept"
                            else -> null
                        },
                        burst.packed?.let { BurstStore.sizeText(it.length()) }
                    ).joinToString(" · "),
                    color = Muted, fontSize = 11.sp
                )
            }
            // The run above / below in the list; dim at its ends and while frames are being selected.
            listOf(Triple("«", previous, "burst_previous"), Triple("»", next, "burst_next")).forEach { (sign, go, tag) ->
                val open = go != null && !selecting
                Text(sign, color = Color.White.copy(alpha = if (open) 1f else .25f), fontSize = 24.sp,
                    modifier = Modifier.clickable(enabled = open) { go?.invoke() }.padding(horizontal = 9.dp).testTag(tag))
            }
        }
    }
        // The frame (tap: select it while selecting). Pinch to zoom, drag to pan, double tap: 3x there / back to fit.
        // The zoom stays while scrubbing, so frames compare at the same spot.
        var zoom by remember(folder) { mutableStateOf(1f) }
        var pan by remember(folder) { mutableStateOf(Offset.Zero) }
        var viewSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        fun clampPan(p: Offset, z: Float): Offset {
            val maxX = viewSize.width * (z - 1f) / 2f
            val maxY = viewSize.height * (z - 1f) / 2f
            return Offset(p.x.coerceIn(-maxX, maxX), p.y.coerceIn(-maxY, maxY))
        }
    val frameView: @Composable (Modifier) -> Unit = { placement ->
        Box(
            placement
                .clipToBounds()
                .onSizeChanged { viewSize = it }
                .pointerInput(selecting, frame.number) {
                    detectTapGestures(
                        onDoubleTap = { at ->
                            if (zoom > 1.01f) { zoom = 1f; pan = Offset.Zero }
                            else {
                                val z = 3f
                                val center = Offset(size.width / 2f, size.height / 2f)
                                zoom = z
                                pan = clampPan((center - at) * (z - 1f), z)
                            }
                        },
                        onTap = {
                            if (selecting) selected = if (frame.number in selected) selected - frame.number else selected + frame.number
                        }
                    )
                }
                .pointerInput(folder) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pointers = event.changes.count { it.pressed }
                            // One finger pans only when zoomed in; two pinch (around the fingers) and pan.
                            if (pointers >= 2 || (pointers == 1 && zoom > 1.01f)) {
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val newZoom = (zoom * event.calculateZoom()).coerceIn(1f, 8f)
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val k = newZoom / zoom
                                // Keep the image point under the fingers where it is.
                                val p = (pan - (centroid - center)) * k + (centroid - center) + event.calculatePan()
                                zoom = newZoom
                                pan = if (newZoom <= 1.01f) Offset.Zero else clampPan(p, newZoom)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val zoomLayer = Modifier.graphicsLayer {
                scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
            }
            val playbackFrame = playback.getOrNull(index)
            if (playing && playbackFrame != null) {
                Box(Modifier.fillMaxSize().background(Color(0xFF1C1A17))) {
                    Image(playbackFrame.asImageBitmap(), null, Modifier.fillMaxSize().then(zoomLayer),
                        contentScale = ContentScale.Fit)
                }
            } else {
                FrameImage(
                    frame.view, 1400, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                    detailSide = if (zoom > 1.5f) 4096 else null,
                    imageModifier = zoomLayer,
                    placeholder = playbackFrame
                )
            }
            // Progress: playback preparing, or an export / stack running (Stop cancels it).
            val running = job
            if (running != null || (!allPrepared && playWanted)) {
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(10.dp).fillMaxWidth()
                        .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    val fraction = running?.second ?: (prepared / burst.frames.size.toFloat())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(running?.let { "${it.first} · ${(it.second * 100).toInt()} %" }
                            ?: "Preparing playback · $prepared / ${burst.frames.size}",
                            color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        if (running != null) Text("Stop", color = CaptureColors.Accent, fontSize = 13.sp,
                            modifier = Modifier.clickable { setJobCancel() }.padding(start = 8.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(3.dp).background(Line, RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(3.dp)
                            .background(CaptureColors.Accent, RoundedCornerShape(2.dp)))
                    }
                }
            }
            if (zoom > 1.01f) {
                Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
                    Badge(String.format(Locale.US, "%.1f×", zoom), Color.White)
                }
            } else if (exports.isNotEmpty() && !selecting && running == null) {
                Text("View exports ${exports.size}", color = CaptureColors.Accent, fontSize = 11.sp, fontFamily = Mono,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).testTag("burst_view_exports")
                        .background(Color.Black.copy(alpha = .62f), RoundedCornerShape(6.dp))
                        .border(1.dp, CaptureColors.Accent, RoundedCornerShape(6.dp))
                        .clickable { playing = false; showExports = true }
                        .padding(horizontal = 8.dp, vertical = 4.dp))
            }
            // Frame number and its time (from the shutter press, or the clock for a timed run); what it is.
            Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                // Dec 17 (user): while selecting the frame number stays (it was replaced by the count), in the accent
                // colour with a tick when this frame is one of the selected.
                val here = "${index + 1} / ${burst.frames.size} · ${frameTime(index)}"
                if (selecting) {
                    val on = frame.number in selected
                    Badge("${if (on) "✓ " else ""}$here · ${selected.size} selected", if (on) CaptureColors.Accent else Color.White)
                } else Badge(here, Color.White)
            }
            Row(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!burst.isTimed && frame.number == burst.pressNumber) Badge("◉ SHUTTER")
                if (frame.number == burst.cover) Badge("COVER", Color.White)
                if (!burst.isTimed && frame.number < burst.pressNumber) Badge("BEFORE SHUTTER", Muted)
            }
            if (selecting) {
                val on = frame.number in selected
                Box(Modifier.align(Alignment.BottomEnd).padding(10.dp).size(26.dp)
                    .background(if (on) CaptureColors.Accent else Color.Black.copy(alpha = .4f), CircleShape)
                    .border(2.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                    if (on) Text("✓", color = Color(0xFF111111), fontSize = 14.sp)
                }
            }
        }
    }
    val controls: @Composable () -> Unit = {
        Timeline(burst, index, selected, ready = { playback.getOrNull(it) != null },
            onIndex = { playing = false; position = it })
        Spacer(Modifier.height(if (landscape) 6.dp else 8.dp))
        LazyRow(state = strip, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(burst.frames.size) { i ->
                val f = burst.frames[i]
                Box(
                    Modifier.size(if (landscape) 48.dp else 52.dp)
                        .border(2.dp, if (i == index) CaptureColors.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                        .padding(2.dp)
                        .combinedClickable(onClick = { playing = false; position = i }, onLongClick = {
                            selecting = true
                            selected = if (f.number in selected) selected - f.number else selected + f.number
                        })
                ) {
                    FrameImage(f.view, 200, Modifier.fillMaxSize())
                    // Dec 17 (user): numbered while selecting, to find frames to tick in a long run.
                    if (selecting) Text("${i + 1}", color = if (f.number in selected) CaptureColors.Accent else Color.White,
                        fontSize = 9.sp, fontFamily = Mono,
                        modifier = Modifier.align(Alignment.TopStart)
                            .background(Color.Black.copy(alpha = .6f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 3.dp))
                    if (f.number in selected) Box(Modifier.align(Alignment.BottomEnd).padding(2.dp).size(12.dp)
                        .background(CaptureColors.Accent, CircleShape))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        // The bar: Play · Select · Develop · Video · Stack; while selecting, what to do with the ticked frames.
        val busy = job != null
        if (!selecting) {
            Row(Modifier.fillMaxWidth().padding(vertical = if (landscape) 2.dp else 6.dp), horizontalArrangement = Arrangement.SpaceAround) {
                BarItem(if (playing) "❚❚" else "▶", if (playing) "Pause" else "Play", enabled = !busy) {
                    if (!playing && index >= burst.frames.lastIndex) position = 0
                    if (!playing && !allPrepared) playWanted = !playWanted else playing = !playing
                }
                BarItem("✓", "Select", enabled = !busy) { playing = false; selecting = true; selected = setOf(frame.number) }
                BarItem("◎", "Develop", enabled = frame.dng != null && !busy) {
                    val dng = frame.dng ?: return@BarItem
                    scope.launch {
                        // A long burst's frame is taken out of the file first.
                        val file = withContext(Dispatchers.IO) {
                            burst.packed?.let { LongBurst.real(dng, LongBurst.developDir(it)) } ?: dng.takeIf { it !is PackedFrame }
                        }
                        if (file == null || !developWith(context, file)) toast("Couldn't open the RAW")
                    }
                }
                BarItem("▣", "Video", accent = sheet == "video", enabled = !busy) { playing = false; sheet = "video" }
                BarItem("≡", "Stack", accent = sheet == "stack", enabled = !busy) { playing = false; sheet = "stack" }
                // Dec 13: an exposure bracket set merges into one HDR photo.
                if (burst.isBracket) BarItem("◐", "HDR", accent = sheet == "hdr", enabled = !busy) { playing = false; sheet = "hdr" }
            }
        } else {
            // Six actions: two rows of three in landscape's narrower column, so none is cut off.
            val selectionItems: List<@Composable () -> Unit> = listOf({
                BarItem("✓", "Keep ${selected.size}", accent = true,
                    enabled = selected.isNotEmpty() && selected.size < burst.frames.size && !busy) { confirmKeep = true }
            }, {
                BarItem("↧", "Export ${selected.size}", enabled = selected.isNotEmpty() && !busy) {
                    val chosen = selected
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { BurstStore.export(context, folder, chosen) }
                        toast(if (n > 0) "$n saved to ${BurstStore.exportDir(burst).removeSuffix("/")}" else "Couldn't export")
                    }
                }
            }, {
                BarItem("◎", "+ RAW", enabled = selected.isNotEmpty() && !busy) {
                    val chosen = selected
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { BurstStore.export(context, folder, chosen, withDng = true) }
                        toast(if (n > 0) "$n files saved to ${BurstStore.exportDir(burst).removeSuffix("/")}" else "Couldn't export")
                    }
                }
            }, {
                BarItem("★", "Cover", enabled = selected.size == 1) {
                    BurstStore.setCover(context, folder, selected.first())
                    toast("Cover set")
                    reload++
                }
            }, {
                BarItem("All", if (selected.size == burst.frames.size) "None" else "All") {
                    selected = if (selected.size == burst.frames.size) emptySet() else burst.frames.map { it.number }.toSet()
                }
            }, {
                BarItem("✕", "Cancel") { selecting = false; selected = emptySet() }
            })
            for (row in if (landscape) selectionItems.chunked(3) else listOf(selectionItems)) {
                Row(Modifier.fillMaxWidth().padding(vertical = if (landscape) 2.dp else 6.dp),
                    horizontalArrangement = Arrangement.SpaceAround) { row.forEach { it() } }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
            frameView(Modifier.weight(.63f).fillMaxHeight())
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(.37f).fillMaxHeight()) {
                header()
                Spacer(Modifier.weight(1f, fill = true))
                controls()
            }
        }
    } else {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp)) {
            header()
            frameView(Modifier.fillMaxWidth().weight(1f).padding(vertical = 6.dp))
            controls()
        }
    }
    // Export video / Stack sheets (the camera's panel style), over the bottom of the viewer.
    val chosenFrames = burst.frames.filter { it.number in selected }
    // Landscape: the sheets open over the right column (the frame stays in view), scrolling if taller than the screen.
    val sheetBox = if (landscape) Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(10.dp)
        else Modifier.fillMaxSize().navigationBarsPadding().padding(10.dp)
    val sheetAlign = if (landscape) Alignment.BottomEnd else Alignment.BottomCenter
    val sheetWidth = if (landscape) Modifier.fillMaxWidth(.4f).verticalScroll(rememberScrollState()) else Modifier
    if (sheet == "video") {
        Box(sheetBox, contentAlignment = sheetAlign) { Box(sheetWidth) {
            VideoSheet(burst, chosenFrames.size, onClose = { sheet = null }) { options, onlySelected ->
                val frames = if (onlySelected) chosenFrames else burst.frames
                runJob("Making the video") { progress -> FrameVideoExport.export(context, burst, frames, options, progress).message }
            }
        } }
    }
    if (sheet == "hdr") {
        Box(sheetBox, contentAlignment = sheetAlign) { Box(sheetWidth) {
            HdrSheet(burst, chosenFrames.size, onClose = { sheet = null }) { align, onlySelected, strength, output, deghost ->
                val frames = if (onlySelected) chosenFrames else burst.frames
                // Dec 13: JPEG (exposure fusion), DNG (the RAW merge) or both, one job.
                runJob(if (output == HdrOutput.Dng || output == HdrOutput.Edit) "Merging the DNGs" else "Merging HDR") { progress ->
                    val parts = mutableListOf<String>()
                    val both = output == HdrOutput.Both
                    if (output == HdrOutput.Jpeg || output == HdrOutput.Both) parts += FrameStack.mergeHdr(context, burst, frames, align, strength, deghost) { d, t ->
                        progress(d, if (both) t * 2 else t) }.message
                    if (output != HdrOutput.Jpeg) {
                        val raw = FrameStack.mergeRawHdr(context, burst, frames, align, deghost) { d, t ->
                            if (both) progress(t + d, t * 2) else progress(d, t) }
                        parts += raw.message
                        // Dec 14 (user: develop the merge on the phone, in Rawr's DNG editor or another app such as
                        // Lightroom): the share sheet with every app that takes a DNG.
                        val uri = raw.uri
                        if (output == HdrOutput.Edit && uri != null) android.os.Handler(android.os.Looper.getMainLooper()).post {
                            runCatching {
                                val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                    .setType("image/x-adobe-dng")
                                    .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                // Rawr's DNG editor takes a shared DNG too, so it is in the list.
                                context.startActivity(android.content.Intent.createChooser(send, "Edit the HDR DNG with")
                                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            }
                        }
                    }
                    parts.joinToString("\n")
                }
            }
        } }
    }
    if (sheet == "stack") {
        Box(sheetBox, contentAlignment = sheetAlign) { Box(sheetWidth) {
            StackSheet(burst, chosenFrames.size, index, onClose = { sheet = null }, onStack = { mode, align, onlySelected ->
                val frames = if (onlySelected) chosenFrames else burst.frames
                runJob("Stacking (${mode.label})") { progress -> FrameStack.stack(context, burst, frames, mode, align, progress).message }
            }, onNightStack = { night, kelvin, onlySelected ->
                // Dec 18 (user: Astro's Stack greyed out on a 203-frame run): past Astro's limit, "All" stacks the
                // limit's worth of frames around the frame shown.
                val frames = if (onlySelected) chosenFrames
                    else if (night != FrameStack.NightStack.StarTrails && burst.frames.size > FrameStack.ASTRO_MAX_FRAMES) {
                        val n = FrameStack.ASTRO_MAX_FRAMES
                        val start = (index - n / 2).coerceIn(0, burst.frames.size - n)
                        burst.frames.subList(start, start + n)
                    } else burst.frames
                runJob("Stacking (${night.label})") { progress -> FrameStack.stackNight(context, burst, frames, night, kelvin, progress).message }
            })
        } }
    }
    if (confirmKeep) {
        val drop = burst.frames.map { it.number }.toSet() - selected
        AlertDialog(
            onDismissRequest = { confirmKeep = false },
            title = { Text("Keep ${selected.size}, delete ${drop.size}?") },
            text = { Text("The other frames are deleted from this burst. Exported photos stay.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmKeep = false
                    if (burst.packed != null) {
                        // One file: the kept frames are written out as DNGs, then the file goes.
                        val keep = selected
                        rebuilt = true
                        selecting = false
                        selected = emptySet()
                        runJob(if (keep.size == 1) "Keeping 1 frame" else "Keeping ${keep.size} frames") { progress ->
                            BurstStore.keepOnly(context.applicationContext, folder, keep, progress)
                                .ifEmpty { if (keep.size == 1) "1 frame kept as DNG" else "${keep.size} frames kept as DNGs" }
                        }
                    } else scope.launch {
                        withContext(Dispatchers.IO) { BurstStore.deleteFrames(context, folder, drop) }
                        selecting = false
                        selected = emptySet()
                        position = 0
                        reload++
                    }
                }) { Text("Delete ${drop.size}") }
            },
            dismissButton = { TextButton(onClick = { confirmKeep = false }) { Text("Cancel") } }
        )
    }
}

/**
 * Dec 14 (user, approved mockup): the burst's exports. Top bar: back, "EXPORTS · time" / "n files", Open and Share
 * on the right. The selected export large (swipe to step), its kind and time on it; tiles below.
 * Dec 17 (user, approved mockup): in portrait Open and Share sit at the right of the info row at the picture's foot
 * (landscape keeps them in the top bar). Photos zoom and pan (pinch up to 5x, double tap fit / 2.5x, a sharper
 * decode once zoomed; a swipe steps only at fit). Videos play in place, muted (exports carry no sound) and without
 * taking audio focus: tap to play / pause, a scrubber with the time.
 */
@Composable
private fun ExportsView(burst: BurstInfo, exports: List<BurstExports.Export>, landscape: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    var index by remember(exports.size) { mutableStateOf(exports.lastIndex) }
    val current = exports[index.coerceIn(0, exports.lastIndex)]
    val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val actions: @Composable () -> Unit = {
        Text("OPEN", color = CaptureColors.Accent, fontFamily = Mono, fontSize = 12.sp, letterSpacing = 1.sp,
            modifier = Modifier.testTag("burst_exports_open")
                .background(Card, RoundedCornerShape(6.dp))
                .clickable { if (!BurstExports.open(context, current)) toast("Couldn't open it") }
                .padding(horizontal = 10.dp, vertical = 6.dp))
        Spacer(Modifier.width(6.dp))
        Text("SHARE", color = Color.White, fontFamily = Mono, fontSize = 12.sp, letterSpacing = 1.sp,
            modifier = Modifier.testTag("burst_exports_share")
                .background(Card, RoundedCornerShape(6.dp))
                .clickable { if (!BurstExports.share(context, current)) toast("Couldn't share it") }
                .padding(horizontal = 10.dp, vertical = 6.dp))
    }
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(vertical = if (landscape) 4.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", color = Color.White, fontSize = 26.sp,
                modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 8.dp).testTag("burst_exports_back"))
            Column(Modifier.weight(1f)) {
                Text("EXPORTS · ${clock.format(Date(burst.startedAt))}", color = Color.White, fontFamily = Mono, fontSize = 13.sp)
                Text(if (exports.size == 1) "1 file" else "${exports.size} files", color = Muted, fontSize = 11.sp)
            }
            if (landscape) actions()
        }
    }
    val large: @Composable (Modifier) -> Unit = { placement ->
        var bitmap by remember(current.uri) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(current.uri) { bitmap = BurstExports.thumbnail(context, current, 1600) }
        var zoom by remember(current.uri) { mutableStateOf(1f) }
        var pan by remember(current.uri) { mutableStateOf(Offset.Zero) }
        var viewSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        var detail by remember(current.uri) { mutableStateOf<Bitmap?>(null) }
        val wantDetail = !current.isVideo && zoom > 1.5f
        LaunchedEffect(current.uri, wantDetail) {
            if (wantDetail && detail == null) detail = BurstExports.thumbnail(context, current, 4096)
        }
        fun clampPan(p: Offset, z: Float): Offset {
            val maxX = viewSize.width * (z - 1f) / 2f
            val maxY = viewSize.height * (z - 1f) / 2f
            return Offset(p.x.coerceIn(-maxX, maxX), p.y.coerceIn(-maxY, maxY))
        }
        // Video: an Android VideoView, muted, no audio focus.
        var video by remember(current.uri) { mutableStateOf<android.widget.VideoView?>(null) }
        var playingVideo by remember(current.uri) { mutableStateOf(false) }
        var videoMs by remember(current.uri) { mutableStateOf(0) }
        var videoTotalMs by remember(current.uri) { mutableStateOf(0) }
        LaunchedEffect(current.uri, playingVideo) {
            while (playingVideo) {
                video?.let { v -> videoMs = v.currentPosition; if (!v.isPlaying) playingVideo = false }
                delay(100)
            }
        }
        Box(
            placement.background(Color(0xFF1C1A17)).clipToBounds()
                .onSizeChanged { viewSize = it }
                .pointerInput(current.uri) {
                    detectTapGestures(
                        onDoubleTap = { at ->
                            if (current.isVideo) Unit
                            else if (zoom > 1.01f) { zoom = 1f; pan = Offset.Zero }
                            else {
                                val z = 2.5f
                                val center = Offset(size.width / 2f, size.height / 2f)
                                zoom = z
                                pan = clampPan((center - at) * (z - 1f), z)
                            }
                        },
                        onTap = {
                            video?.let { v ->
                                if (v.isPlaying) { v.pause(); playingVideo = false } else { v.start(); playingVideo = true }
                            }
                        }
                    )
                }
                .pointerInput(current.uri, exports.size) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var swipe = 0f
                        var pinched = false
                        do {
                            val event = awaitPointerEvent()
                            val pointers = event.changes.count { it.pressed }
                            // A child (the video scrubber) took it.
                            if (event.changes.any { it.isConsumed }) continue
                            if (!current.isVideo && (pointers >= 2 || (pointers == 1 && zoom > 1.01f))) {
                                if (pointers >= 2) pinched = true
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val newZoom = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val k = newZoom / zoom
                                val p = (pan - (centroid - center)) * k + (centroid - center) + event.calculatePan()
                                zoom = newZoom
                                pan = if (newZoom <= 1.01f) Offset.Zero else clampPan(p, newZoom)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pointers == 1) {
                                swipe += event.calculatePan().x
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                        if (zoom <= 1.01f) {
                            zoom = 1f; pan = Offset.Zero
                            if (!pinched) {
                                if (swipe < -80f && index < exports.lastIndex) index++
                                else if (swipe > 80f && index > 0) index--
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val zoomLayer = Modifier.graphicsLayer {
                scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
            }
            if (current.isVideo) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { ctx ->
                        android.widget.VideoView(ctx).apply {
                            setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_NONE)
                            setOnPreparedListener { mp ->
                                mp.setVolume(0f, 0f)
                                videoTotalMs = mp.duration
                                seekTo(1)
                            }
                            setOnCompletionListener { playingVideo = false; videoMs = videoTotalMs }
                            setVideoURI(current.uri)
                            video = this
                        }
                    },
                    onRelease = { it.stopPlayback() },
                    modifier = Modifier.fillMaxSize()
                )
                if (!playingVideo) Box(
                    Modifier.size(56.dp).background(Color.Black.copy(alpha = .55f), CircleShape),
                    contentAlignment = Alignment.Center
                ) { Text("▶", color = Color.White, fontSize = 24.sp) }
            } else {
                (detail ?: bitmap)?.let {
                    Image(it.asImageBitmap(), null, Modifier.fillMaxSize().then(zoomLayer), contentScale = ContentScale.Fit)
                } ?: Text("…", color = Muted)
            }
            Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Badge("${index + 1} / ${exports.size} · ${current.kind}", Color.White)
            }
            if (zoom > 1.01f) Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Badge("%.1f×".format(Locale.US, zoom))
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp)) {
                if (current.isVideo && videoTotalMs > 0) {
                    fun mmss(ms: Int) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                        Text(mmss(videoMs), color = Color.White, fontFamily = Mono, fontSize = 11.sp)
                        var barWidth by remember { mutableStateOf(1) }
                        fun seekAt(x: Float) {
                            val ms = (x / barWidth).coerceIn(0f, 1f) * videoTotalMs
                            videoMs = ms.toInt(); video?.seekTo(videoMs)
                        }
                        Box(
                            Modifier.weight(1f).height(24.dp).padding(horizontal = 8.dp)
                                .onSizeChanged { barWidth = maxOf(1, it.width) }
                                .pointerInput(current.uri, videoTotalMs) {
                                    detectTapGestures { seekAt(it.x) }
                                }
                                .pointerInput(current.uri, videoTotalMs) {
                                    detectDragGestures { change, _ -> change.consume(); seekAt(change.position.x) }
                                },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            val f = (videoMs.toFloat() / videoTotalMs).coerceIn(0f, 1f)
                            Box(Modifier.fillMaxWidth().height(3.dp).background(Color(0xFF555555), RoundedCornerShape(2.dp)))
                            Box(Modifier.fillMaxWidth(f).height(3.dp).background(CaptureColors.Accent, RoundedCornerShape(2.dp)))
                        }
                        Text(mmss(videoTotalMs), color = Color.White, fontFamily = Mono, fontSize = 11.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Badge(listOf(clock.format(Date(current.takenAt)), current.name.substringAfterLast('.').uppercase(),
                        "%.1f MB".format(Locale.US, current.bytes / 1_048_576.0)).joinToString(" · "), Color.White)
                    Spacer(Modifier.weight(1f))
                    if (!landscape) actions()
                }
            }
        }
    }
    val tiles: @Composable () -> Unit = {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(exports.size) { i ->
                val e = exports[i]
                var thumb by remember(e.uri) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(e.uri) { thumb = BurstExports.thumbnail(context, e, 240) }
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable { index = i }.testTag("burst_export_$i")) {
                    Box(
                        Modifier.size(64.dp)
                            .border(2.dp, if (i == index) CaptureColors.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                            .padding(2.dp).background(Color(0xFF1C1A17), RoundedCornerShape(6.dp)).clipToBounds(),
                        contentAlignment = Alignment.Center
                    ) {
                        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        if (e.isVideo) Text("▶", color = Color.White, fontSize = 16.sp)
                    }
                    Text(e.kind, color = if (i == index) Color.White else Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
            large(Modifier.weight(.63f).fillMaxHeight())
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(.37f).fillMaxHeight()) { header(); Spacer(Modifier.weight(1f)); tiles() }
        }
    } else {
        Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp)) {
            header()
            large(Modifier.fillMaxWidth().weight(1f).padding(vertical = 6.dp))
            tiles()
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
internal fun Badge(text: String, color: Color = CaptureColors.Accent) {
    Text(text, color = color, fontSize = 10.sp, letterSpacing = 1.sp, fontFamily = Mono,
        modifier = Modifier.background(Color.Black.copy(alpha = .55f), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
}

/** A bar item: a symbol over its label (accent when it's the open one). */
@Composable
internal fun BarItem(symbol: String, label: String, accent: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = when {
        !enabled -> Color.White.copy(alpha = .3f)
        accent -> CaptureColors.Accent
        else -> Color.White.copy(alpha = .85f)
    }
    Column(
        Modifier.clickable(enabled = enabled, onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(symbol, color = tint, fontSize = 18.sp, maxLines = 1)
        Text(label, color = tint, fontSize = 11.sp, maxLines = 1)
    }
}

/** Export video: format, speed, size, deflicker and which frames; the camera's panel controls. */
@Composable
private fun VideoSheet(
    burst: BurstInfo,
    selectedCount: Int,
    onClose: () -> Unit,
    onExport: (FrameVideoExport.Options, onlySelected: Boolean) -> Unit
) {
    val formats = FrameVideoExport.Format.entries
    var format by remember { mutableStateOf(FrameVideoExport.Format.Hevc) }
    // A burst plays in real time (its own fps) or slowed; a timed run as a time lapse.
    val speeds = if (burst.isTimed) listOf(24, 30, 60) else listOf(burst.fps.coerceIn(1, 60), 10, 24).distinct()
    var fps by remember { mutableStateOf(speeds.first()) }
    var uhd by remember { mutableStateOf(false) }
    var deflicker by remember { mutableStateOf(burst.isTimed) }
    // Dec 13: a timed run (tripod) is steadied by default.
    var steady by remember { mutableStateOf(burst.isTimed) }
    var onlySelected by remember { mutableStateOf(false) }
    val frames = if (onlySelected) selectedCount else burst.frames.size
    com.rawr.camera.ui.X14uSheet("EXPORT VIDEO", onClose) {
        com.rawr.camera.ui.X14uSheetLabel("Format")
        com.rawr.camera.ui.X14uSegments(formats.map { it.label }, formats.indexOf(format), { format = formats[it] })
        com.rawr.camera.ui.X14uSheetLabel("Speed")
        com.rawr.camera.ui.X14uSegments(
            speeds.map { if (!burst.isTimed && it == burst.fps) "Real time $it fps" else if (!burst.isTimed && it < burst.fps) "Slow $it fps" else "$it fps" },
            speeds.indexOf(fps), { fps = speeds[it] })
        if (format != FrameVideoExport.Format.Gif) {
            com.rawr.camera.ui.X14uSheetLabel("Size")
            com.rawr.camera.ui.X14uSegments(listOf("1080p", "4K"), if (uhd) 1 else 0, { uhd = it == 1 })
        }
        com.rawr.camera.ui.X14uSheetLabel("Deflicker")
        com.rawr.camera.ui.X14uSegments(listOf("Off", "On"), if (deflicker) 1 else 0, { deflicker = it == 1 })
        com.rawr.camera.ui.X14uSheetLabel("Steady (tripod drift)")
        com.rawr.camera.ui.X14uSegments(listOf("Off", "On"), if (steady) 1 else 0, { steady = it == 1 })
        com.rawr.camera.ui.X14uSheetLabel("Frames")
        com.rawr.camera.ui.X14uSegments(listOf("All ${burst.frames.size}", "Selected $selectedCount"), if (onlySelected) 1 else 0,
            { onlySelected = it == 1 }, enabled = { it == 0 || selectedCount >= 2 })
        com.rawr.camera.ui.X14uSheetDivider()
        val gifFrames = minOf(frames, FrameVideoExport.GIF_MAX_FRAMES)
        Text(
            if (format == FrameVideoExport.Format.Gif) "%.1f s loop · %d px · %s".format(Locale.US, gifFrames / fps.toFloat(),
                FrameVideoExport.GIF_LONG_SIDE, if (frames > gifFrames) "first $gifFrames frames" else "$gifFrames frames")
            else "%.1f s · %s MP4 · to %s".format(Locale.US, frames / fps.toFloat(), format.label, BurstStore.exportDir(burst).removeSuffix("/")),
            color = Color.White.copy(alpha = .7f), fontSize = 12.sp
        )
        com.rawr.camera.ui.X14uSegments(listOf("Cancel", "Export"), null, { i ->
            if (i == 0) onClose()
            else onExport(FrameVideoExport.Options(format, fps, if (uhd) 2160 else 1080, deflicker, steady), onlySelected)
        }, enabled = { it == 0 || frames >= 2 }, emphasis = 1)
    }
}

/**
 * Dec 18 (user, mockup v2): the stacks a run offers, as effect cards (all visible, at most four): night runs and long
 * frames get Star trails (the run's own blend) and Astro (sharp stars) from their DNGs.
 */
private enum class StackChoice(
    val effect: com.rawr.camera.ui.FrameEffect, val line: String? = null,
    val mode: FrameStack.Mode? = null, val night: FrameStack.NightStack? = null
) {
    Smooth(com.rawr.camera.ui.FrameEffect.SmoothMotion, mode = FrameStack.Mode.Average),
    LightTrails(com.rawr.camera.ui.FrameEffect.LightTrails, mode = FrameStack.Mode.Lighten),
    LightAndStarTrails(com.rawr.camera.ui.FrameEffect.LightAndStarTrails, mode = FrameStack.Mode.Lighten),
    Movers(com.rawr.camera.ui.FrameEffect.RemoveMovers, mode = FrameStack.Mode.Clean),
    StarTrails(com.rawr.camera.ui.FrameEffect.StarTrails, "Arcs and light trails, the frames you pick",
        night = FrameStack.NightStack.StarTrails),
    Astro(com.rawr.camera.ui.FrameEffect.Astro, "Sharp stars and a clean sky, up to ${FrameStack.ASTRO_MAX_FRAMES} frames",
        night = FrameStack.NightStack.Astro)
}

/** A run's first frame's exposure in seconds (its manifest's, else the EXIF), 0 when unknown. */
private fun frameSeconds(burst: BurstInfo): Double {
    if (burst.frameS > 0) return burst.frameS
    val file = burst.frames.firstOrNull()?.let { it.jpeg?.takeIf { f -> f.length() > 0 } ?: it.dng } ?: return 0.0
    return runCatching { android.media.ExifInterface(file.path).getAttributeDouble(android.media.ExifInterface.TAG_EXPOSURE_TIME, 0.0) }
        .getOrDefault(0.0)
}

/** Dec 18: the cards for this run, the one selected first. */
private fun stackChoices(burst: BurstInfo, frameS: Double): List<StackChoice> {
    val raw = burst.frames.count { it.dng?.let { f -> f.length() > 0 } == true } >= 2
    return when {
        raw && burst.kind == RunKind.StarTrails -> listOf(StackChoice.StarTrails, StackChoice.Astro, StackChoice.Smooth)
        raw && burst.kind == RunKind.Astro -> listOf(StackChoice.Astro, StackChoice.StarTrails)
        raw && frameS >= 1.0 -> listOf(StackChoice.Smooth, StackChoice.StarTrails, StackChoice.Movers, StackChoice.Astro)
        frameS >= 1.0 || burst.isNight -> listOf(StackChoice.Smooth, StackChoice.LightAndStarTrails, StackChoice.Movers)
        else -> listOf(StackChoice.Smooth, StackChoice.LightTrails, StackChoice.Movers)
    }
}

/** Stack into one photo: the run's stacks, which frames, and the stack's own options. */
@Composable
private fun StackSheet(
    burst: BurstInfo,
    selectedCount: Int,
    shownIndex: Int,
    onClose: () -> Unit,
    onStack: (FrameStack.Mode, align: FrameStack.Align, onlySelected: Boolean) -> Unit,
    onNightStack: (FrameStack.NightStack, kelvin: Int, onlySelected: Boolean) -> Unit
) {
    val frameS = remember(burst.folder) { frameSeconds(burst) }
    val choices = remember(burst.folder, frameS) { stackChoices(burst, frameS) }
    var choice by remember(burst.folder) { mutableStateOf(choices.first()) }
    // Dec 13: a timed run is a tripod run (shift only); a burst is handheld.
    var align by remember { mutableStateOf(if (burst.isTimed) FrameStack.Align.Tripod else FrameStack.Align.Handheld) }
    // Astro: aligned on the stars, or a plain average (Off).
    var starAlign by remember { mutableStateOf(true) }
    // Astro's white balance: as shot, or a Night preset.
    var kelvin by remember { mutableStateOf(0) }
    var onlySelected by remember { mutableStateOf(false) }
    // Astro on a run past its limit: "All" means the limit's worth around the frame shown (see onNightStack).
    val astroWindow = choice == StackChoice.Astro && burst.frames.size > FrameStack.ASTRO_MAX_FRAMES
    val windowStart = if (astroWindow)
        (shownIndex - FrameStack.ASTRO_MAX_FRAMES / 2).coerceIn(0, burst.frames.size - FrameStack.ASTRO_MAX_FRAMES) else 0
    val frames = if (onlySelected) selectedCount else if (astroWindow) FrameStack.ASTRO_MAX_FRAMES else burst.frames.size
    val tooMany = choice == StackChoice.Astro && frames > FrameStack.ASTRO_MAX_FRAMES
    com.rawr.camera.ui.X14uSheet("STACK INTO ONE PHOTO", onClose) {
        // Dec 12 (user, mockup approved): the shared effect cards (Long exposure and Night use the same ones). Dec 18
        // (user): all visible, never scrolled.
        Row(Modifier.fillMaxWidth().height(118.dp), horizontalArrangement = Arrangement.spacedBy(if (choices.size > 3) 5.dp else 7.dp)) {
            choices.forEach { c ->
                com.rawr.camera.ui.X14uEffectCard(
                    c.effect, selected = c == choice, enabled = true, width = null, modifier = Modifier.weight(1f),
                    line = c.line ?: c.effect.line
                ) { choice = c }
            }
        }
        com.rawr.camera.ui.X14uSheetLabel("Frames")
        com.rawr.camera.ui.X14uSegments(listOf(
            if (astroWindow) "${FrameStack.ASTRO_MAX_FRAMES} around this one" else "All ${burst.frames.size}",
            "Selected $selectedCount"), if (onlySelected) 1 else 0,
            { onlySelected = it == 1 }, enabled = { it == 0 || selectedCount >= 2 })
        when {
            choice == StackChoice.Astro -> {
                com.rawr.camera.ui.X14uSheetLabel("Align")
                com.rawr.camera.ui.X14uSegments(listOf("On the stars", "Off"), if (starAlign) 0 else 1, { starAlign = it == 0 })
                com.rawr.camera.ui.X14uSheetLabel("White balance")
                val presets = listOf("As shot" to 0) + com.rawr.camera.ui.NIGHT_WB_PRESETS.map { (name, k) ->
                    (if (name == "Moonlight") "Moon" else if (name == "Daylight") "Day" else name) to k }
                com.rawr.camera.ui.X14uSegments(presets.map { it.first }, presets.indexOfFirst { it.second == kelvin }.coerceAtLeast(0),
                    { kelvin = presets[it].second })
            }
            choice.mode != null -> {
                com.rawr.camera.ui.X14uSheetLabel("Align")
                val aligns = FrameStack.Align.entries
                com.rawr.camera.ui.X14uSegments(aligns.map { it.label }, aligns.indexOf(align), { align = aligns[it] })
            }
        }
        com.rawr.camera.ui.X14uSheetDivider()
        val span = ((frames - 1).coerceAtLeast(0) * burst.intervalS).let { if (it >= 60) "${(it + 30) / 60} min" else "$it s" }
        Text(
            if (frames < 2) "Needs 2 frames or more"
            else if (tooMany) "Astro takes up to ${FrameStack.ASTRO_MAX_FRAMES} frames (about 10 min): select fewer"
            else when (choice) {
                StackChoice.Smooth -> if (burst.isTimed) "Like one $span exposure" else "Less noise, motion blurred"
                StackChoice.LightTrails, StackChoice.LightAndStarTrails -> "The brightest of each point: trails of moving lights"
                StackChoice.Movers -> "What stays still: passers-by and cars go (two passes)"
                StackChoice.StarTrails -> "$frames frames · $span of sky turning · as the run's own photo · DNG + JPEG"
                StackChoice.Astro -> (if (astroWindow && !onlySelected)
                    "Frames ${burst.frames[windowStart].number}–${burst.frames[windowStart + frames - 1].number} of ${burst.frames.size} (Astro takes up to ${FrameStack.ASTRO_MAX_FRAMES}) · "
                    else "$frames frames · ") + "$span · sky and ground stacked apart, hot pixels out · DNG + JPEG"
            } + " · to " + BurstStore.exportDir(burst).removeSuffix("/"),
            color = Color.White.copy(alpha = .7f), fontSize = 12.sp
        )
        com.rawr.camera.ui.X14uSegments(listOf("Cancel", "Stack"), null, { i ->
            if (i == 0) onClose()
            else {
                val mode = choice.mode
                val night = choice.night
                if (mode != null) onStack(mode, align, onlySelected)
                else if (night != null) onNightStack(
                    if (night == FrameStack.NightStack.Astro && !starAlign) FrameStack.NightStack.Average else night,
                    if (night == FrameStack.NightStack.Astro) kelvin else 0, onlySelected)
            }
        }, enabled = { it == 0 || (frames >= 2 && !tooMany) }, emphasis = 1)
    }
}

/**
 * Dec 13 (user: no desktop HDR software): merge an exposure bracket set into one photo (exposure fusion): shadows
 * from the brighter frames, highlights from the darker ones, no tone mapping. Align Tripod (shift) by default.
 */
@Composable
private fun HdrSheet(
    burst: BurstInfo,
    selectedCount: Int,
    onClose: () -> Unit,
    onMerge: (FrameStack.Align, onlySelected: Boolean, strength: Float, output: HdrOutput, deghost: Boolean) -> Unit
) {
    var output by remember { mutableStateOf(HdrOutput.Jpeg) }
    // Dec 13: Align starts from how the set was taken (the bracket panel's Tripod | Handheld).
    var align by remember { mutableStateOf(if (burst.bracketTripod) FrameStack.Align.Tripod else FrameStack.Align.Handheld) }
    // Dec 13 (user: many frames looked flat): Strength, the fusion blended back toward the 0 EV frame.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var strength by remember { mutableStateOf(HdrStrength.load(ctx)) }
    var onlySelected by remember { mutableStateOf(false) }
    val frames = if (onlySelected) selectedCount else burst.frames.size
    val evs = burst.bracketEvs.orEmpty()
    com.rawr.camera.ui.X14uSheet("MERGE HDR", onClose) {
        com.rawr.camera.ui.X14uSheetLabel("Frames")
        com.rawr.camera.ui.X14uSegments(listOf("All ${burst.frames.size}", "Selected $selectedCount"), if (onlySelected) 1 else 0,
            { onlySelected = it == 1 }, enabled = { it == 0 || selectedCount >= 2 })
        com.rawr.camera.ui.X14uSheetLabel("Align")
        val aligns = FrameStack.Align.entries
        com.rawr.camera.ui.X14uSegments(aligns.map { it.label }, aligns.indexOf(align), { align = aligns[it] })
        com.rawr.camera.ui.X14uSheetLabel("Strength (less = the 0 EV frame's contrast)")
        val strengths = HdrStrength.CHOICES
        com.rawr.camera.ui.X14uSegments(strengths.map { "${(it * 100).toInt()}%" }, strengths.indexOf(strength),
            { strength = strengths[it]; HdrStrength.save(ctx, strength) }, enabled = { output == HdrOutput.Jpeg || output == HdrOutput.Both })
        // Dec 13 (user): deghosting: where something moved (leaves, people, water), the 0 EV frame alone.
        var deghost by remember { mutableStateOf(HdrDeghost.load(ctx)) }
        com.rawr.camera.ui.X14uSheetLabel("Deghost (moving things from the 0 EV frame only)")
        com.rawr.camera.ui.X14uSegments(listOf("On", "Off"), if (deghost) 0 else 1, { deghost = it == 0; HdrDeghost.save(ctx, deghost) })
        // Dec 13 (user: "DNG later in post"): the RAW merge, a linear DNG with the whole set's range to edit.
        com.rawr.camera.ui.X14uSheetLabel("Save")
        val outputs = HdrOutput.entries
        com.rawr.camera.ui.X14uSegments(outputs.map { it.label }, outputs.indexOf(output), { output = outputs[it] },
            enabled = { it == 0 || burst.frames.any { f -> f.dng?.let { d -> d.length() > 0 } == true } })
        com.rawr.camera.ui.X14uSheetDivider()
        Text(
            (if (frames < 2) "Needs 2 frames or more" else
                (if (output == HdrOutput.Edit) "The DNG merge, then a choice of app to develop it: Rawr's DNG editor, Lightroom or another RAW editor"
                else if (output == HdrOutput.Dng) "One linear DNG with the set's range, opening at the 0 EV frame's brightness"
                else "Shadows from the bright frames, highlights from the dark ones") +
                    (if (evs.size >= 2 && !onlySelected) " · %+.1f … %+.1f EV".format(Locale.US, evs.first(), evs.last()) else "")) +
                " · to " + BurstStore.exportDir(burst).removeSuffix("/"),
            color = Color.White.copy(alpha = .7f), fontSize = 12.sp
        )
        com.rawr.camera.ui.X14uSegments(listOf("Cancel", "Merge"), null, { i ->
            if (i == 0) onClose() else onMerge(align, onlySelected, strength, output, deghost)
        }, enabled = { it == 0 || frames >= 2 }, emphasis = 1)
    }
}

/**
 * One tick per frame: before the shutter press tinted, frames on screen / selected in the accent; tap or drag to move.
 * The shutter press is its own marker (a dashed white line under a shutter icon, "0 s" below it), so the accent line
 * only ever means the frame on screen.
 */
@Composable
private fun Timeline(burst: BurstInfo, index: Int, selected: Set<Int>, ready: (Int) -> Boolean, onIndex: (Int) -> Unit) {
    val n = burst.frames.size
    fun at(x: Float, width: Float) = ((x / width) * n).toInt().coerceIn(0, n - 1)
    val press = burst.frames.indexOfFirst { it.number == burst.pressNumber }
    val pre = burst.frames.count { it.number < burst.pressNumber }
    val marked = press >= 0 && pre > 0
    Column(Modifier.fillMaxWidth().background(Color(0xFF141312), RoundedCornerShape(14.dp)).border(1.dp, Line, RoundedCornerShape(14.dp))
        .padding(horizontal = 12.dp, vertical = 8.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(56.dp)
                .pointerInput(n) { detectTapGestures { onIndex(at(it.x, size.width.toFloat())) } }
                .pointerInput(n) { detectDragGestures { change, _ -> onIndex(at(change.position.x, size.width.toFloat())) } }
        ) {
            val step = size.width / n
            val tickW = (step * .55f).coerceIn(1f, 3f * density)
            // Top 16 dp: the shutter icon; ticks below it, selection marks at the bottom.
            val top = 16f * density
            val tickBottom = top + (size.height - top) * .72f
            burst.frames.forEachIndexed { i, f ->
                val x = step * (i + .5f)
                // Frames still preparing for playback are dim.
                val color = (if (f.number < burst.pressNumber) PreTint else Color(0xFFBDBDBD)).copy(alpha = if (ready(i)) 1f else .3f)
                drawLine(color, Offset(x, top + 6f), Offset(x, tickBottom), tickW)
                if (f.number in selected) drawLine(CaptureColors.Accent, Offset(x, top + (size.height - top) * .8f), Offset(x, size.height), tickW * 1.4f)
            }
            if (marked) {
                val x = step * press
                drawLine(Color.White, Offset(x, 14f * density), Offset(x, tickBottom + 2f * density), 1.5f * density,
                    pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3f * density, 2f * density)))
                val c = Offset(x, 7f * density)
                drawCircle(Color.White, 6.5f * density, c, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density))
                drawCircle(Color.White, 3.5f * density, c)
            }
            val cx = step * (index + .5f)
            drawLine(CaptureColors.Accent, Offset(cx, top), Offset(cx, tickBottom + 2f * density), 3f * density)
        }
        val fps = burst.fps.coerceAtLeast(1).toFloat()
        if (burst.isTimed) {
            // A timed run: the clock at its first and last photo.
            val clock = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            Box(Modifier.fillMaxWidth()) {
                Text(clock.format(Date(burst.startedAt)), color = Muted, fontFamily = Mono, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.CenterStart))
                Text(clock.format(Date(burst.startedAt + (n - 1).coerceAtLeast(0) * burst.intervalS * 1000L)), color = Muted,
                    fontFamily = Mono, fontSize = 10.sp, modifier = Modifier.align(Alignment.CenterEnd))
            }
        } else Column {
        Box(Modifier.fillMaxWidth()) {
            Text(if (pre > 0) "−%.1f s".format(Locale.US, pre / fps) else "0 s", color = Muted, fontFamily = Mono, fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterStart))
            Text("+%.1f s".format(Locale.US, (n - pre) / fps), color = Muted, fontFamily = Mono, fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterEnd))
            // "0 s" under the shutter line, unless it would run into the end labels.
            val fraction = if (marked) press / n.toFloat() else -1f
            if (fraction in .14f..0.86f) {
                Text("0 s", color = Color.White, fontFamily = Mono, fontSize = 10.sp,
                    modifier = Modifier.layout { measurable, constraints ->
                        val p = measurable.measure(constraints.copy(minWidth = 0))
                        layout(constraints.maxWidth, p.height) {
                            p.place((constraints.maxWidth * fraction - p.width / 2f).toInt()
                                .coerceIn(0, (constraints.maxWidth - p.width).coerceAtLeast(0)), 0)
                        }
                    })
            }
        }
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            LegendKey(PreTint, "before shutter")
            LegendKey(Color(0xFFBDBDBD), "while held")
            LegendKey(CaptureColors.Accent, "on screen", narrow = true)
        }
        }
    }
}

@Composable
private fun LegendKey(color: Color, label: String, narrow: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(if (narrow) 3.dp else 8.dp, 8.dp).background(color))
        Spacer(Modifier.width(4.dp))
        Text(label, color = Muted, fontSize = 10.sp)
    }
}

/**
 * Develop: a chooser with Rawr's renderer first, then every app that takes a DNG (Lightroom's "Add to Lightroom",
 * Snapseed…). The frame lives in Rawr's private storage, so it's lent read-only through a content link
 * (FileProvider, res/xml/shared_file_paths.xml). False when the file can't be shared.
 */
internal fun developWith(context: Context, dng: java.io.File): Boolean {
    val uri = runCatching {
        androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", dng)
    }.getOrNull() ?: return false
    val mime = "image/x-adobe-dng"
    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = android.content.ClipData.newRawUri(dng.name, uri)
    val rawr = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .setClass(context, com.rawr.camera.renderer.RendererActivity::class.java)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val chooser = Intent.createChooser(send, "Develop with")
        .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf<android.os.Parcelable>(rawr))
    return runCatching { context.startActivity(chooser) }.isSuccess
}

/** Dec 13: what the HDR sheet saves: the fused JPEG, the RAW merge DNG, or both. */
internal enum class HdrOutput(val label: String) { Jpeg("JPEG"), Dng("DNG"), Both("Both"), Edit("Edit DNG") }
