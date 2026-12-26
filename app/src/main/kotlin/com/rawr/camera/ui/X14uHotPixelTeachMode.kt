package com.rawr.camera.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.rawr.camera.architecture.CaptureDispatch
import com.rawr.camera.architecture.SetExposureCandidate
import com.rawr.camera.architecture.SetExposureMode
import com.rawr.camera.architecture.ToggleMultiframe
import com.rawr.camera.model.CaptureUiState
import com.rawr.camera.model.ExposureMode
import com.rawr.camera.model.ExposureParameter
import com.rawr.camera.night.HotPixelTeach

/**
 * Dec 11 (user: make it fool proof): while "Learn from the next photo" is armed, the camera goes to Pro with merge
 * off at 1/2 s and ISO 800 (M), held there until the photo answers or the badge is tapped (cancel); then the mode,
 * merge and Photo's exposure go back to what they were. The mode dial is disabled meanwhile (X14uIdleControlArea).
 */
private data class TeachRestore(
    val mode: X14uMode,
    val merge: Boolean,
    val exposureMode: ExposureMode,
    val shutterId: String?,
    val isoId: String?
)

/** Shutter and ISO candidates for the teach: 1/2 s and ISO 800, by their labels. */
private fun teachShutterId(state: CaptureUiState): String? = state.capabilities.shutter.candidates.firstOrNull {
    val l = it.displayLabel.lowercase().removeSuffix("s").removeSuffix("\"").trim()
    l == "1/2" || l == "0.5"
}?.id

private fun teachIsoId(state: CaptureUiState): String? = state.capabilities.iso.candidates.firstOrNull {
    it.displayLabel.lowercase().removePrefix("iso").trim() == "800"
}?.id

@Composable
internal fun X14uHotPixelTeachMode(state: CaptureUiState, dispatch: CaptureDispatch) {
    val extras = LocalCaptureExtras.current
    val current = currentX14uMode(state, extras.pano, extras.burst, extras.night)
    val armed = HotPixelTeach.armed
    var restore by remember { mutableStateOf<TeachRestore?>(null) }
    var startedFrom by remember { mutableStateOf<X14uMode?>(null) }
    val latest by rememberUpdatedState(state)
    val latestExtras by rememberUpdatedState(extras)

    // Into Photo, then (once Photo's own exposure memory has been applied) note what to give back.
    LaunchedEffect(armed, current) {
        if (!armed || restore != null) return@LaunchedEffect
        if (startedFrom == null) startedFrom = current
        if (current != X14uMode.Photo) {
            selectX14uMode(X14uMode.Photo, latest, dispatch, latestExtras)
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(700)
        val s = latest
        restore = TeachRestore(
            mode = startedFrom ?: X14uMode.Photo,
            merge = s.experimentalMultiframeEnabled,
            exposureMode = s.exposureControl.mode,
            shutterId = s.exposureControl.requestedShutterId,
            isoId = s.exposureControl.requestedIsoId
        )
    }

    // Held at merge off, M, 1/2 s, ISO 800 while armed: a change by hand is put back.
    LaunchedEffect(armed, restore, state.experimentalMultiframeEnabled, state.exposureControl, state.capabilities) {
        if (!armed || restore == null) return@LaunchedEffect
        val s = latest
        if (s.experimentalMultiframeEnabled) dispatch(ToggleMultiframe)
        if (ExposureMode.Manual in s.capabilities.supportedExposureModes && s.exposureControl.mode != ExposureMode.Manual)
            dispatch(SetExposureMode(ExposureMode.Manual))
        teachShutterId(s)?.let { if (s.exposureControl.requestedShutterId != it) dispatch(SetExposureCandidate(ExposureParameter.Shutter, it)) }
        teachIsoId(s)?.let { if (s.exposureControl.requestedIsoId != it) dispatch(SetExposureCandidate(ExposureParameter.Iso, it)) }
    }

    // Answered or cancelled: everything back, then the mode the teach started from.
    LaunchedEffect(armed) {
        if (armed) return@LaunchedEffect
        val r = restore ?: run { startedFrom = null; return@LaunchedEffect }
        val s = latest
        if (r.exposureMode in s.capabilities.supportedExposureModes && s.exposureControl.mode != r.exposureMode)
            dispatch(SetExposureMode(r.exposureMode))
        r.shutterId?.takeIf { s.capabilities.shutter.candidate(it) != null }
            ?.let { dispatch(SetExposureCandidate(ExposureParameter.Shutter, it)) }
        r.isoId?.takeIf { s.capabilities.iso.candidate(it) != null }
            ?.let { dispatch(SetExposureCandidate(ExposureParameter.Iso, it)) }
        if (latest.experimentalMultiframeEnabled != r.merge) dispatch(ToggleMultiframe)
        // Let Photo's exposure memory record the given-back values before leaving it.
        kotlinx.coroutines.delay(500)
        if (r.mode != X14uMode.Photo) selectX14uMode(r.mode, latest, dispatch, latestExtras)
        restore = null
        startedFrom = null
    }
}
