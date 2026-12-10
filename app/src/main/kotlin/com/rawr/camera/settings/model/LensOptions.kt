package com.rawr.camera.settings.model

/**
 * Lens options (X14U build): rows of choices on one lens, e.g. Aperture (f/1.63, f/2.8, f/4) and Mode (Normal,
 * DCG, ISZ, 50 MP). The capture screen shows one lens; long press (or the options button) picks a choice per row.
 *
 * Each choice carries only what differs from the lens: vendor keys to add, and an optional [LensOptionChoice.patch],
 * a JSON merge patch (RFC 7386) over the lens's schema-2 profile JSON, for anything else (streams, session, camera).
 * The camera receives the lens with every selected choice applied in row order; later rows win. Changing a choice
 * restarts the camera with the new lens (the native camera restarts whenever the lens it runs changes).
 */
data class LensOption(
    val name: String,
    val choices: List<LensOptionChoice>,
    val selected: Int = 0,
    /** Shown as an on/off chip named [name]: exactly two choices, the first is off. */
    val toggle: Boolean = false
) {
    val selectedChoice: LensOptionChoice? get() = choices.getOrNull(selected) ?: choices.firstOrNull()
}

data class LensOptionChoice(
    val label: String,
    /** Added to the lens's keys; a lens key with the same tag and scope is replaced. */
    val vendorKeys: List<VendorKey> = emptyList(),
    /** JSON merge patch over the lens profile (objects merge, values replace, null removes); null for none. */
    val patch: String? = null,
    /**
     * Other rows this choice forces, by row name to choice label (e.g. 50MP locks "Aperture" to "f/2": the
     * full-size mode ignores aperture). A locked row's own selection is kept for when the lock goes away.
     */
    val locks: Map<String, String> = emptyMap(),
    /**
     * Runs the lens as another lens of the list while chosen (photo mode), e.g. 1x "50 mp · On" runs as the hidden
     * lens "50MP" holding the 50 MP setup and its own overrides. That lens is hidden from the lens row. Null: none.
     */
    val runAs: String? = null
)

/** Most rows / choices per row the capture-screen panel lays out. */
const val LENS_OPTION_MAX_ROWS = 4
const val LENS_OPTION_MAX_CHOICES = 12  // X14U (Dec 2): 10 for the 1x aperture test row

/**
 * Selects [choice] in [row]. If another row's choice locks [row] (DCG on locks 50 mp off), that row goes back to
 * its first choice first, so one tap switches over (tapping 50 mp while DCG is on turns DCG off and 50 mp on).
 */
fun LensProfile.selectOption(row: Int, choice: Int): LensProfile {
    if (row !in options.indices || choice !in options[row].choices.indices) return this
    val lockers = options.lockersOf(row, options.map { it.selected })
    return copy(options = options.mapIndexed { i, o ->
        when (i) {
            row -> o.copy(selected = choice)
            in lockers -> o.copy(selected = 0)
            else -> o
        }
    })
}

/**
 * X14U: the lenses with every row that has a run-as choice ("50 mp") back on its first choice (off), for Pano and
 * Burst, which shoot 12 MP frames: the 50 mp pick in Photo then doesn't lock their aperture (or DCG) there.
 */
fun List<LensProfile>.withRunAsRowsOff(): List<LensProfile> = map { lens ->
    if (lens.options.none { row -> row.choices.any { it.runAs != null } }) lens
    else lens.copy(options = lens.options.map { row -> if (row.choices.any { it.runAs != null }) row.copy(selected = 0) else row })
}

/**
 * X14U (Dec 2): the camera-0 stops of the aperture test row (com.xiaomi.lens.aperture values). Wide open is 1.63
 * (Dec 10): the camera's own list (com.xiaomi.lens.info.availableApertures) starts there; 1.67, used before, left the
 * blades slightly closed on HyperOS 4 (user saw them).
 */
val APERTURE_TEST_STOPS = listOf(1.63, 1.8, 2.0, 2.2, 2.5, 2.8, 3.2, 3.5, 4.0)

/** X14U (Dec 10): the wide-open value sent before (not on the camera's list). */
private const val OLD_WIDE_OPEN = 1.67
private const val WIDE_OPEN = 1.63

private const val APERTURE_TAG = "com.xiaomi.lens.aperture"

private fun LensOptionChoice.apertureKeyValue(): Double? =
    vendorKeys.firstOrNull { it.enabled && it.tag == APERTURE_TAG && it.scope == VendorKeyScope.Request }?.values?.firstOrNull()

