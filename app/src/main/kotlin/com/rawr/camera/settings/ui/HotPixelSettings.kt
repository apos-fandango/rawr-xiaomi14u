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
            "the JPEG and the DNG from then on. Merged photos also find warm pixels, faint dots that show in dark " +
            "shots (on 50 MP each is a small cluster); one found in two merges is fixed in single photos too. " +
            "To teach a lens at once, tap Learn: the camera switches to Photo at " +
            "1/2 s, ISO 800, merge off; cover the lens completely and take one photo. Your settings come back after."
    ) {
        maps.forEachIndexed { i, m ->
            if (i > 0) SettingDivider()
            SettingsRow(
                title = "${m.lens} · ${m.width}×${m.height}",
                value = if (m.warm > 0) "%,d pixels · %,d warm".format(m.learned, m.warm) else "%,d pixels learned".format(m.learned),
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
        // Armed (the camera waits in Photo at 1/2 s, ISO 800): cancel here too, or with the badge in the viewfinder.
        val armedNow = remember(refresh) { HotPixelTeach.refresh(filesDir); HotPixelTeach.armed }
        if (armedNow) SettingsRow(
            title = "Learning from the next photo",
            value = "The camera waits in Photo at 1/2 s, ISO 800, merge off",
            testTag = "hot_pixels_armed",
            trailing = {
                CompactPill("Cancel", selected = false) {
                    HotPixelTeach.cancel(filesDir)
                    refresh++
                }
            }
        ) else SettingsRow(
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
