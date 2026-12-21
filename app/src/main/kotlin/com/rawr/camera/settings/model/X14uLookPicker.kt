package com.rawr.camera.settings.model

/**
 * X14U Rextone look picker (Dec 22, user; see "Rawr X14U - rextone plan"): the LOOK tab's short row (pinned looks,
 * the look in use, recent looks) and All's grid, grouped as tone and film looks; Settings groups the list further
 * and sorts it once by name or film stock. One shared order: the library's.
 */

/** How many looks the LOOK tab's row holds (All comes after them). */
const val LOOK_ROW_SIZE = 4

/** Recent looks kept (most recent first). */
const val LOOK_RECENTS_KEPT = 8

/** The Settings list's groups, in list order. */
enum class LookGroup(val label: String) {
    Tone("Tone looks"),
    Yours("Your film looks"),
    BuiltIn("Built-in recipes"),
    PlainStock("Plain stocks")
}

/** A film look made from a built-in recipe, a plain stock (upstream #227), or the user's own; tone looks apart. */
fun SavedLook.group(): LookGroup {
    if (!look.filmOn) return LookGroup.Tone
    val recipe = id.takeIf { it.startsWith(FILM_LOOK_PREFIX) }?.removePrefix(FILM_LOOK_PREFIX) ?: return LookGroup.Yours
    return when {
        recipe.startsWith("stock_") -> LookGroup.PlainStock
        FilmFactoryPresets.all.any { it.id == recipe } -> LookGroup.BuiltIn
        else -> LookGroup.Yours
    }
}

private fun String.ids(): List<String> = split(',').map { it.trim() }.filter { it.isNotEmpty() }

fun SettingsValues.pinnedLookIds(): List<String> = lookPins.ids()
fun SettingsValues.recentLookIds(): List<String> = lookRecents.ids()

/** Look [id] pinned to the LOOK tab's row, or not. */
fun SettingsValues.withLookPinned(id: String, pinned: Boolean): SettingsValues {
    val now = pinnedLookIds()
    val next = if (pinned) (now - id) + id else now - id
    return copy(lookPins = next.joinToString(","))
}

/** Look [id] as the most recent one (a look chosen from the row or kept from the grid). */
fun SettingsValues.withLookRecent(id: String): SettingsValues =
    copy(lookRecents = (listOf(id) + recentLookIds().filter { it != id }).take(LOOK_RECENTS_KEPT).joinToString(","))

/**
 * The LOOK tab's row: pinned looks (list order), the look in use, then recent ones, shown looks only, [LOOK_ROW_SIZE]
 * at most. The look in use is always in it (it takes the last place when pins fill the row).
 */
fun SettingsValues.lookRow(): List<String> {
    val shown = lookLibrary.enabled.map { it.id }
    val active = lookLibrary.resolve(activeLookId).id
    val pins = pinnedLookIds().toSet()
    val ordered = (shown.filter { it in pins } + active + recentLookIds().filter { it in shown }).distinct()
    val row = ordered.take(LOOK_ROW_SIZE)
    return if (active in row) row else row.dropLast(1) + active
}

/** Whole-list sorts for Settings: a one-time rearrangement of the shared order (drags move on from it). */
enum class LookSort(val label: String) { Name("Name"), FilmStock("Film stock") }

/**
 * The library sorted once: tone looks first, then film looks, each by name, or (film stock) by stock then name.
 * Hidden looks keep their show / hide state.
 */
fun LookLibrary.sorted(by: LookSort): LookLibrary {
    val byName = compareBy<SavedLook> { it.name.lowercase() }
    val tone = looks.filter { !it.look.filmOn }.sortedWith(byName)
    val film = looks.filter { it.look.filmOn }.sortedWith(
        if (by == LookSort.FilmStock) compareBy<SavedLook> { FilmStocks.films.getOrElse(it.look.film.film) { "" }.lowercase() }
            .then(byName) else byName
    )
    return copy(looks = tone + film)
}

/** Moves look [id] to [targetId]'s place (after it with [after]), as a drag in the grid drops it. */
fun LookLibrary.moveTo(id: String, targetId: String, after: Boolean): LookLibrary {
    if (id == targetId) return this
    val moving = byId(id) ?: return this
    val rest = looks.filter { it.id != id }
    val at = rest.indexOfFirst { it.id == targetId }.takeIf { it >= 0 } ?: return this
    val list = rest.toMutableList()
    list.add(if (after) at + 1 else at, moving)
    return copy(looks = list)
}
