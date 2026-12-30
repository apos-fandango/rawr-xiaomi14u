package com.rawr.camera.night

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Dec 11 (user): Settings → RAW → Learned pixels. The learned maps (written by the native HotPixelMemory, one file per lens and
 * RAW size in files/hot_pixels) with Forget, and "Learn from the next photo": a flag file the next single photo reads.
 * That photo, if dark (a covered lens), counts every stand-out pixel as confirmed at once and writes teach_result
 * ("ok <lens> <n>" or "bright <lens> 0"), which the camera shows as a short message.
 */
internal object HotPixelTeach {
    /** [warm]: warm-pixel clusters learned from merges (X14U, Dec 21: [file] with the .warm extension, same format). */
    data class LearnedMap(val file: File, val lens: String, val width: Int, val height: Int, val learned: Int, val warm: Int = 0) {
        val warmFile: File get() = File(file.parentFile, file.nameWithoutExtension + ".warm")
    }

    /** Armed: the viewfinder shows the hint until the next photo answers. Compose state. */
    var armed by mutableStateOf(false)
        private set

    private fun dir(filesDir: File) = File(filesDir, "hot_pixels")
    private fun flag(filesDir: File) = File(dir(filesDir), "teach")
    private fun result(filesDir: File) = File(dir(filesDir), "teach_result")

    /** The stored maps, largest lens name order; [LearnedMap.learned] counts sites seen in 2 photos or more. */
    fun maps(filesDir: File): List<LearnedMap> =
        dir(filesDir).listFiles { f -> f.isFile && (f.name.endsWith(".bin") || f.name.endsWith(".warm")) }.orEmpty()
            .mapNotNull { f -> Regex("^(.+)_(\\d+)x(\\d+)\\.(bin|warm)$").find(f.name)?.let { it to f } }
            .groupBy { (m, _) -> keyOf(m) }
            .map { (key, entries) ->
                val (lens, w, h) = key
                val bin = entries.firstOrNull { it.first.groupValues[4] == "bin" }?.second
                val warm = entries.firstOrNull { it.first.groupValues[4] == "warm" }?.second
                LearnedMap(bin ?: File(dir(filesDir), "${lens}_${w}x$h.bin"), lens, w, h,
                    bin?.let(::countLearned) ?: 0, warm?.let(::countLearned) ?: 0)
            }.sortedBy { it.lens }

    private fun keyOf(m: MatchResult) = Triple(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3].toInt())

    /**
     * Entries: 5 uint32 header (magic "RHPM", version, width, height, count), then uint32 site + uint16 hits.
     * Version 1; a .warm list 2 since Dec 30 (older ones hold thin bright details too and are not used any more).
     */
    private fun countLearned(file: File): Int = runCatching {
        val bytes = file.readBytes()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = if (file.extension == "warm") 2 else 1
        if (bytes.size < 20 || b.getInt(0) != 0x4d504852 || b.getInt(4) != version) return 0
        val count = b.getInt(16)
        var learned = 0
        var at = 20
        repeat(count) {
            if (at + 6 > bytes.size) return learned
            if ((b.getShort(at + 4).toInt() and 0xffff) >= 2) learned++
            at += 6
        }
        learned
    }.getOrDefault(0)

    fun forget(map: LearnedMap) {
        map.file.delete()
        map.warmFile.delete()
    }

    fun arm(filesDir: File) {
        dir(filesDir).mkdirs()
        result(filesDir).delete()
        flag(filesDir).writeText("")
        armed = true
    }

    fun cancel(filesDir: File) {
        flag(filesDir).delete()
        armed = false
    }

    /** On camera start: still armed if the flag is there (the app was closed before the photo). */
    fun refresh(filesDir: File) {
        armed = flag(filesDir).exists()
    }

    /** The answer of the photo that read the flag, once: the message to show, or null while none. */
    fun takeResult(filesDir: File): String? {
        val f = result(filesDir)
        if (!f.exists()) return null
        val parts = runCatching { f.readText().trim().split(' ') }.getOrDefault(emptyList())
        f.delete()
        armed = false
        val lens = parts.getOrNull(1).orEmpty()
        return when (parts.getOrNull(0)) {
            "ok" -> "Learned ${parts.getOrNull(2) ?: "0"} hot pixels on $lens"
            "bright" -> "Too bright to learn: cover the lens completely and try again"
            else -> null
        }
    }
}
