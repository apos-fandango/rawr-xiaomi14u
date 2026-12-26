package com.rawr.camera.settings.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Xiaomi 14 Ultra Photography Kit: what the grip's dial turns (read from its raw USB reports). */
enum class GripDial(val label: String, val key: String) {
    Ev("EV", "ev"),
    Shutter("Shutter", "ss"),
    Iso("ISO", "iso"),
    WhiteBalance("White balance", "wb"),
    Aperture("Aperture", "f"),
    Focus("Focus", "af"),
    Zoom("Zoom", "zoom")
}

/**
 * X14U (Nov 19): what the grip's zoom lever does in Photo: step along the lens pill (as tapping it), or zoom
 * smoothly while held (as the long-press zoom ruler). Video and Pano always step. Kept across launches.
 */
object GripLeverSettings {
    enum class Mode(val label: String) { Lenses("Lens steps"), Zoom("Smooth zoom") }

    private var prefs: android.content.SharedPreferences? = null

    var mode by androidx.compose.runtime.mutableStateOf(Mode.Lenses)
        private set

    fun init(context: android.content.Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_grip_lever", android.content.Context.MODE_PRIVATE)
        prefs = p
        mode = Mode.entries.firstOrNull { it.name == p.getString("mode", null) } ?: Mode.Lenses
    }

    fun select(next: Mode) {
        mode = next
        prefs?.edit()?.putString("mode", next.name)?.apply()
    }
}

/** X14U (Nov 29): what a grip control can change (the dial, or the lever: T = next, W = previous). */
enum class GripTarget(val label: String, val key: String) {
    Ev("EV", "ev"),
    Shutter("Shutter", "ss"),
    Iso("ISO", "iso"),
    WhiteBalance("White balance", "wb"),
    Aperture("Aperture", "f"),
    Focus("Focus", "af"),
    Zoom("Zoom", "zoom"),
    Metering("Metering", "ae.metering"),
    AeEngine("Rawr AE / Device AE", "ae"),
    Profile("Profile", "profile"),
    FilmRecipe("Film recipe", "film.recipe"),
    Preset("Preset", "preset"),
    LutStrength("LUT strength", "profile.strength"),
    Frames("Merge frames", "frames"),
    Selected("Selected control", "selected");

    companion object {
        fun of(dial: GripDial): GripTarget = entries.firstOrNull { it.key == dial.key } ?: Ev
    }
}

/** The zoom lever: lens steps, smooth zoom, or a [GripTarget] stepped once per press. */
data class GripLever(val code: String) {
    val target: GripTarget? get() = GripTarget.entries.firstOrNull { "t:${it.name}" == code }
    val label: String get() = when (code) {
        LENS_STEPS.code -> "Lens steps"
        SMOOTH_ZOOM.code -> "Smooth zoom"
        else -> target?.label ?: "Lens steps"
    }

    companion object {
        val LENS_STEPS = GripLever("lens")
        val SMOOTH_ZOOM = GripLever("smooth")
        fun of(target: GripTarget) = GripLever("t:${target.name}")
        val entries: List<GripLever> = listOf(LENS_STEPS, SMOOTH_ZOOM) +
            GripTarget.entries.filter { it != GripTarget.Zoom }.map { of(it) }
        fun parse(code: String?): GripLever? = entries.firstOrNull { it.code == code }
    }
}

/** What a grip button (Rec button, its hold, the half press) does. */
enum class GripButton(val label: String, val help: String? = null) {
    Record("Record", "Starts / stops a recording. Outside Video: switches to Video"),
    RecordLocked("Record locked", "Records with exposure, focus and WB locked (Video lock settings). Outside Video: switches to Video"),
    PhotoVideo("Photo / Video", "Switches between Photo and Video"),
    Focus("Focus", "Focuses at the focus point. Held as the half press in Photo and Burst, it keeps focus and exposure until you let go"),
    CenterFocus("Centre focus", "Puts the focus point back in the middle and focuses there"),
    AfLock("AF lock on / off"),
    FiftyMp("50 MP on / off", "The lens's 50 MP option (Photo)"),
    Hdr("HDR+ on / off"),
    Film("Film on / off"),
    NextPreset("Next preset"),
    NextFilmRecipe("Next film recipe", "Turns film on if it is off"),
    AeEngine("Rawr AE ↔ Device AE"),
    OpenLook("Open Look panel"),
    OpenTools("Open Tools panel", "At the page used last"),
    OpenMyPanel("Open My panel"),
    Nothing("Nothing")
}

/** The capture modes the grip is set for separately. */
enum class GripMode(val label: String) { Photo("Photo"), Video("Video"), Burst("Burst"), Pano("Pano") }

