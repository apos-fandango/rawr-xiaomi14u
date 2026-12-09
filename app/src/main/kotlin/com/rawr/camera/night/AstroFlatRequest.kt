package com.rawr.camera.night

import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * Night Astro flat calibration (Dec 10). Settings asks the camera screen to open the flat screen (the calibration
 * needs the live camera), and lists / removes the stored flats. Files: `<filesDir>/astro_flats/<lensId>_f<100 x
 * f-number>.rflat`, written by the native sampler (session/AstroFlatSampler) and read by the Astro capture; "Use
 * flats" off = the file `off` in the same folder.
 */
object AstroFlatRequest {
    /** True: the camera shows the flat screen (for the lens and aperture selected there). */
    val open = MutableStateFlow(false)

    data class Stored(val file: File, val lens: String, val fNumber: Float, val modifiedMillis: Long)

    private fun dir(filesDir: File) = File(filesDir, "astro_flats")

    fun stored(filesDir: File): List<Stored> =
        dir(filesDir).listFiles { f -> f.isFile && f.name.endsWith(".rflat") }.orEmpty().mapNotNull { f ->
            val m = Regex("^(.+)_f(\\d+)\\.rflat$").find(f.name) ?: return@mapNotNull null
            Stored(f, m.groupValues[1], m.groupValues[2].toInt() / 100f, f.lastModified())
        }.sortedWith(compareBy({ it.lens }, { it.fNumber }))

    fun enabled(filesDir: File): Boolean = !File(dir(filesDir), "off").exists()

    fun setEnabled(filesDir: File, on: Boolean) {
        val marker = File(dir(filesDir), "off")
        if (on) marker.delete() else {
            dir(filesDir).mkdirs()
            marker.writeText("off")
        }
    }
}
