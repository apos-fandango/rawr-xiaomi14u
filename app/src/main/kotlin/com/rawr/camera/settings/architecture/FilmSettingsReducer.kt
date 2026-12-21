package com.rawr.camera.settings.architecture

import com.rawr.camera.settings.model.*

/** Edits owned by the film settings feature. */
internal fun reduceFilmSettings(
    state: SettingsUiState, action: SettingsApplicationAction
): SettingsUiState = when (action) {
    is SetFilmSimEnabled -> {
        state.withValues(state.values.withFilmOn(action.enabled))
    }

    is SetFilmSimNumericValue -> state.withValues(state.values.withFilmNumeric(action))

    is SetFilmSimDiscreteValue -> state.withValues(state.values.withFilmDiscrete(action))

    is SetFilmSimFlag -> state.withValues(state.values.withFilmFlag(action))

    is SelectFilmPreset -> state.withValues(state.values.withFilmPreset(action.id))

    is SaveFilmPreset, is ImportFilmPreset -> {
        val name = if (action is SaveFilmPreset) action.name else (action as ImportFilmPreset).name
        val look = if (action is ImportFilmPreset) action.look else state.values.filmValues()
        // Upstream #230: film edits go through withFilmEdit (the look's film while the look engine is on).
        val next = state.values.withFilmEdit { v -> v.withFilmPresetSaved(
            name, newPresetId(state.values.filmPresets.map { it.id }), look, select = action is SaveFilmPreset
        ) }
        if (next == state.values) state else state.withValues(next)
    }

    is RenameFilmPreset -> state.values.withFilmPresetRenamed(action.id, action.name)
        .let { if (it === state.values) state else state.withValues(it) }

    is DeleteFilmPreset -> state.withValues(state.values.withFilmEdit { it.withFilmPresetDeleted(action.id) })

    is RevertFilmPreset -> state.values.withFilmEdit { it.withFilmPresetReverted() }
        .let { if (it == state.values) state else state.withValues(it) }

    is UpdateFilmPreset -> state.values.withFilmEdit { it.withFilmPresetUpdated(action.id) }
        .let { if (it == state.values) state else state.withValues(it) }

    is MoveFilmPreset -> state.values.withFilmEdit { it.withFilmPresetMoved(action.from, action.to) }
        .let { if (it == state.values) state else state.withValues(it) }
    else -> error("Unsupported film settings action: $action")
}

/** Unique among [taken]: imports can land within the same millisecond. */
internal fun newPresetId(taken: List<String>): String {
    var stamp = System.currentTimeMillis()
    while ("user-" + stamp.toString(36) in taken) stamp++
    return "user-" + stamp.toString(36)
}

/** Saved AgX looks retain their selected identity while their working controls are edited. */
internal fun reduceAgxLooks(state: SettingsUiState, action: SettingsApplicationAction): SettingsUiState {
    val v = state.values
    fun rename(name: String) = name.trim().take(48)
    return when (action) {
        is SaveAgxLook -> {
            val name = rename(action.name)
            if (name.isEmpty() || !v.isAgxActive()) state
            else {
                val look = AgxLook(newPresetId(v.agxLooks.map { it.id }), name, v.regularAgxPreset(), v.activeAgxValues())
                state.withValues(v.copy(agxLooks = v.agxLooks + look).withSavedAgxApplied(look))
            }
        }
        is ImportAgxLook -> {
            val name = rename(action.name)
            if (name.isEmpty()) state
            else state.withValues(v.copy(agxLooks = v.agxLooks + AgxLook(newPresetId(v.agxLooks.map { it.id }), name,
                action.base, AgxCatalog.sanitized(action.values, action.base.defaults))))
        }
        is ApplyAgxLook -> {
            state.withValues(v.withRenderProfile(com.rawr.camera.model.RenderProfileSelection.SavedAgx(action.id)))
        }
        is RenameAgxLook -> {
            val name = rename(action.name)
            if (name.isEmpty()) state
            else state.withValues(v.copy(agxLooks = v.agxLooks.map { if (it.id == action.id) it.copy(name = name) else it }))
        }
        is DeleteAgxLook -> state.withValues(v.copy(agxLooks = v.agxLooks.filterNot { it.id == action.id },
            agxDrafts = v.agxDrafts - action.id,
            selectedAgxLookId = v.selectedAgxLookId?.takeUnless { it == action.id },
            videoAgxLookId = v.videoAgxLookId?.takeUnless { it == action.id }))
        is UpdateAgxLook -> if (!v.isAgxActive()) state else {
            val updated = AgxLook(action.id, v.agxLooks.firstOrNull { it.id == action.id }?.name ?: return state,
                v.regularAgxPreset(), v.activeAgxValues())
            state.withValues(v.copy(agxLooks = v.agxLooks.map { if (it.id == action.id) updated else it })
                .withSavedAgxApplied(updated))
        }
        else -> error("Unsupported AgX look action: $action")
    }
}