/** One mode's grip setup; null = the default ([GripControlSettings.resolve]). */
data class GripModeControls(
    val dial: GripTarget? = null,
    val lever: GripLever? = null,
    val rec: GripButton? = null,
    val recHold: GripButton? = null,
    val halfPress: GripButton? = null
)

/** A mode's grip setup with the defaults filled in. */
data class GripResolved(
    val dial: GripTarget,
    val lever: GripLever,
    val rec: GripButton,
    val recHold: GripButton,
    val halfPress: GripButton
)

/**
 * X14U (Nov 29): the Photography Kit grip set per mode (dial, lever, Rec button, its hold, half press), plus the
 * global hold time and menu navigation. Defaults reproduce the earlier behaviour: the dial as the old Dial setting,
 * the lever as the old Zoom lever setting in Photo (lens steps elsewhere), the Rec button switching to Video
 * (recording in Video, held: recording locked while Video lock is on) and the half press focusing.
 */
object GripControlSettings {
    val HOLD_TIMES = listOf(500, 1000, 1500)

    private var prefs: android.content.SharedPreferences? = null

    var modes by androidx.compose.runtime.mutableStateOf<Map<GripMode, GripModeControls>>(emptyMap())
        private set
    /** While a menu or panel is open, the grip moves through it (lever: item, dial: value, Rec: Enter, half press: Back). */
    var navigateMenus by androidx.compose.runtime.mutableStateOf(false)
        private set
    var holdMs by androidx.compose.runtime.mutableStateOf(1000)
        private set

    fun init(context: android.content.Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_grip_controls", android.content.Context.MODE_PRIVATE)
        prefs = p
        // Dec 26: Pro became Photo; its setup goes with it (the old Photo's stays only where Pro had none).
        val parts = listOf("dial", "lever", "rec", "hold", "half")
        if (parts.any { p.contains("Pro.$it") }) p.edit().apply {
            parts.forEach { part ->
                val value = p.getString("Pro.$part", null)
                if (value == null) remove("Photo.$part") else putString("Photo.$part", value)
                remove("Pro.$part")
            }
        }.commit()
        navigateMenus = p.getBoolean("nav", false)
        holdMs = p.getInt("holdMs", 1000).takeIf { it in HOLD_TIMES } ?: 1000
        modes = GripMode.entries.associateWith { m ->
            GripModeControls(
                dial = GripTarget.entries.firstOrNull { it.name == p.getString("${m.name}.dial", null) },
                lever = GripLever.parse(p.getString("${m.name}.lever", null)),
                rec = GripButton.entries.firstOrNull { it.name == p.getString("${m.name}.rec", null) },
                recHold = GripButton.entries.firstOrNull { it.name == p.getString("${m.name}.hold", null) },
                halfPress = GripButton.entries.firstOrNull { it.name == p.getString("${m.name}.half", null) }
            )
        }
    }

    fun resolve(mode: GripMode, legacyDial: GripDial, videoLock: Boolean): GripResolved {
        val c = modes[mode] ?: GripModeControls()
        return GripResolved(
            dial = c.dial ?: GripTarget.of(legacyDial),
            lever = c.lever ?: if (mode == GripMode.Photo && GripLeverSettings.mode == GripLeverSettings.Mode.Zoom) GripLever.SMOOTH_ZOOM
                else GripLever.LENS_STEPS,
            rec = c.rec ?: GripButton.Record,
            recHold = c.recHold ?: if (mode == GripMode.Video && videoLock) GripButton.RecordLocked else GripButton.Nothing,
            halfPress = c.halfPress ?: GripButton.Focus
        )
    }

    fun set(mode: GripMode, next: GripModeControls) {
        modes = modes + (mode to next)
        prefs?.edit()?.apply {
            fun put(key: String, value: String?) { if (value == null) remove("${mode.name}.$key") else putString("${mode.name}.$key", value) }
            put("dial", next.dial?.name)
            put("lever", next.lever?.code)
            put("rec", next.rec?.name)
            put("hold", next.recHold?.name)
            put("half", next.halfPress?.name)
        }?.apply()
    }

    /** Photo's setup (as it resolves now) into every other mode. */
    fun copyPhotoToAll(legacyDial: GripDial, videoLock: Boolean) {
        val r = resolve(GripMode.Photo, legacyDial, videoLock)
        val c = GripModeControls(r.dial, r.lever, r.rec, r.recHold, r.halfPress)
        GripMode.entries.forEach { set(it, c) }
    }

    fun reset(mode: GripMode) = set(mode, GripModeControls())

    fun chooseNavigateMenus(on: Boolean) {
        navigateMenus = on
        prefs?.edit()?.putBoolean("nav", on)?.apply()
    }

    fun chooseHoldMs(ms: Int) {
        holdMs = ms
        prefs?.edit()?.putInt("holdMs", ms)?.apply()
    }
}
