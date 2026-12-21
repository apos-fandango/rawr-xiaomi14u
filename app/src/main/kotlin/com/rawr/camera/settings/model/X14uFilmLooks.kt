package com.rawr.camera.settings.model

/**
 * X14U Rextone step 3 (Dec 21, user): with the look engine on, the film recipes become film looks in Ed's look library,
 * one look each, so one list (the LOOK tab) chooses both. Made once, the first time the library is set up: a saved
 * look never changes by itself, so a recipe edited later does not touch the look made from it (user: saving a look
 * approves it). Recipes hidden from the strip become hidden looks.
 */
const val FILM_LOOK_PREFIX = "film:"

/** The film look made from recipe [recipeId]. */
fun filmLookId(recipeId: String): String = FILM_LOOK_PREFIX + recipeId

/** A recipe as a look: film on with its settings; the rest are the look defaults (Local tone, Dehaze). */
fun FilmPreset.asLook(): LookSettings = LookSettings(filmOn = true, film = look, filmPresetId = id)

/**
 * Adds a film look for every recipe, once ([SettingsValues.filmLooksMade]). When the look in use is a recipe as it
 * was saved, its film look becomes the look in use, so turning the engine on doesn't change the picture.
 */
fun SettingsValues.withFilmLooks(): SettingsValues {
    if (!lookEngineEnabled || filmLooksMade) return this
    val hidden = hiddenFilmPresetIds()
    val have = lookLibrary.looks.map { it.id }.toSet()
    val added = orderedFilmPresets().filter { filmLookId(it.id) !in have }.map { p ->
        SavedLook(filmLookId(p.id), p.name, p.asLook(), enabled = p.id !in hidden)
    }
    var v = copy(lookLibrary = LookLibrary(lookLibrary.looks + added), filmLooksMade = true)
    if (v.activeSavedLook() == null) {
        val current = v.effectiveLook()
        val recipe = current.filmPresetId?.takeIf { current.filmOn }
        val match = recipe?.let { v.lookLibrary.byId(filmLookId(it)) }?.takeIf { it.look.film == current.film }
        if (match != null) v = v.copy(look = match.look, activeLookId = match.id)
    }
    return v
}

/**
 * The capture screen's number for each look: film looks F1, F2… and the others L1, L2…, each kind counted in list
 * order over every look (hidden ones too), so a number doesn't move when another look is hidden.
 */
fun LookLibrary.numbers(): Map<String, String> {
    var tone = 0
    var film = 0
    return looks.associate { it.id to if (it.look.filmOn) "F${++film}" else "L${++tone}" }
}
