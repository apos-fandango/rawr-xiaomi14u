package com.rawr.camera.settings.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LensOverridesTest {
    private val base = SettingsCatalog.initialState().values
    private val lenses = listOf(
        LensProfile("1x", "2").copy(
            overrides = mapOf("detail.demosaic" to DemosaicAlgorithm.entries.last().name, "detail.fccSteps" to "5"),
            options = listOf(LensOption("50 mp", listOf(LensOptionChoice("Off"), LensOptionChoice("On", runAs = "50MP")),
                toggle = true))
        ),
        LensProfile("3.2x", "4"),
        LensProfile("50MP", "2").copy(overrides = mapOf("detail.sharpening" to "Sharpest"))
    )
    private val settings = base.copy(lensProfiles = lenses, lastLensId = "1x",
        demosaicAlgorithm = DemosaicAlgorithm.entries.first(), photoFccSteps = 2)

    @Test
    fun everySpecReadsBackWhatItWrites() {
        LensOverrides.all.forEach { spec ->
            val values = when (val kind = spec.kind) {
                is LensOverrideKind.Choice -> kind.values.map { it.first }
                is LensOverrideKind.Number -> listOf(kind.min, kind.max).map { v ->
                    if (kind.decimals == 0) Math.round(v).toString() else v.toString()
                }
                LensOverrideKind.Toggle -> listOf("true", "false")
            }
            values.forEach { value ->
                assertEquals(value.toFloatOrNull() ?: value, spec.read(spec.write(base, value)).let { it.toFloatOrNull() ?: it },
                    "${spec.key} = $value")
            }
        }
    }

    @Test
    fun activeLensOverridesApplyAndOthersFollowGlobal() {
        val effective = settings.withLensOverrides()
        assertEquals(DemosaicAlgorithm.entries.last(), effective.demosaicAlgorithm)
        assertEquals(5, effective.photoFccSteps)
        val tele = settings.copy(lastLensId = "3.2x").withLensOverrides()
        assertEquals(DemosaicAlgorithm.entries.first(), tele.demosaicAlgorithm)
        assertEquals(2, tele.photoFccSteps)
    }

    @Test
    fun runAsLensUsesItsOwnOverridesInPhotoOnly() {
        val fifty = settings.copy(lensProfiles = lenses.map { if (it.name == "1x") it.selectOption(0, 1) else it })
        assertEquals("50MP", fifty.overrideLens()?.name)
        val effective = fifty.withLensOverrides()
        assertEquals(CaptureSharpeningLevel.Sharpest, effective.photoCaptureSharpeningLevel)
        assertEquals(DemosaicAlgorithm.entries.first(), effective.demosaicAlgorithm)
        assertEquals("1x", fifty.copy(captureModeId = "video").overrideLens()?.name)
    }

    @Test
    fun captureEditsGoToTheOverrideWhenTheLensHasOne() {
        // Demosaic is overridden on 1x: the edit lands on 1x, the global value stays.
        val other = DemosaicAlgorithm.entries[1]
        val edited = settings.editThroughLens { it.copy(demosaicAlgorithm = other) }
        assertEquals(DemosaicAlgorithm.entries.first(), edited.demosaicAlgorithm)
        assertEquals(other.name, edited.lensProfiles!!.first().overrides["detail.demosaic"])
        // HDR+ isn't a lens setting: the global value changes, the lens keeps its overrides.
        val hdr = settings.editThroughLens { it.copy(experimentalMultiframeEnabled = true) }
        assertTrue(hdr.experimentalMultiframeEnabled)
        assertEquals(lenses.first().overrides, hdr.lensProfiles!!.first().overrides)
    }

    @Test
    fun noSettingIsOwnedTwice() {
        assertFalse(LensOverrides.all.any { it.key.startsWith("ae.") || it.key.startsWith("tone.") ||
            it.key.startsWith("multiframe.") || it.key.startsWith("detail.denoise") })
    }
}
