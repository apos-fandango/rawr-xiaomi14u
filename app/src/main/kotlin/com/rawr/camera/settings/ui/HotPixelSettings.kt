package com.rawr.camera.settings.ui

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.rawr.camera.night.HotPixelTeach
import com.rawr.camera.settings.architecture.OpenSection
import com.rawr.camera.settings.architecture.SetHotPixelCleanup
import com.rawr.camera.settings.architecture.SetHotPixelStrength
import com.rawr.camera.settings.architecture.SetSaveBaseDng
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.settings.model.ChoiceSelectorKind
import com.rawr.camera.settings.model.HotPixelStrength
import com.rawr.camera.settings.model.SettingsSection
import com.rawr.camera.settings.model.SettingsUiState

/**
 * Settings → RAW (Dec 27, user: "should the settings that affect directly the raw be in dng settings?"; DNG before): what
 * happens to the sensor's data and its file. What Rawr makes of it (demosaic, denoise, ...) is under Image. The switch
 * with a strength follows a mod Adam Muhammad posted, which had two sliders.
 */
@Composable
internal fun DngSettings(state: SettingsUiState, dispatch: SettingsDispatch) {
    val v = state.values
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("Dng")) {
        SettingsGroup(title = "Hot pixels") {
            SettingsSwitchRow(
                title = "Hot pixel cleanup",
                checked = v.hotPixelCleanup,
                value = "Before demosaicing",
                supportingText = "Low, Medium and High set how hard one photo is searched for new hot pixels: in its JPEG, and " +
                    "in every frame of a merge. High can take faint stars for hot pixels: use Low for single photos of the " +
                    "night sky. Learned pixels are fixed at every level, also in the DNG of a single photo, which gets only " +
                    "those. Off leaves the RAW as captured. Stars, Star trails and Long exp. clean their stacks by themselves.",
                testTag = SettingsTestTags.row("Dng", "hot_pixel_cleanup")
            ) { dispatch.invoke(SetHotPixelCleanup(it)) }
            if (v.hotPixelCleanup) {
                CompactChoiceRow(HotPixelStrength.entries, v.hotPixelStrength, { it.label }) {
                    dispatch.invoke(SetHotPixelStrength(it))
                }
            }
            SettingDivider()
            val filesDir = LocalContext.current.filesDir
            SettingsRow(
                title = "Learned pixels",
                value = remember { learnedPixelSummary(HotPixelTeach.maps(filesDir).map { it.lens to it.learned }) },
                testTag = SettingsTestTags.row("Dng", "learned_pixels"),
                onClick = { dispatch.invoke(OpenSection(SettingsSection.HotPixels)) }
            )
        }
        SettingsGroup(
            title = "DNG file",
            description = "Lossless writes compressed DNGs at roughly half the size. Uncompressed keeps the legacy byte layout."
        ) {
            SelectorDropdownRow(state, ChoiceSelectorKind.DngCompression, dispatch, title = "DNG compression")
            SettingDivider()
            SettingsSwitchRow(
                title = "Save base DNG",
                checked = v.saveBaseDng,
                value = "With merged photos",
                supportingText = "Also saves the unmerged base frame as a DNG: a fallback if the merge ghosts.",
                testTag = SettingsTestTags.row("Dng", "save_base_dng")
            ) { dispatch.invoke(SetSaveBaseDng(it)) }
        }
    }
}

/** "1x 3,204 · 3x 2,981": each lens once, its RAW sizes added up. */
internal fun learnedPixelSummary(maps: List<Pair<String, Int>>): String =
    maps.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }.filterValues { it > 0 }
        .entries.joinToString(" · ") { "%s %,d".format(java.util.Locale.US, it.key, it.value) }
        .ifEmpty { "None yet" }

/**
 * Dec 11 (user, mockup approved): the hot pixels learned per lens and RAW size, Forget, and "Learn from the next
 * photo" (back to the camera; the next photo, if the lens is covered, teaches every stuck pixel at once). A page of its
 * own since Dec 27; it was at the foot of Lens shading.
 */
@Composable
internal fun LearnedPixelSettings() {
    val context = LocalContext.current
    val filesDir = context.filesDir
    var refresh by remember { mutableIntStateOf(0) }
    val maps = remember(refresh) { HotPixelTeach.maps(filesDir) }
    SettingsPageContainer(testTag = SettingsTestTags.sectionRoot("HotPixels")) {
        SettingsGroup(
            title = "Lenses",
            description = "Photos learn stuck pixels by themselves: one that stands out alone in two photos is fixed in " +
                "the JPEG and the DNG from then on. Merged photos also find warm pixels, faint dots that show in dark " +
                "shots (on 50 MP each is a small cluster); one found in two merges is fixed in single photos too."
        ) {
            if (maps.isEmpty()) SettingsRow(title = "None yet", testTag = "hot_pixels_none")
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
        }
        SettingsGroup(title = "Teach a lens") {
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
                supportingText = "The camera switches to Photo at 1/2 s, ISO 800, merge off. Cover the lens completely and " +
                    "take one photo. Your settings come back after.",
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
}
