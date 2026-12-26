package com.rawr.camera.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * X14U (Nov 19): the order of the modes on the mode dial. Long-press a mode and drag it to move it (as the preset
 * cards). Kept across launches; read as Compose state, so the dial follows at once.
 */
internal object X14uModeOrder {
    val DEFAULT = listOf(X14uMode.Night, X14uMode.Motion, X14uMode.Photo, X14uMode.Video, X14uMode.Burst, X14uMode.Pano)

    private var prefs: SharedPreferences? = null

    var modes by mutableStateOf(DEFAULT)
        private set

    /**
     * Dec 11 (user): Motion was hidden until it was finished. Dec 12 (user): Long exp. is shown;
     * `adb shell setprop debug.rawr.motion 0` (then restart the app) hides it again. Its place in the stored order is
     * kept either way.
     */
    val motionEnabled: Boolean by lazy { com.rawr.camera.integration.DebugProps.int("debug.rawr.motion", 1) != 0 }

    /** Modes a release offers at all (Long exp. can be switched off by the debug prop). */
    val offered: List<X14uMode> get() = if (motionEnabled) modes else modes.filter { it != X14uMode.Motion }

    /** Off the dial on a new install (Dec 26, user: the least used modes live in the Modes panel). */
    private val OFF_AT_FIRST = setOf(X14uMode.Night, X14uMode.Burst, X14uMode.Pano)

    /** X14U (Dec 13): modes the user took off the dial in the Modes panel (still opened from there). */
    var hidden by mutableStateOf(emptySet<X14uMode>())
        private set

    /** The modes on the dial: the offered ones, without those the user took off. */
    val visible: List<X14uMode> get() = offered.filter { it !in hidden }

    /** Photo always stays; at least two modes stay on the dial. */
    fun canTakeOff(mode: X14uMode): Boolean = mode != X14uMode.Photo && mode !in hidden && visible.size > 2

    fun setOnStrip(mode: X14uMode, on: Boolean) {
        if (!on && !canTakeOff(mode)) return
        val next = if (on) hidden - mode else hidden + mode
        if (next == hidden) return
        hidden = next
        prefs?.edit()?.putString("hidden", next.joinToString(",") { it.name })?.apply()
    }

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_mode_order", Context.MODE_PRIVATE)
        prefs = p
        modes = decode(p.getString("order", null))
        // An app updated from an earlier version keeps its row: every mode on it, or what the user chose.
        if (!p.contains("hidden") && !p.contains("dial")) {
            val fresh = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).let { it.firstInstallTime == it.lastUpdateTime }
            }.getOrDefault(false)
            p.edit().putInt("dial", 1).apply {
                if (fresh) putString("hidden", OFF_AT_FIRST.joinToString(",") { it.name })
            }.apply()
        }
        hidden = p.getString("hidden", null).orEmpty().split(',')
            .mapNotNull { name -> X14uMode.entries.firstOrNull { it.name == name } }
            .filter { it != X14uMode.Photo }.toSet()
    }

    /** Stored names in order; unknown names (Pro, now Photo) dropped, missing modes added at the end in the default order. */
    private fun decode(raw: String?): List<X14uMode> {
        val stored = raw.orEmpty().split(',').mapNotNull { name -> X14uMode.entries.firstOrNull { it.name == name } }.distinct()
        // A mode new since the order was stored goes in after the mode before it in the default order (Dec 10: Motion
        // lands next to Night), else at the end.
        val out = stored.toMutableList()
        DEFAULT.forEachIndexed { i, m ->
            if (m in out) return@forEachIndexed
            val after = DEFAULT.getOrNull(i - 1)?.let { out.indexOf(it) } ?: -1
            if (after >= 0) out.add(after + 1, m) else out.add(m)
        }
        return out
    }

    fun set(next: List<X14uMode>) {
        // A reorder of the dial keeps a hidden Motion next to the mode it followed.
        val missing = modes.filter { it !in next }
        val merged = next.toMutableList()
        missing.forEach { h ->
            val before = modes.getOrNull(modes.indexOf(h) - 1)
            val at = before?.let { merged.indexOf(it) } ?: -1
            if (at >= 0) merged.add(at + 1, h) else merged.add(0, h)
        }
        val fixed = decode(merged.joinToString(",") { it.name })
        modes = fixed
        prefs?.edit()?.putString("order", fixed.joinToString(",") { it.name })?.apply()
    }
}
