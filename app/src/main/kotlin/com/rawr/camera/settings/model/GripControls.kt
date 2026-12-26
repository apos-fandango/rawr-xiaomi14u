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

/**
 * X14U (Dec 26, user): what the dial does depends on Photo's exposure mode, and in A (and in the other modes) on the lens:
 * only the 1x has an aperture to set, so only its rows offer Aperture.
 */
enum class GripDialSlot(val label: String, val key: String, val aperture: Boolean = false) {
    Manual("Dial in M", "dialM"),
    Shutter("Dial in S", "dialS"),
    AutoOn1x("Dial in A on the 1x", "dialA1", aperture = true),
    AutoElsewhere("Dial in A on other lenses", "dialA"),
    Iso("Dial in I", "dialI"),
    On1x("Dial on the 1x", "dial1", aperture = true),
    Elsewhere("Dial on other lenses", "dialX");

    /** What the row can be set to. */
    val targets: List<GripTarget> get() = GripTarget.entries.filter { aperture || it != GripTarget.Aperture }

    /** The row's setting when only the one dial setting from before is known. */
    fun from(before: GripTarget): GripTarget = when {
        before != GripTarget.Aperture || aperture -> before
        this == Manual || this == Shutter -> GripTarget.Shutter
        this == Iso -> GripTarget.Iso
        else -> GripTarget.Ev
    }

    companion object {
        fun of(mode: GripMode): List<GripDialSlot> =
            if (mode == GripMode.Photo) listOf(Manual, Shutter, AutoOn1x, AutoElsewhere, Iso) else listOf(On1x, Elsewhere)

        /** The row in use: [exposure] in Photo, [on1x]: the lens has a variable aperture. */
        fun at(mode: GripMode, exposure: com.rawr.camera.model.ExposureMode, on1x: Boolean): GripDialSlot = when {
            mode != GripMode.Photo -> if (on1x) On1x else Elsewhere
            exposure == com.rawr.camera.model.ExposureMode.Manual -> Manual
            exposure == com.rawr.camera.model.ExposureMode.ShutterPriority -> Shutter
            exposure == com.rawr.camera.model.ExposureMode.IsoPriority -> Iso
            else -> if (on1x) AutoOn1x else AutoElsewhere
        }
    }
}

/** One mode's grip setup; null = the default ([GripControlSettings.resolve]). */
data class GripModeControls(
    /** The one dial setting from before Dec 26: what a row not set yet starts from. */
    val dial: GripTarget? = null,
    val dials: Map<GripDialSlot, GripTarget> = emptyMap(),
    val lever: GripLever? = null,
    val rec: GripButton? = null,
    val recHold: GripButton? = null,
    val halfPress: GripButton? = null
)

/** A mode's grip setup with the defaults filled in. */
data class GripResolved(
    val dials: Map<GripDialSlot, GripTarget>,
    val lever: GripLever,
    val rec: GripButton,
    val recHold: GripButton,
    val halfPress: GripButton
) {
    /**
     * The dial's job now. While the aperture can't change (50 MP holds it, a take on auto, Astro), a dial set to Aperture
     * does what it does on the other lenses.
     */
    fun dial(mode: GripMode, exposure: com.rawr.camera.model.ExposureMode, on1x: Boolean, apertureFree: Boolean): GripTarget {
        val target = dials[GripDialSlot.at(mode, exposure, on1x)] ?: GripTarget.Ev
        return if (target != GripTarget.Aperture || apertureFree) target
            else dials[GripDialSlot.at(mode, exposure, false)] ?: GripTarget.Ev
    }
}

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
                dials = GripDialSlot.of(m).mapNotNull { slot ->
                    slot.targets.firstOrNull { it.name == p.getString("${m.name}.${slot.key}", null) }?.let { slot to it }
                }.toMap(),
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
            dials = GripDialSlot.of(mode).associateWith { c.dials[it] ?: it.from(c.dial ?: GripTarget.of(legacyDial)) },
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
            GripDialSlot.of(mode).forEach { put(it.key, next.dials[it]?.name) }
            put("lever", next.lever?.code)
            put("rec", next.rec?.name)
            put("hold", next.recHold?.name)
            put("half", next.halfPress?.name)
        }?.apply()
    }

    /** Photo's setup (as it resolves now) into every other mode. */
    fun copyPhotoToAll(legacyDial: GripDial, videoLock: Boolean) {
        val r = resolve(GripMode.Photo, legacyDial, videoLock)
        val c = GripModeControls(lever = r.lever, rec = r.rec, recHold = r.recHold, halfPress = r.halfPress)
        GripMode.entries.forEach { mode ->
            // The other modes have no letters: they take what the dial does in A.
            set(mode, c.copy(dials = if (mode == GripMode.Photo) r.dials else mapOf(
                GripDialSlot.On1x to r.dials.getValue(GripDialSlot.AutoOn1x),
                GripDialSlot.Elsewhere to r.dials.getValue(GripDialSlot.AutoElsewhere)
            )))
        }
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
