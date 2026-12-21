package com.rawr.camera.settings.model

/**
 * X14U Rextone looks list (Dec 22, user; see "Rawr X14U - rextone plan"): Settings groups the looks and sorts them once
 * by name or film stock; the look strip on the capture screen shows them in the same, shared order.
 */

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
