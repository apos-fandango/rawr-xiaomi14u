package com.rawr.camera.settings.ui

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.rawr.camera.night.HotPixelTeach

/**
 * Dec 11 (user, mockup approved): the hot pixels learned per lens and RAW size, Forget, and "Learn from the next
 * photo" (back to the camera; the next photo, if the lens is covered, teaches every stuck pixel at once).
 */
@Composable
internal fun HotPixelSettings() {
    val context = LocalContext.current
    val filesDir = context.filesDir
    var refresh by remember { mutableIntStateOf(0) }
    val maps = remember(refresh) { HotPixelTeach.maps(filesDir) }
    SettingsGroup(
        title = "Hot pixels",
        description = "Photos learn stuck pixels by themselves: one that stands out alone in two photos is fixed in " +
            "the JPEG and the DNG from then on. To teach a lens at once: cover it completely, then take one photo in " +
            "Pro at 1/4 s or longer, ISO 800, merge off (a single frame)."
    ) {
        maps.forEachIndexed { i, m ->
            if (i > 0) SettingDivider()
            SettingsRow(
                title = "${m.lens} · ${m.width}×${m.height}",
                value = "%,d pixels learned".format(m.learned),
                testTag = "hot_pixels_${m.file.nameWithoutExtension}",
                trailing = {
                    CompactPill("Forget", selected = false) {
                        HotPixelTeach.forget(m)
                        refresh++
                    }
                }
            )
        }
        if (maps.isNotEmpty()) SettingDivider()
        SettingsRow(
            title = "Learn from the next photo",
            value = "For the lens selected in the camera",
            testTag = "hot_pixels_learn",
            onClick = {
                HotPixelTeach.arm(filesDir)
                var c: android.content.Context? = context
                while (c is android.content.ContextWrapper && c !is Activity) c = c.baseContext
                (c as? Activity)?.finish()
            }
        )
    }
}
