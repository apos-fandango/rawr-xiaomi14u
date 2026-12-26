package com.rawr.camera.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/** The least of the body left on each side of the picture (Classic and Bronze: the metal strip). */
private val PICTURE_SIDE = 7.dp

/**
 * Dec 26 (user): the largest whole 4:3 picture between the top bar ([ceiling]) and the readouts ([foot]) on a screen
 * [screen] wide, standing on the foot; never narrower than [least]. Returns its top and its size.
 */
internal fun x14uPhotoFrame(screen: Dp, ceiling: Dp, foot: Dp, least: Dp): Pair<Dp, DpSize> {
    val width = maxOf(minOf(screen - PICTURE_SIDE * 2, (foot - ceiling) * .75f), least)
    val height = width * 4f / 3f
    return (foot - height) to DpSize(width, height)
}
