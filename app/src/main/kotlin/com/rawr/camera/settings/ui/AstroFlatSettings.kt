package com.rawr.camera.settings.ui

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.rawr.camera.night.AstroFlatRequest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Night Astro flat calibration (Dec 10): the stored flats (one per lens and aperture), "Use flats", and capturing one
 * (opens the camera's flat screen for the lens and aperture selected there).
 */
@Composable
internal fun AstroFlatSettings() {
    val context = LocalContext.current
    val filesDir = context.filesDir
    var refresh by remember { mutableIntStateOf(0) }
    val stored = remember(refresh) { AstroFlatRequest.stored(filesDir) }
    val enabled = remember(refresh) { AstroFlatRequest.enabled(filesDir) }
    val date = remember { SimpleDateFormat("MMM d", Locale.getDefault()) }
    SettingsGroup(
        title = "Astro flat calibration",
        description = "Evens out the lens's light falloff in Astro's Stars shots (JPEG and the DNG's shading map). " +
            "One flat per lens and aperture: cover the lens with a white T-shirt or paper and point it at an even " +
            "light (dusk sky or a white screen). Without a flat, Astro uses the camera's own shading, which leaves " +
            "the corners of a dark sky darker."
    ) {
        stored.forEachIndexed { i, s ->
            if (i > 0) SettingDivider()
            SettingsRow(
                title = "${s.lens} · f/${"%.2f".format(s.fNumber).trimEnd('0').trimEnd('.')}",
                value = "Calibrated " + date.format(Date(s.modifiedMillis)),
                testTag = "astro_flat_${s.file.nameWithoutExtension}",
                trailing = {
                    CompactPill("Remove", selected = false) {
                        s.file.delete()
                        refresh++
                    }
                }
            )
        }
        if (stored.isNotEmpty()) SettingDivider()
        SettingsRow(
            title = "Capture a flat",
            value = "For the lens and aperture selected in the camera",
            testTag = "astro_flat_capture",
            onClick = {
                AstroFlatRequest.open.value = true
                var c: android.content.Context? = context
                while (c is android.content.ContextWrapper && c !is Activity) c = c.baseContext
                (c as? Activity)?.finish()
            }
        )
        SettingDivider()
        SettingsSwitchRow(
            title = "Use flats",
            checked = enabled,
            value = if (enabled) null else "Off: the camera's shading, as before",
            testTag = "astro_flat_use"
        ) {
            AstroFlatRequest.setEnabled(filesDir, it)
            refresh++
        }
    }
}
