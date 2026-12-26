package com.rawr.camera.integration

import com.rawr.camera.model.*

/** Applied readouts and optimistic held rail presentation from native state. */
internal object NativeExposurePresentation {
    // A new spot is metered a few frames after it was put there; until then the exposure still counts as settled.
    private const val SPOT_REACT_MS = 400L
    // On a scene that never stands still (a TV) the ring stops pulsing anyway.
    private const val SPOT_GIVE_UP_MS = 3_000L

    /**
     * X14U (Dec 26, user): the spot ring pulsed for good, nothing ever told it that the exposure had arrived. It pulses
     * until the exposure settles, then stands still for as long as the spot is metered.
     */
    fun settledSpot(spot: SpotAeUiState, exposureSettled: Boolean, nowMs: Long): SpotAeUiState {
        if (!spot.active || spot.status != TargetStatus.Settling) return spot
        val age = nowMs - spot.placedAtMs
        val arrived = age >= SPOT_GIVE_UP_MS || (exposureSettled && age >= SPOT_REACT_MS)
        return if (arrived) spot.copy(status = TargetStatus.Settled) else spot
    }

    fun project(
        current: CaptureUiState,
        snapshot: NativeCameraUiSnapshot,
        projection: NativeExposureProjection,
        videoFpsChanged: Boolean
    ): CaptureUiState {
        // Applied/telemetry readouts stay in shutter speeds (1/N) in every
        // mode, including Video: the monitor mirrors the actual exposure.
        // The shutter control resolves through the candidate labels, so
        // it shows degrees in Video (see CompactExposureButton).
        // Long exposure pending: the viewfinder runs 1/5 s at raised ISO;
        // show what the capture will use instead.
        val deferred = snapshot.deferredCaptureExposureNs > 0L
        val shownExposureNs = if (deferred) snapshot.deferredCaptureExposureNs else snapshot.appliedExposureTimeNs
        val shownSensitivity =
            if (deferred && snapshot.deferredCaptureReportedSensitivity > 0) snapshot.deferredCaptureReportedSensitivity
            else snapshot.appliedSensitivity
        val applied =
            ExposureAppliedState(
                shutter =
                    shownExposureNs?.let {
                        AppliedExposureReadout(
                            ExposureFormat.formatShutterNs(it),
                            projection.shutterValuesNs
                                .minByOrNull { (_, v) ->
                                    kotlin.math.abs(v - it)
                                }?.key
                        )
                    },
                iso =
                    shownSensitivity?.let { real ->
                        // Dec 15: with digital gain in the frames the readout is the effective ISO, in the accent.
                        val gain = snapshot.digitalGainEv.takeIf { !deferred && it > .05f } ?: 0f
                        val effective = if (gain > 0f) Math.round(real * Math.pow(2.0, gain.toDouble())).toInt() else real
                        AppliedExposureReadout(
                            effective.toString(),
                            projection.isoValues
                                .minByOrNull { (_, v) ->
                                    kotlin.math.abs(v - effective)
                                }?.key,
                            digitalGain = gain > 0f
                        )
                    },
                evOrMeter =
                    if (snapshot.exposureMode == 0) {
                        snapshot.appliedEvSteps?.let { steps ->
                            AppliedExposureReadout(
                                ExposureFormat.formatEv(steps * snapshot.evStep),
                                projection.evSteps.entries
                                    .firstOrNull {
                                        it.value ==
                                            steps
                                    }?.key
                            )
                        }
                    } else {
                        null
                    }
            )
        // S/I own one axis in application/Camera2 state. The native snapshot is
        // necessarily one or more frames behind a just-selected held value, so
        // feeding that stale Camera2 request back into Compose makes the rail
        // visibly jump/revert and can make priority control appear nonfunctional.
        // Keep held request selections stable while gestures await the
        // backend. Applied readouts remain CaptureResult truth above.
        val requestedShutterId =
            if (current.exposureControl.mode == ExposureMode.ShutterPriority ||
                (current.exposureControl.mode == ExposureMode.Manual && snapshot.semanticExposureMode in 1..2) ||
                videoFpsChanged) {
                current.exposureControl.requestedShutterId
            } else if (snapshot.requestedShutterAngleDegrees != null && snapshot.semanticExposureMode in 1..2) {
                projection.shutterAnglesDeg.entries.firstOrNull { it.value == snapshot.requestedShutterAngleDegrees }?.key
                    ?: current.exposureControl.requestedShutterId
            } else {
                projection.shutterValuesNs.minByOrNull { (_, v) -> kotlin.math.abs(v - snapshot.requestedExposureTimeNs) }?.key
                    ?: current.exposureControl.requestedShutterId
            }
        val requestedIsoId =
            if (current.exposureControl.mode == ExposureMode.IsoPriority) {
                current.exposureControl.requestedIsoId
            } else {
                (snapshot.requestedExtendedSensitivity.takeIf { it > 0 } ?: snapshot.requestedSensitivity).let { iso ->
                    projection.isoValues.minByOrNull { (_, v) -> kotlin.math.abs(v - iso) }?.key
                }
                    ?: current.exposureControl.requestedIsoId
            }
        val requestedEvId =
            projection.evSteps.entries
                .firstOrNull { it.value == snapshot.requestedEvSteps }
                ?.key
                ?: current.exposureControl.requestedEvId
        val longExposure = LongExposureUiState(
            deferredNs = snapshot.deferredCaptureExposureNs,
            activeNs = snapshot.longExposureNs,
            startMs = snapshot.longExposureStartMs,
            lastHonored = snapshot.lastLongExposureHonored,
            totalMs = snapshot.longExposureTotalMs
        )
        return current.copy(
            exposureApplied = applied,
            spotAe = if (snapshot.semanticExposureMode != 0) current.spotAe.copy(active = false)
                else settledSpot(current.spotAe, snapshot.exposureSettled, System.nanoTime() / 1_000_000L),
            sensitivityBoost = snapshot.appliedPostRawSensitivityBoost,
            longExposure = longExposure,
            rawFps = snapshot.appliedRawFps,
            viewfinderFps = snapshot.measuredViewfinderFps,
            exposureControl = current.exposureControl.copy(
                mode = ExposureMode.entries.getOrElse(snapshot.semanticExposureMode) { ExposureMode.Auto },
                requestedShutterId = requestedShutterId,
                requestedIsoId = requestedIsoId,
                requestedEvId = requestedEvId
            )
        )
    }
}
