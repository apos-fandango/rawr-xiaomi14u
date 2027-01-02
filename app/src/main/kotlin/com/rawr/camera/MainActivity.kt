package com.rawr.camera

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.rawr.camera.architecture.TriggerCapture
import com.rawr.camera.integration.NativeCameraUiSnapshot
import com.rawr.camera.model.CaptureMode
import com.rawr.camera.settings.SettingsActivity
import com.rawr.camera.ui.CaptureRoute
import com.rawr.camera.ui.CaptureTheme
import com.rawr.camera.ui.VideoControlState
import com.rawr.camera.video.AvSyncProbe
import com.rawr.camera.video.P010WriterProbe
import com.rawr.camera.video.VideoCapabilityProbe
import com.rawr.camera.video.VideoEncoderProbe
import com.rawr.camera.video.VideoResolutionMode
import com.rawr.camera.video.VideoVulkanProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val captureViewModel: CaptureViewModel by viewModels()
    private var started = false
    private var startGeneration = 0L
    private var diagnosticCapturePending = false
    private var highlightReplayPending = false
    private var highlightReplayInputPath: String? = null
    private var diagnosticTargetCameraId: String? = null
    private var autoVideoSeconds = 0

    private val microphonePermissionLauncher: androidx.activity.result.ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            microphoneRecordingPermission.onResult(granted)
        }
    private val microphoneRecordingPermission: com.rawr.camera.video.MicrophoneRecordingPermission =
        com.rawr.camera.video.MicrophoneRecordingPermission(
        lifecycle,
        { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
        { microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
        { ticket -> captureViewModel.recording.startAfterMicrophonePermission(ticket) }
    )

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && started) startPreviewAndMaybeDiagnosticCapture()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (OneViewfinder.closeIfSecond(this, restored = savedInstanceState != null)) return
        // Dev/test hooks: win over persisted settings via the startup override
        // (applied when the settings stream emits, so there is no race).
        captureViewModel.applyStartupVideoOverrides(
            resolution = if (intent.hasExtra("raw_video_mode")) {
                VideoResolutionMode.fromName(intent.getStringExtra("raw_video_mode"))
            } else {
                null
            },
            fps = if (intent.hasExtra("raw_video_fps")) {
                intent.getIntExtra("raw_video_fps", 30).takeIf { it == 24 || it == 30 || it == 60 }
            } else {
                null
            }
        )
        enableEdgeToEdge()
        // Photography Kit grip (read over USB): half press focuses, full press shoots, the red button records.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                com.rawr.camera.integration.GripEvents.actions.collect { action -> onGripAction(action) }
            }
        }
        if (intent.getBooleanExtra("video_capability_probe", false)) {
            lifecycleScope.launch {
                val report = withContext(Dispatchers.IO) { VideoCapabilityProbe.report().toString(2) }
                withContext(Dispatchers.IO) {
                    java.io.File(filesDir, "video_capabilities.json").writeText(report)
                }
                android.util.Log.i("RawrVideoProbe", "Wrote video_capabilities.json")
            }
        }
        if (intent.getBooleanExtra("video_encoder_probe", false)) {
            val report = runBlocking(Dispatchers.IO) { VideoEncoderProbe.run(filesDir).toString(2) }
            java.io.File(filesDir, "video_encoder_probe.json").writeText(report)
            android.util.Log.i("RawrVideoProbe", "Wrote video_encoder_probe.json")
        }
        if (intent.getBooleanExtra("p010_writer_probe", false)) {
            // The probe creates its own VulkanContext; finish it before the
            // preview starts, because Rawr's Vulkan loader dispatch is shared.
            val report = runBlocking(Dispatchers.IO) { P010WriterProbe.run().toString(2) }
            java.io.File(filesDir, "p010_writer_probe.json").writeText(report)
            android.util.Log.i("RawrVideoProbe", "Wrote p010_writer_probe.json")
        }
        if (intent.getBooleanExtra("video_vulkan_probe", false)) {
            val report = runBlocking(Dispatchers.IO) { VideoVulkanProbe.run(filesDir).toString(2) }
            java.io.File(filesDir, "video_vulkan_probe.json").writeText(report)
            android.util.Log.i("RawrVideoProbe", "Wrote video_vulkan_probe.json")
        }
        if (intent.getBooleanExtra("av_sync_probe", false)) {
            val report = runBlocking(Dispatchers.IO) { AvSyncProbe.run(filesDir).toString(2) }
            java.io.File(filesDir, "av_sync_probe.json").writeText(report)
            android.util.Log.i("RawrVideoProbe", "Wrote av_sync_probe.json")
        }
        intent.getStringExtra(EXTRA_CAMERA_ID)?.takeIf { id -> id.toIntOrNull()?.let { it in 0..63 } == true }?.let {
            diagnosticTargetCameraId = it
            captureViewModel.selectCameraIdFromIntent(it)
        }
        autoVideoSeconds = intent.getIntExtra("raw_video_seconds", 0).coerceIn(0, 600)
        val encoderOverrideNames = listOf(
            "raw_video_bitrate", "raw_video_intra_frames", "raw_video_bitrate_mode",
            "raw_video_max_b_frames", "raw_video_audio_channels", "raw_video_audio_bitrate", "raw_video_bit_depth",
            "raw_video_audio_pcm_bits"
        )
        captureViewModel.recordingOptions = com.rawr.camera.video.RecordingOptions(
            shutterNs = if (BuildConfig.DEBUG && intent.hasExtra("raw_video_test_shutter_ns"))
                intent.getLongExtra("raw_video_test_shutter_ns", 33_333_333L) else null,
            iso = if (BuildConfig.DEBUG && intent.hasExtra("raw_video_test_iso"))
                intent.getIntExtra("raw_video_test_iso", 1600) else null,
            encoderOverrides = if (BuildConfig.DEBUG) encoderOverrideNames.filter(intent::hasExtra)
                .associateWith { intent.getIntExtra(it, 0) } else emptyMap(),
            inspectOutput = autoVideoSeconds > 0
        )
        captureViewModel.previewCoordinator.setPreferredAccessRoute(intent.getStringExtra(EXTRA_CAMERA_ROUTE))
        captureViewModel.previewCoordinator.setPreferredColorMode(intent.getStringExtra(EXTRA_COLOR_MODE))
        val diagnosticMode =
            when (intent.getStringExtra(EXTRA_DIAGNOSTIC_MODE)?.lowercase()) {
                null, "", "camera" -> 0
                "checker", "screen_checker" -> 1
                "tone_pattern" -> 2
                "linear_pattern" -> 3
                "linear_actual" -> 4
                "uv", "uv_transform" -> 5
                "raw_copy", "copy_raw" -> 6
                "raw_storage_viz", "raw_viz_storage" -> 7
                "raw_sampled_viz", "raw_viz_sampled" -> 8
                "raw_transfer_copy", "transfer_raw" -> 9
                "camera_direct", "direct_storage" -> 10
                "zero_copy_ab", "raw_zero_copy_ab", "zero_copy_mixed_cpu" -> 11
                "zero_copy_mixed_gpu" -> 12
                "zero_copy_compute_cpu", "zero_copy_storage_cpu" -> 13
                "zero_copy_compute_gpu", "zero_copy_storage_gpu" -> 14
                "zero_copy_final", "zero_copy_advanced" -> 15
                "zero_copy_buffer", "raw_zero_copy_buffer" -> 16
                else -> 0
            }
        captureViewModel.previewCoordinator.setPipelineDiagnostic(diagnosticMode)
        intent.getIntExtra(EXTRA_CPU_RAW_COPY_PROBE_FRAMES, 0).takeIf { it > 0 }?.let {
            captureViewModel.previewCoordinator.setCpuRawCopyProbeFrames(it.coerceAtMost(200))
        }
        diagnosticCapturePending = intent.getBooleanExtra(EXTRA_RAW_STILL_CAPTURE_ONCE, false)
        val replayRequestFile = java.io.File(filesDir, "highlight_replay_request.txt")
        val replayRequestPath =
            runCatching {
                replayRequestFile
                    .takeIf { it.isFile }
                    ?.readText()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        highlightReplayPending = intent.getBooleanExtra(EXTRA_HIGHLIGHT_REPLAY_ONCE, false) || replayRequestPath != null
        highlightReplayInputPath = intent.getStringExtra(EXTRA_HIGHLIGHT_REPLAY_INPUT)
            ?: replayRequestPath
            ?: java.io.File(filesDir, "highlight_replay_input.rgba16f").absolutePath
        if (highlightReplayPending) {
            val source = if (intent.getBooleanExtra(EXTRA_HIGHLIGHT_REPLAY_ONCE, false)) "intent" else "request_file"
            android.util.Log.i("RawrCamReplay", "HIGHLIGHT_REPLAY_STAGE intent_received source=$source")
        }
        setContent {
            val renderProfiles by captureViewModel.renderProfiles.collectAsStateWithLifecycle()
            val filmSimQuick by captureViewModel.filmSimQuick.collectAsStateWithLifecycle()
            val viewfinderQuick by captureViewModel.viewfinderQuick.collectAsStateWithLifecycle()
            val latestGalleryImage by captureViewModel.latestGalleryImage.collectAsStateWithLifecycle()
            val latestBurst by captureViewModel.latestBurst.collectAsStateWithLifecycle()
            // Timed burst on (Photo / Photo+): the thumbnail is the last run, opened in the burst viewer.
            val timedSettings by com.rawr.camera.burst.TimedBurstSettings.values.collectAsStateWithLifecycle()
            val videoSelection = androidx.compose.runtime.remember(captureViewModel) {
                captureViewModel.controller.state.map { it.videoCrop to it.videoFps }.distinctUntilChanged()
            }
            val initialVideoSelection = androidx.compose.runtime.remember(captureViewModel) {
                captureViewModel.controller.state.value.let { it.videoCrop to it.videoFps }
            }
            val selectedVideo by videoSelection.collectAsStateWithLifecycle(initialVideoSelection)
            val recording by captureViewModel.recording.state.collectAsStateWithLifecycle()
            val videoAudioInput by captureViewModel.videoAudioInput.collectAsStateWithLifecycle()
            val videoDiagnostics by captureViewModel.videoDiagnostics.collectAsStateWithLifecycle()
            val pano by captureViewModel.pano.collectAsStateWithLifecycle()
            val burst by captureViewModel.burst.collectAsStateWithLifecycle()
            val night by captureViewModel.night.collectAsStateWithLifecycle()
            val captureModeNow by androidx.compose.runtime.remember { captureViewModel.controller.state.map { it.captureMode } }
                .collectAsStateWithLifecycle(CaptureMode.Photo)
            val rawVideoOn by com.rawr.camera.video.RawVideoSettings.on.collectAsStateWithLifecycle()
            val latestRawClip by captureViewModel.latestRawClip.collectAsStateWithLifecycle()
            val rawClips = rawVideoOn && captureModeNow == CaptureMode.Video
            androidx.compose.runtime.LaunchedEffect(rawClips) { if (rawClips) captureViewModel.refreshLatestRawClip() }
            // Dec 11: timed runs live in Burst, whose thumbnail already shows the last burst or timed run.
            val timedThumb = false
            androidx.compose.runtime.LaunchedEffect(timedThumb) { if (timedThumb) captureViewModel.refreshLatestGalleryImage() }
            val panoStatus by captureViewModel.panoStatus.collectAsStateWithLifecycle()
            val fullSizeShot by captureViewModel.fullSizeShot.collectAsStateWithLifecycle()
            val fullSizeBusy by captureViewModel.fullSizeBusy.collectAsStateWithLifecycle()
            val tools by captureViewModel.tools.collectAsStateWithLifecycle()
            val presets by captureViewModel.presets.collectAsStateWithLifecycle()
            val filmRecipes by captureViewModel.filmRecipes.collectAsStateWithLifecycle()
            val lookCards by captureViewModel.lookCards.collectAsStateWithLifecycle()
            val lookHistogram by captureViewModel.lookHistogram.collectAsStateWithLifecycle()
            val stillsHint by captureViewModel.stillsHint.collectAsStateWithLifecycle()
            androidx.compose.runtime.LaunchedEffect(Unit) {
                captureViewModel.recording.errors.collect { message ->
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            }
            CaptureTheme {
                CaptureRoute(
                    controller = captureViewModel.controller,
                    previewCoordinator = captureViewModel.previewCoordinator,
                    renderProfiles = renderProfiles,
                    onSelectRenderProfile = captureViewModel::selectRenderProfileFromCapture,
                    onOpenSettings = { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) },
                    onOpenFilmSimSettings = {
                        startActivity(
                            SettingsActivity.openIntent(
                                this@MainActivity,
                                com.rawr.camera.settings.model.SettingsSection.FilmSim
                            )
                        )
                    },
                    onOpenLensSettings = { lensId ->
                        startActivity(SettingsActivity.openLensIntent(this@MainActivity, lensId))
                    },
                    onOpenMultiframeSettings = {
                        startActivity(
                            SettingsActivity.openIntent(
                                this@MainActivity,
                                com.rawr.camera.settings.model.SettingsSection.Multiframe
                            )
                        )
                    },
                    // Burst: the last burst (its cover) and the burst viewer; other modes the last photo.
                    // Video with RAW video on: the last RAW clip and their own screen (Jan 2, user).
                    latestImageUri = if (rawClips) latestRawClip else if (burst || timedThumb) latestBurst else latestGalleryImage,
                    onOpenLatestImage = {
                        if (rawClips) startActivity(com.rawr.camera.video.RawClipsActivity.intent(this@MainActivity))
                        else if (burst || timedThumb) startActivity(com.rawr.camera.burst.BurstViewerActivity.intent(this@MainActivity,
                            captureViewModel.latestBurstFolder))
                        // No Rawr photo to show (none yet, or all in the trash): the phone's gallery app (from utalpt
                        // dd748e6b by Paulo Gonçalves).
                        else latestGalleryImage?.let(::openGalleryImage) ?: openGalleryApp()
                    },
                    onOpenRenderer = { startActivity(Intent(this@MainActivity, com.rawr.camera.renderer.RendererActivity::class.java)) },
                    filmQuick = filmSimQuick,
                    onFilmEvent = captureViewModel::onFilmEvent,
                    quick = viewfinderQuick,
                    onQuickEvent = captureViewModel::onQuickEvent,
                    videoControls = VideoControlState(
                        resolution = selectedVideo.first.sizes().second.let { "${it.width}×${it.height}" },
                        fps = selectedVideo.second,
                        recording = recording.recording,
                        busy = recording.busy,
                        status = recording.status,
                        timing = recording.timing,
                        audio = videoAudioInput,
                        diagnostics = videoDiagnostics,
                        lastTake = recording.lastTake
                    ),
                    extras = com.rawr.camera.ui.CaptureExtras(
                    tools = tools,
                    onSetPhotoAspect = captureViewModel::setPhotoAspect,
                    onSetPanoProjection = captureViewModel::setPanoProjection,
                    onToggleLevel = captureViewModel::toggleLevel,
                    onSetHorizonMode = captureViewModel::setHorizonMode,
                    onSetStabilize = captureViewModel::setStabilize,
                    onSetPeakingSensitivity = captureViewModel::setPeakingSensitivity,
                    onSetLocationTagging = captureViewModel::setLocationTagging,
                    onToggleLensMirror = captureViewModel::toggleLensMirror,
                    stillsHint = stillsHint,
                    onStillsHintShown = captureViewModel::stillsHintShown,
                    onDigitalZoom = captureViewModel::setDigitalZoom,
                    night = night,
                    onSetNight = captureViewModel::setNight,
                    pano = pano,
                    onSetPano = captureViewModel::setPano,
                    burst = burst,
                    onSetBurst = captureViewModel::setBurst,
                    onArmPrecapture = captureViewModel::armPrecapture,
                    precaptureHeld = captureViewModel::precaptureHeld,
                    onLongBurstFps = captureViewModel::holdLongBurstFps,
                    onPanoUndo = captureViewModel::deletePanoFrame,
                    onPanoMerge = captureViewModel::mergePano,
                    onPanoToneHold = captureViewModel::setPanoToneHold,
                    panoStatus = panoStatus,
                    fullSizeShot = fullSizeShot,
                    fullSizeBusy = fullSizeBusy,
                    onFullSizeShot = captureViewModel::tryShootFullSize,
                    presets = presets,
                    presetActions = captureViewModel.presetActions,
                    filmRecipes = filmRecipes,
                    filmRecipeActions = captureViewModel.filmRecipeActions,
                    lookCards = lookCards,
                    lookCardActions = captureViewModel.lookCardActions,
                    lookHistogram = lookHistogram,
                    onLookHistogram = captureViewModel::setLookHistogram,
                    lookRefSettings = captureViewModel.lookRefSettings,
                    onLookReferences = captureViewModel::setLookReferences,
                    onLookRefShown = captureViewModel::setLookRefShown,
                    powerReading = captureViewModel.powerReading,
                    llfIdleSkip = captureViewModel.llfIdleSkip,
                    onLlfIdleSkip = captureViewModel::setLlfIdleSkip,
                    onEditSettings = captureViewModel::editSettings,
                    onToggleAudioMuted = captureViewModel::toggleAudioMuted,
                    onOpenVideoSettings = {
                        startActivity(
                            SettingsActivity.openIntent(
                                this@MainActivity,
                                com.rawr.camera.settings.model.SettingsSection.VideoEncoder
                            )
                        )
                    },
                    onOpenExposureSettings = {
                        startActivity(
                            SettingsActivity.openIntent(
                                this@MainActivity,
                                com.rawr.camera.settings.model.SettingsSection.Exposure
                            )
                        )
                    }
                    ),
                    onToggleVideoRecording = ::toggleVideoRecording
                )
            }
        }
    }

    // Photography Kit grip over USB (Settings → Display & Control): read while on screen, also when plugged in later.
    private var gripAttach: android.content.BroadcastReceiver? = null
    private fun startGrip() {
        if (captureViewModel.tools.value.gripUsb) com.rawr.camera.integration.GripUsbReader.start(this, quiet = true)
    }

    override fun onStart() {
        super.onStart()
        started = true
        reviewing = false
        reviewEnd?.cancel()
        com.rawr.camera.integration.GripUsbReader.review.returned()
        startGrip()
        if (gripAttach == null) {
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    if (intent.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) startGrip()
                    else com.rawr.camera.integration.GripUsbReader.stop()
                }
            }
            androidx.core.content.ContextCompat.registerReceiver(this, receiver, android.content.IntentFilter().apply {
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
            }, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            gripAttach = receiver
        }
        // A viewfinder you are only looking at must not time out; onStop clears this.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val generation = ++startGeneration
        lifecycleScope.launch {
            val renderer = com.rawr.camera.renderer.RendererStore.get(this@MainActivity)
            renderer.awaitReady()
            if (!started || generation != startGeneration) return@launch
            if (renderer.busy.value || renderer.hasInterruptedExport()) {
                startActivity(Intent(this@MainActivity, com.rawr.camera.renderer.RendererActivity::class.java))
                return@launch
            }
            captureViewModel.refreshLatestGalleryImage()
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startPreviewAndMaybeDiagnosticCapture()
            } else {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    private fun startPreviewAndMaybeDiagnosticCapture() {
        captureViewModel.startPreview()
        if (autoVideoSeconds > 0) {
            val seconds = autoVideoSeconds
            autoVideoSeconds = 0
            lifecycleScope.launch {
                var readyGeneration = 0L
                var readySamples = 0
                repeat(150) {
                    val snapshot = NativeCameraUiSnapshot.parse(
                        captureViewModel.previewCoordinator.cameraControlSnapshot())
                    if (snapshot != null && snapshot.appliedRawFps != null &&
                        snapshot.measuredViewfinderFps != null) {
                        readySamples = if (snapshot.generation == readyGeneration) readySamples + 1 else 1
                        readyGeneration = snapshot.generation
                    } else {
                        readySamples = 0
                    }
                    if (readySamples >= 3) {
                        captureViewModel.recording.start()?.join()
                        if (captureViewModel.recording.state.value.recording) {
                            delay(seconds * 1_000L)
                            captureViewModel.recording.stop()
                        }
                        return@launch
                    }
                    delay(100L)
                }
                android.util.Log.e("RawrVideo", "RAW stream not ready for auto recording")
            }
        }
        if (diagnosticCapturePending) {
            diagnosticCapturePending = false
            window.decorView.postDelayed({ captureViewModel.controller.dispatch(TriggerCapture) }, 750L)
        }
        if (highlightReplayPending) {
            highlightReplayPending = false
            lifecycleScope.launch {
                val input = highlightReplayInputPath
                if (input.isNullOrBlank()) return@launch
                // Consume the durable replay request only after the app has actually
                // entered replay handling. This makes cold-start delivery independent
                // of vendor intent-extra quirks while avoiding accidental replay on
                // ordinary subsequent launches.
                runCatching { java.io.File(filesDir, "highlight_replay_request.txt").delete() }
                repeat(200) {
                    val snapshot =
                        NativeCameraUiSnapshot.parse(
                            captureViewModel.previewCoordinator.cameraControlSnapshot()
                        )
                    if (snapshot != null &&
                        (diagnosticTargetCameraId == null || snapshot.cameraId == diagnosticTargetCameraId)
                    ) {
                        val result =
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                captureViewModel.previewCoordinator.runHighlightReplay(input)
                            }
                        android.util.Log.i("RawrCamReplay", result)
                        return@launch
                    }
                    delay(100L)
                }
                android.util.Log.e("RawrCamReplay", "HIGHLIGHT_REPLAY_FAIL camera_not_ready")
            }
        }
    }

    private fun openGalleryApp() {
        runCatching {
            startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT))
        }
    }

    private fun openGalleryImage(uri: Uri) {
        // A video (Nov 18: the newest capture can be one) opens as a video.
        val type = runCatching { contentResolver.getType(uri) }.getOrNull()?.takeIf { it.startsWith("video/") } ?: "image/jpeg"
        fun viewer(action: String) = Intent(action).apply {
            setDataAndType(uri, type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            // Dec 15 (user: the button opened a lone photo, not Google Photos): the camera "review" action first, as
            // stock cameras use, so the gallery shows the photo among the others; a plain view where nothing takes it.
            try {
                openForReview(viewer("com.android.camera.action.REVIEW"))
            } catch (_: ActivityNotFoundException) {
                openForReview(viewer(Intent.ACTION_VIEW))
            }
        } catch (_: ActivityNotFoundException) {
            // No compatible gallery/photo viewer is installed; keep the camera usable.
        } catch (_: SecurityException) {
            // The photo is gone (e.g. a pano frame deleted after its merge, Nov 17 crash): show the newest one instead.
            captureViewModel.refreshLatestGalleryImage()
        }
    }

    // X14U (Dec 28, user): with the photo open from the thumbnail, the grip's shutter comes back to shooting. Rawr goes on
    // reading the grip behind the gallery (10 minutes at most), and closes what it opened, which needs no permission.
    private var reviewing = false
    private var reviewEnd: kotlinx.coroutines.Job? = null

    @Suppress("DEPRECATION") // finishActivity needs the request code.
    private fun openForReview(intent: Intent) {
        startActivityForResult(intent, REVIEW_REQUEST)
        if (!com.rawr.camera.integration.GripUsbReader.running.value) return
        reviewing = true
        com.rawr.camera.integration.GripUsbReader.review.start { runOnUiThread(::backFromReview) }
        reviewEnd?.cancel()
        reviewEnd = lifecycleScope.launch {
            kotlinx.coroutines.delay(REVIEW_GRIP_MS)
            letGripGo("time")
        }
    }

    private fun backFromReview() {
        reviewEnd?.cancel()
        com.rawr.camera.integration.ButtonTest.note("USB: shutter pressed in the gallery, coming back")
        finishActivity(REVIEW_REQUEST)
        reviewEnd = lifecycleScope.launch {
            kotlinx.coroutines.delay(500L)
            if (started) return@launch
            // The gallery passed the photo on to another of its screens: clear all above ours. Android allows it only
            // while ours is under the screen in front, so it never comes up over another app.
            com.rawr.camera.integration.ButtonTest.note("USB: still in the gallery, clearing its screens")
            runCatching {
                startActivity(Intent(this@MainActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            kotlinx.coroutines.delay(1_500L)
            if (!started) letGripGo("no way back")
        }
    }

    /** The grip goes back to the system although Rawr isn't on screen again. */
    private fun letGripGo(why: String) {
        if (started || !reviewing) return
        reviewing = false
        com.rawr.camera.integration.ButtonTest.note("USB: review over ($why)")
        com.rawr.camera.integration.GripUsbReader.stop()
        dropGripAttach()
    }

    private fun dropGripAttach() {
        gripAttach?.let { runCatching { unregisterReceiver(it) } }
        gripAttach = null
    }

    override fun onDestroy() {
        if (reviewing) {
            com.rawr.camera.integration.GripUsbReader.stop()
            dropGripAttach()
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // Opened as Android's camera (CameraIntentActivity): Photo, or Video for the video camera action.
        CameraIntentRequest.take()?.let { captureViewModel.controller.dispatch(com.rawr.camera.architecture.SetCaptureMode(it)) }
        captureViewModel.foreground.resume(this)
        captureViewModel.setUiPresentationActive(true)
        if (com.rawr.camera.integration.FocusCheckRequest.take()) captureViewModel.startFocusCheck()
        com.rawr.camera.integration.DinoVisit.showIfAsked(this)
    }

    override fun onUserLeaveHint() {
        captureViewModel.setUiPresentationActive(false)
        super.onUserLeaveHint()
    }

    override fun onPause() {
        captureViewModel.stopFocusCheck()
        captureViewModel.setUiPresentationActive(false)
        captureViewModel.foreground.pause(this)
        super.onPause()
    }

    override fun onStop() {
        com.rawr.camera.integration.DinoVisit.hide()
        captureViewModel.foreground.pause(this)
        started = false
        startGeneration++
        captureViewModel.stopPreviewAfterRecording()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The grip goes back to the system when Rawr leaves the screen; with its photo open in the gallery, not yet.
        if (!reviewing || !com.rawr.camera.integration.GripUsbReader.running.value) {
            reviewing = false
            com.rawr.camera.integration.GripUsbReader.stop()
            dropGripAttach()
        }
        super.onStop()
    }

    // Button test (Tools): every key and dial event is shown instead of acting.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        com.rawr.camera.integration.ButtonTest.onKey(event) || com.rawr.camera.integration.DinoVisit.onKey(event) ||
            super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean =
        com.rawr.camera.integration.ButtonTest.onMotion(ev) || super.dispatchGenericMotionEvent(ev)

    // Volume down is a hardware shutter: photo capture, or start/stop in video.
    // Held-key repeats are dropped so one press is one shot, and the key is
    // consumed so the system volume panel never appears over the viewfinder.
    // Photography Kit grip (button test, Nov 2026): full press KEYCODE_CAMERA, half press KEYCODE_FOCUS, zoom lever
    // KEYCODE_ZOOM_IN / ZOOM_OUT. Its record button reaches no app; the dial sends KEYCODE_UNKNOWN (scan 240).
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (started && event.repeatCount == 0) triggerShutter()
            }
            KeyEvent.KEYCODE_CAMERA -> {
                if (started && event.repeatCount == 0) onGripAction(com.rawr.camera.integration.GripEvents.Action.Shutter)
            }
            // Half press: focus (and meter) where the focus point is.
            KeyEvent.KEYCODE_FOCUS -> {
                if (started && event.repeatCount == 0) onGripAction(com.rawr.camera.integration.GripEvents.Action.Focus)
            }
            KeyEvent.KEYCODE_ZOOM_IN, KeyEvent.KEYCODE_ZOOM_OUT -> {
                if (started && event.repeatCount == 0) {
                    com.rawr.camera.integration.GripEvents.lever(if (keyCode == KeyEvent.KEYCODE_ZOOM_IN) 1 else -1)
                }
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_CAMERA -> {
            shutterReleased()
            true
        }
        KeyEvent.KEYCODE_ZOOM_IN, KeyEvent.KEYCODE_ZOOM_OUT -> {
            com.rawr.camera.integration.GripEvents.lever(0)
            true
        }
        KeyEvent.KEYCODE_FOCUS -> {
            onGripAction(com.rawr.camera.integration.GripEvents.Action.FocusRelease)
            true
        }
        else -> super.onKeyUp(keyCode, event)
    }

    /**
     * Photography Kit grip (half press, full press, Rec button): the capture screen's grip controls first (Nov 29:
     * per mode actions, menu navigation); otherwise half press focuses, full press shoots, Rec switches to Video /
     * records.
     */
    private fun onGripAction(action: com.rawr.camera.integration.GripEvents.Action) {
        if (com.rawr.camera.integration.DinoVisit.onGrip(action)) return
        if (com.rawr.camera.integration.GripEvents.router?.invoke(action) == true) return
        when (action) {
            com.rawr.camera.integration.GripEvents.Action.Shutter -> triggerShutter()
            com.rawr.camera.integration.GripEvents.Action.ShutterRelease -> shutterReleased()
            com.rawr.camera.integration.GripEvents.Action.Focus ->
                captureViewModel.controller.dispatch(com.rawr.camera.architecture.Refocus)
            com.rawr.camera.integration.GripEvents.Action.Record ->
                if (captureViewModel.controller.state.value.captureMode != CaptureMode.Video) {
                    captureViewModel.controller.dispatch(com.rawr.camera.architecture.SetCaptureMode(CaptureMode.Video))
                } else {
                    toggleVideoRecording()
                }
            com.rawr.camera.integration.GripEvents.Action.RecordRelease,
            com.rawr.camera.integration.GripEvents.Action.FocusRelease -> Unit
        }
    }

    /** Burst: a shutter key let go ends the run. */
    private fun shutterReleased() {
        if (captureViewModel.burst.value) captureViewModel.controller.dispatch(com.rawr.camera.architecture.StopBurst)
    }

    private fun triggerShutter() {
        // Video is waiting for a photo ("Finishing photo…"): no other one now; a running long exposure can be stopped.
        if (captureViewModel.controller.state.value.videoPending &&
            !com.rawr.camera.integration.LongBurstRun.active.value &&
            com.rawr.camera.night.NightRun.run.value == null) return
        val override = com.rawr.camera.integration.GripEvents.shutterOverride
        if (captureViewModel.controller.state.value.captureMode != CaptureMode.Video && override?.invoke() == true) {
            Unit
        } else if (captureViewModel.burst.value && captureViewModel.controller.state.value.captureMode != CaptureMode.Video) {
            // Burst: held key = a run (ends on the key's release).
            captureViewModel.controller.dispatch(com.rawr.camera.burst.BurstControl.start())
        } else if (captureViewModel.controller.state.value.captureMode == CaptureMode.Video) {
            toggleVideoRecording()
        } else if (captureViewModel.night.value) {
            // Night (Dec 4): a shutter key takes the planned Night shot, as the screen's shutter does.
            // A run going: the key stops it (the frames in are merged).
            if (com.rawr.camera.night.NightRun.run.value != null)
                captureViewModel.controller.dispatch(com.rawr.camera.architecture.StopNight)
            else captureViewModel.controller.dispatch(
                com.rawr.camera.architecture.StartNight(com.rawr.camera.night.NightSettings.plan.value,
                    com.rawr.camera.night.NightSettings.timeS.value))
        } else if (!com.rawr.camera.integration.LongBurstRun.active.value && captureViewModel.tryShootFullSize()) {
            Unit
        } else {
            captureViewModel.controller.dispatch(TriggerCapture)
        }
    }

    private fun toggleVideoRecording() {
        val state = captureViewModel.recording.state.value
        if (state.recording || captureViewModel.controller.state.value.selfTimerRemainingMs != null ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            captureViewModel.recording.toggle()
        } else {
            captureViewModel.recording.permissionTicket()?.let(microphoneRecordingPermission::request)
        }
    }

    private companion object {
        const val REVIEW_REQUEST = 41
        const val REVIEW_GRIP_MS = 10 * 60_000L
        const val EXTRA_CAMERA_ID = "camera_id"
        const val EXTRA_CAMERA_ROUTE = "camera_route"
        const val EXTRA_DIAGNOSTIC_MODE = "diagnostic_mode"
        const val EXTRA_CPU_RAW_COPY_PROBE_FRAMES = "cpu_raw_copy_probe_frames"
        const val EXTRA_RAW_STILL_CAPTURE_ONCE = "raw_still_capture_once"
        const val EXTRA_COLOR_MODE = "color_mode"
        const val EXTRA_HIGHLIGHT_REPLAY_ONCE = "highlight_replay_once"
        const val EXTRA_HIGHLIGHT_REPLAY_INPUT = "highlight_replay_input"
    }
}
