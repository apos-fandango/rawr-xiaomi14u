package com.rawr.camera.ui

/**
 * X14U Rextone look picker (Dec 22): the LOOK tab's row and All's grid. [begin] notes the look in use before a grid
 * session; [preview] shows a look on the picture; [keep] makes the one shown the choice (OK, a tap on the picture, a
 * photo) and [cancel] goes back to the look from [begin], unsaved changes included.
 */
interface LookPickerActions {
    fun choose(id: String) {}
    fun begin() {}
    fun preview(id: String) {}
    fun keep() {}
    fun cancel() {}
    fun pin(id: String, pinned: Boolean) {}
    /** Look [id] dropped at [targetId]'s place (after it with [after]): the shared order. */
    fun move(id: String, targetId: String, after: Boolean) {}

    object None : LookPickerActions
}