/**
 * X14U (Dec 2, test): the aperture row with every [APERTURE_TEST_STOPS] stop on the aperture-key route (camera 0),
 * built from an existing keyed choice (its patch and keys, the aperture value replaced). These change live, without a
 * camera restart. f/2 on its own camera (no aperture key) stays as "f/2" for comparison; camera 0's is "f/2.0". Choices
 * that already send a stop are kept as they are; the selected stop is kept by label. Unchanged without a keyed choice.
 */
fun LensProfile.withApertureTestStops(): LensProfile {
    val row = options.indexOfFirst { o -> !o.toggle && o.choices.isNotEmpty() && o.choices.all { it.label.trim().startsWith("f/") } }
    if (row < 0) return this
    val option = options[row]
    val template = option.choices.firstOrNull { it.apertureKeyValue() != null } ?: return this
    fun label(v: Double) = when {
        v == 2.0 -> "f/2.0"
        v == kotlin.math.floor(v) -> "f/${v.toInt()}"
        else -> "f/" + ("%.2f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.'))
    }
    val keyed = APERTURE_TEST_STOPS.map { v ->
        option.choices.firstOrNull { c -> c.apertureKeyValue()?.let { kotlin.math.abs(it - v) < 0.005 } == true }
            ?: template.copy(
                label = label(v),
                vendorKeys = template.vendorKeys.map { k -> if (k.tag == APERTURE_TAG && k.scope == VendorKeyScope.Request) k.copy(values = listOf(v)) else k }
            )
    }
    val plain = option.choices.filter { it.apertureKeyValue() == null }
    // Order by f-number; the plain f/2 sits just before camera 0's f/2.0.
    val ordered = (keyed.map { (it.apertureKeyValue() ?: 0.0) to it } + plain.map { 1.999 to it }).sortedBy { it.first }.map { it.second }
    if (ordered.map { it.label } == option.choices.map { it.label }) return this
    val selectedLabel = option.choices.getOrNull(option.selected)?.label
    val selected = ordered.indexOfFirst { it.label == selectedLabel }.coerceAtLeast(0)
    return copy(options = options.mapIndexed { i, o -> if (i == row) o.copy(choices = ordered, selected = selected) else o })
}

/**
 * X14U (Dec 10): every choice that sends the old wide-open 1.67 sends 1.63 instead, and an "f/1.67" label reads
 * "f/1.63". In place, so the selected index and the per-mode aperture memory (stored by index) stay. Unchanged without
 * one (the same object back, so the caller can skip saving).
 */
fun LensProfile.withWideOpenF163(): LensProfile {
    var changed = false
    val next = options.map { option ->
        option.copy(choices = option.choices.map { c ->
            if (c.apertureKeyValue()?.let { kotlin.math.abs(it - OLD_WIDE_OPEN) < 0.005 } != true) c
            else {
                changed = true
                c.copy(
                    label = if (c.label.trim() == "f/1.67") "f/1.63" else c.label,
                    vendorKeys = c.vendorKeys.map { k ->
                        if (k.tag == APERTURE_TAG && k.scope == VendorKeyScope.Request) k.copy(values = listOf(WIDE_OPEN)) else k
                    }
                )
            }
        })
    }
    return if (changed) copy(options = next) else this
}

/**
 * X14U (Dec 2): true when [row] is the aperture row and both its current pick and [to] send the aperture key on the
 * same route, so the change is live (no new session) and may happen while recording.
 */
fun LensProfile.isLiveApertureChange(row: Int, to: Int): Boolean {
    val option = options.getOrNull(row) ?: return false
    val from = option.choices.getOrNull(option.selected) ?: return false
    val target = option.choices.getOrNull(to) ?: return false
    if (from.apertureKeyValue() == null || target.apertureKeyValue() == null) return false
    return from.patch == target.patch
}

/**
 * X14U (Dec 2): f/2 on the aperture-key route (camera 0, "f/2.0") replaces camera 2's "f/2" as the pick (it matches in
 * raw: user test, -0.01 EV). Camera 2's f/2 stays as a choice (CAM 2, and 50 MP's lock). Unchanged without both.
 */
fun LensProfile.withKeyedF2Picked(): LensProfile {
    val row = options.indexOfFirst { o -> !o.toggle && o.choices.isNotEmpty() && o.choices.all { it.label.trim().startsWith("f/") } }
    if (row < 0) return this
    val option = options[row]
    val plain = option.choices.indexOfFirst { it.label.trim() == "f/2" && it.apertureKeyValue() == null }
    val keyed = option.choices.indexOfFirst { it.label.trim() == "f/2.0" }
    if (plain < 0 || keyed < 0 || option.selected != plain) return this
    return copy(options = options.mapIndexed { i, o -> if (i == row) o.copy(selected = keyed) else o })
}

/** Rows whose chosen choice locks [row], for [picks]. */
fun List<LensOption>.lockersOf(row: Int, picks: List<Int>): Set<Int> {
    if (row !in indices) return emptySet()
    return indices.filter { other ->
        other != row && (getOrNull(other)?.choices?.getOrNull(picks.getOrElse(other) { 0 })?.locks.orEmpty())
            .keys.any { it.trim().equals(this[row].name.trim(), ignoreCase = true) }
    }.toSet()
}

/**
 * Rows forced by a chosen choice in another row, as row index to choice index, for [picks] (one choice index per
 * row). Locks from a locked row's own choice don't count; the first lock on a row wins.
 */
fun List<LensOption>.lockedRows(picks: List<Int>): Map<Int, Int> {
    val locked = linkedMapOf<Int, Int>()
    forEachIndexed { row, option ->
        if (row in locked) return@forEachIndexed
        val choice = option.choices.getOrNull(picks.getOrElse(row) { 0 }) ?: option.choices.firstOrNull() ?: return@forEachIndexed
        choice.locks.forEach { (rowName, label) ->
            val target = indexOfFirst { it.name.trim().equals(rowName.trim(), ignoreCase = true) }
            if (target < 0 || target == row || target in locked) return@forEach
            val index = this[target].choices.indexOfFirst { it.label.trim().equals(label.trim(), ignoreCase = true) }
            if (index >= 0) locked[target] = index
        }
    }
    return locked
}

/** The choice each row runs with: its selection, or the choice another row locks it to. */
fun List<LensOption>.effectivePicks(picks: List<Int> = map { it.selected }): List<Int> {
    val locked = lockedRows(picks)
    return indices.map { row -> locked[row] ?: picks.getOrElse(row) { 0 } }
}

/** Running choice labels in row order ("f/2.8 · DCG"); empty without options. */
fun LensProfile.optionSummary(): String =
    options.effectivePicks().mapIndexedNotNull { row, pick -> options[row].choices.getOrNull(pick)?.label }.joinToString(" · ")

/** Structural problems with a lens's options; the merged lens is checked separately (LensOptionResolver). */
fun validateLensOptions(options: List<LensOption>): List<String> = buildList {
    if (options.size > LENS_OPTION_MAX_ROWS) add("At most $LENS_OPTION_MAX_ROWS option rows")
    val names = mutableSetOf<String>()
    options.forEachIndexed { index, option ->
        val name = option.name.trim()
        val label = name.ifEmpty { "Option ${index + 1}" }
        if (name.isEmpty()) add("$label: name is required")
        else if (!names.add(name.lowercase())) add("Two option rows are named $name")
        if (option.choices.isEmpty()) add("$label: add at least one choice")
        if (option.choices.size > LENS_OPTION_MAX_CHOICES) add("$label: at most $LENS_OPTION_MAX_CHOICES choices")
        if (option.choices.isNotEmpty() && option.selected !in option.choices.indices) add("$label: selected choice is out of range")
        if (option.toggle && option.choices.size != 2) add("$label: an on/off option needs exactly two choices (off, on)")
        val choiceNames = mutableSetOf<String>()
        option.choices.forEach { choice ->
            val choiceLabel = choice.label.trim()
            if (choiceLabel.isEmpty()) add("$label: every choice needs a label")
            else if (!choiceNames.add(choiceLabel.lowercase())) add("$label: two choices are labelled $choiceLabel")
            choice.vendorKeys.forEach { key -> validateVendorKey(key)?.let { add("$label · $choiceLabel: $it") } }
            choice.locks.forEach { (rowName, lockedLabel) ->
                val target = options.firstOrNull { it.name.trim().equals(rowName.trim(), ignoreCase = true) }
                when {
                    target == null -> add("$label · $choiceLabel: no option row named $rowName to lock")
                    target === option -> add("$label · $choiceLabel: a choice can't lock its own row")
                    target.choices.none { it.label.trim().equals(lockedLabel.trim(), ignoreCase = true) } ->
                        add("$label · $choiceLabel: ${target.name} has no choice $lockedLabel")
                }
            }
        }
    }
}
