package com.rawr.camera.settings.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * A setting My panel can hold. [key] is the control's own key on the capture screen (AE and DETAIL cells, Tools tiles),
 * so the panel shows and changes the same value as its usual place.
 */
enum class MyPanelItem(val key: String, /** Under the value. */ val label: String, /** In the list to choose from. */ val title: String,
    val group: String) {
    Meter("ae.metering", "METER", "Meter", "AE"),
    Balance("ae.balance", "BALANCE", "Balance", "AE"),
    Faces("ae.faces", "FACES", "Faces", "AE"),
    Engine("ae", "AE", "Rawr AE", "AE"),
    DynamicRange("panel.dr", "DR", "Dynamic range", "AE"),
    Night("ae.night", "NIGHT", "Night", "LOW LIGHT"),
    Slowest("ae.slowest", "SLOWEST", "Slowest", "LOW LIGHT"),
    Gain("ae.gain", "GAIN", "Gain", "LOW LIGHT"),
    Sharpen("detail.sharpen", "SHARPEN", "Sharpen", "DETAIL"),
    Noise("detail.noise", "NOISE", "Noise", "DETAIL"),
    Fine("detail.fine", "FINE", "Fine", "DETAIL"),
    UltraHdr("panel.ultrahdr", "ULTRA HDR", "Ultra HDR", "DETAIL"),
    LocalTone("look.localtone", "LOCAL", "Local tone", "LOOK"),
    Dehaze("look.dehaze", "DEHAZE", "Dehaze", "LOOK"),
    Peaking("peaking", "PEAKING", "Peaking", "VIEW"),
    Histogram("hist", "HISTOGRAM", "Histogram", "VIEW"),
    Level("level", "LEVEL", "Level", "VIEW"),
    Grid("grid", "GRID", "Grid", "VIEW"),
    Aspect("aspect", "ASPECT", "Aspect", "VIEW"),
    RawHighlights("rawhl", "RAW HL", "Raw highlights", "VIEW"),
    Shadows("shadows", "SHADOWS", "Shadows", "VIEW"),
    FalseColour("falsecolor", "FALSE COL.", "False colour", "VIEW"),
    FiftyMp("lens.50mp", "50 MP", "50 MP", "LENS"),
    Dcg("lens.dcg", "DCG", "DCG", "LENS"),
    Merge("merge", "MERGE", "Merge", "LENS"),
    Frames("merge.frames", "FRAMES", "Frames", "LENS"),
    Ois("panel.ois", "OIS", "OIS", "LENS"),
    ContinuousAf("panel.caf", "CONT. AF", "Continuous AF", "FOCUS"),
    TapFocus("focus.taphold", "AF HOLD", "Tap focus hold", "FOCUS"),
    Loupe("focus.loupe", "LOUPE", "Loupe", "FOCUS")
}

/**
 * X14U My panel (Dec 26, user: like Olympus's super control panel): the second page of the Tools panel, twelve settings
 * the user picks. The page used last comes back, also after a restart.
 */
object MyPanelSettings {
    enum class Page { Tools, Mine }

    const val SLOTS = 12

    /** Not in it: what the capture screen always shows (EV, F, S, ISO, WB, focus, 50 MP, DCG, merge, frames). */
    val DEFAULT: List<MyPanelItem?> = listOf(
        MyPanelItem.Meter, MyPanelItem.Balance, MyPanelItem.Faces, MyPanelItem.Night,
        MyPanelItem.Slowest, MyPanelItem.Gain, MyPanelItem.Sharpen, MyPanelItem.Noise,
        MyPanelItem.LocalTone, MyPanelItem.Peaking, MyPanelItem.Histogram, MyPanelItem.TapFocus
    )

    private var prefs: android.content.SharedPreferences? = null

    var page by androidx.compose.runtime.mutableStateOf(Page.Tools)
        private set
    var slots by androidx.compose.runtime.mutableStateOf(DEFAULT)
        private set

    fun init(context: android.content.Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("x14u_my_panel", android.content.Context.MODE_PRIVATE)
        prefs = p
        page = Page.entries.firstOrNull { it.name == p.getString("page", null) } ?: Page.Tools
        slots = decode(p.getString("slots", null))
    }

    fun select(next: Page) {
        page = next
        prefs?.edit()?.putString("page", next.name)?.apply()
    }

    fun place(slot: Int, item: MyPanelItem?) = store(placed(slots, slot, item))

    fun reset() = store(DEFAULT)

    private fun store(next: List<MyPanelItem?>) {
        slots = next
        prefs?.edit()?.putString("slots", encode(next))?.apply()
    }

    /** [item] at [slot] (null: empty). One already on the panel changes places with what was there. */
    fun placed(slots: List<MyPanelItem?>, slot: Int, item: MyPanelItem?): List<MyPanelItem?> {
        if (slot !in slots.indices) return slots
        val from = if (item == null) -1 else slots.indexOf(item)
        return slots.mapIndexed { i, old ->
            when (i) {
                slot -> item
                from -> slots[slot]
                else -> old
            }
        }
    }

    fun encode(slots: List<MyPanelItem?>): String = slots.joinToString(",") { it?.name.orEmpty() }

    /** An unknown name is an empty place; nothing saved is the default set. */
    fun decode(raw: String?): List<MyPanelItem?> {
        if (raw == null) return DEFAULT
        val seen = mutableSetOf<MyPanelItem>()
        val saved = raw.split(',').map { name -> MyPanelItem.entries.firstOrNull { it.name == name }?.takeIf { seen.add(it) } }
        return List(SLOTS) { saved.getOrNull(it) }
    }
}
