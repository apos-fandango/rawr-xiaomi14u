package com.rawr.camera.settings.model

import org.json.JSONObject

/** A look set aside: the library look it is ([id]) and, when it had unsaved changes, those too ([tweak]). */
data class LookAside(val id: String?, val tweak: LookSettings? = null) {
    fun toJson(): JSONObject = JSONObject().apply {
        id?.let { put("id", it) }
        tweak?.let { put("look", it.toJson()) }
    }

    companion object {
        fun fromJson(j: JSONObject): LookAside = LookAside(
            j.optString("id").takeIf { it.isNotBlank() },
            j.optJSONObject("look")?.let(LookSettings::fromJson)
        )
    }
}

/**
 * Dec 27 (user: "does it make sense to have looks apply in astro though?"): Stars and Star trails share a look of their
 * own; every other mode keeps sharing one. Astro measures its sky and sets how bright and how neutral it is, which a
 * daylight look carried over from Photo undid (contrast hides faint stars, film tints the sky, grain covers what the
 * stack cleaned). [on]: the look in use ([SettingsValues.look]) is Astro's and [aside] the other modes'; else the
 * reverse. Kept with the settings, so an app closed in Astro still opens Photo with Photo's look.
 */
data class AstroLook(val on: Boolean = false, val aside: LookAside? = null) {
    fun toJson(): String = JSONObject().put("on", on).apply { aside?.let { put("aside", it.toJson()) } }.toString()

    companion object {
        fun fromJson(text: String?): AstroLook = text?.let {
            runCatching {
                val j = JSONObject(it)
                AstroLook(j.optBoolean("on", false), j.optJSONObject("aside")?.let(LookAside::fromJson))
            }.getOrNull()
        } ?: AstroLook()
    }
}

/** Puts Astro's look in use ([on]) or the other modes' back. Only with Rextone's looks; without them nothing changes. */
fun SettingsValues.withAstroLook(on: Boolean): SettingsValues {
    if (on == astroLook.on || (on && !lookEngineEnabled)) return this
    val leaving = effectiveLook().let { now -> LookAside(activeLookId, now.takeIf { activeSavedLook()?.look != it }) }
    val swapped = copy(astroLook = AstroLook(on, leaving))
    val back = astroLook.aside
    val saved = back?.id?.let { id -> lookLibrary.enabled.firstOrNull { it.id == id } }
    return when {
        back != null && saved != null -> swapped.copy(look = back.tweak ?: saved.look, activeLookId = saved.id)
        // The other modes' look from before the library was set up.
        !on && back?.id == null && back?.tweak != null -> swapped.copy(look = back.tweak, activeLookId = null)
        on -> plainLook()?.let { swapped.selectingLook(it.id) } ?: swapped
        // Hidden or deleted meanwhile: the first look shown, as everywhere.
        else -> swapped.selectingLook(lookLibrary.resolve(null).id)
    }
}

/**
 * What Astro starts on: RAWR NTRL, which its sky level was set with. On the user's Dec 17 stack and trails it gives a
 * darker, bluer sky than AgX RAWR (black corners 9 and 7 of 255 against 18 and 14); its Local tone does nothing there
 * (they span under 5 stops, Medium acts above 7). Hidden: AgX RAWR; both hidden: the look in use stays.
 */
private fun SettingsValues.plainLook(): SavedLook? =
    BuiltInLooks.all.firstOrNull { b -> lookLibrary.enabled.any { it.id == b.id } }
