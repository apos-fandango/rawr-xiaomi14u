package com.rawr.camera.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.rawr.camera.model.ScopePresentation

/** UI-facing preview slots and measurements. Native integration belongs to CaptureRoute. */
data class CapturePreview(
    val nativeContent: Boolean = false,
    val deviceRotationDegrees: Int = 0,
    val content: @Composable (Modifier) -> Unit = { ViewfinderFixture(it) },
    val faceOverlay: @Composable () -> Unit = {},
    val onScopePresentation: (List<ScopePresentation>) -> Unit = {},
    /** X14U focus loupe: [x, y, w, h, wx0, wy0, wx1, wy1, corner] in viewfinder fractions; null = off. */
    val onLoupe: (FloatArray?, Boolean) -> Unit = { _, _ -> },
    /** Latest focus meter value (relative; < 0 = none). */
    val focusMeter: () -> Float = { -1f },
    /** X14U Night star peaking (Dec 18): on / off with the lens position asked (dioptres). */
    val onStarPeak: (Boolean, Float) -> Unit = { _, _ -> },
    /** The stars under the loupe (JSON, see NativePreviewEngine.starPeakSnapshot); "{}" = none yet. */
    val starPeak: () -> String = { "{}" },
    /** A copy of what the viewfinder shows now (half size), or null; delivered on the main thread. */
    val snapshot: ((android.graphics.Bitmap?) -> Unit) -> Unit = { it(null) },
    /** X14U (Dec 24): viewfinder frames shown so far (the lens switch blur waits for the new lens's frames). */
    val framesShown: () -> Long = { 0L },
    /** X14U (Dec 27): those of them on the exposure that stays (after a camera start: Rawr's own has taken over). */
    val framesSettled: () -> Long = { 0L }
)
