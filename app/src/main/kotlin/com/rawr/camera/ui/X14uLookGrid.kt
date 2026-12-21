package com.rawr.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.rawr.camera.model.LookQuickItem
import kotlinx.coroutines.launch

/**
 * X14U Rextone look picker, All (Dec 22, user's mockup): every shown look between the picture and the shutter row,
 * so the whole picture previews the look tapped. Header: ✕ (back to the look from before), the look shown ("was …"),
 * OK. TONE and FILM groups, three tiles a row, scrolling up and down; ★ pins a look to the LOOK tab's row; a long press
 * drags a tile to another place in its group (the shared order). OK, a tap on the picture or a photo keeps the look.
 */
@Composable
internal fun X14uLookGrid(
    looks: List<LookQuickItem>,
    activeId: String?,
    beforeId: String?,
    enabled: Boolean,
    onPreview: (String) -> Unit,
    onPin: (String, Boolean) -> Unit,
    onMove: (id: String, targetId: String, after: Boolean) -> Unit,
    onOk: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalCaptureHaptics.current
    val accent = CaptureColors.Accent
    val classic = isClassicStyle()
    val engraved = if (classic) ClassicColors.Engraved else Color.White
    val tileFill = if (classic) Color(0xFF1E1D1C) else Color(0xFF1F1D1A)
    val active = looks.firstOrNull { it.id == activeId }
    val before = looks.firstOrNull { it.id == beforeId }
    // Drag state: the tile lifted, how far it moved, and where it would land.
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var target by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val bounds = remember { mutableStateMapOf<String, Rect>() }
    var viewport by remember { mutableStateOf(Rect.Zero) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val looksNow by rememberUpdatedState(looks)
    val previewNow by rememberUpdatedState(onPreview)
    val moveNow by rememberUpdatedState(onMove)

    Column(modifier.background(Color.Black).testTag("x14u_look_grid")) {
        // Header: ✕, the look shown (and the one before), OK.
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(34.dp).background(tileFill, CircleShape)
                    .captureClickable(shape = CircleShape) { haptics.selection(); onCancel() }
                    .testTag("x14u_look_grid_cancel")
                    .semantics { contentDescription = "Cancel: back to the look before" },
                contentAlignment = Alignment.Center
            ) { Text("✕", fontSize = dpText(15f), color = engraved.copy(alpha = .85f)) }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(active?.let { "${it.number} ${it.name}" } ?: "—", fontFamily = X14uFont, fontSize = dpText(13.5f),
                    color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (before != null && before.id != activeId)
                    Text("was ${before.number} ${before.name}", fontFamily = X14uFont, fontSize = dpText(11f),
                        color = engraved.copy(alpha = .55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(
                Modifier.height(34.dp).background(accent, RoundedCornerShape(17.dp))
                    .captureClickable(shape = RoundedCornerShape(17.dp)) { haptics.selection(); onOk() }
                    .padding(horizontal = 20.dp)
                    .testTag("x14u_look_grid_ok")
                    .semantics { contentDescription = "Keep this look" },
                contentAlignment = Alignment.Center
            ) { Text("OK", fontFamily = X14uFont, fontSize = dpText(13.5f), color = Color(0xFF1A0D0A)) }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f)
                .onGloballyPositioned { viewport = it.boundsInRoot() }
                .verticalScroll(scroll, enabled = dragId == null)
                .padding(horizontal = 8.dp)
        ) {
            listOf(false, true).forEach { filmGroup ->
                val group = looks.filter { it.film == filmGroup }
                if (group.isEmpty()) return@forEach
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 4.dp)) {
                    Text(if (filmGroup) "FILM" else "TONE", fontFamily = X14uFont, fontSize = dpText(11f),
                        color = engraved.copy(alpha = .55f), modifier = Modifier.weight(1f))
                    Text("${group.size} shown", fontFamily = X14uFont, fontSize = dpText(11f), color = engraved.copy(alpha = .4f))
                }
                group.chunked(3).forEach { rowItems ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        rowItems.forEach { item ->
                            val selected = item.id == activeId
                            val wasHere = item.id == beforeId && !selected
                            val lifted = item.id == dragId
                            val marker = target?.takeIf { it.first == item.id && dragId != null }
                            Row(
                                Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .zIndex(if (lifted) 2f else 0f)
                                    .graphicsLayer {
                                        if (lifted) {
                                            translationX = dragOffset.x
                                            translationY = dragOffset.y
                                            scaleX = 1.06f
                                            scaleY = 1.06f
                                        }
                                    }
                                    .onGloballyPositioned { bounds[item.id] = it.boundsInRoot() }
                                    .background(if (selected) Color(0xFF2F2A24) else tileFill, RoundedCornerShape(9.dp))
                                    .then(
                                        if (selected || lifted) Modifier.border(1.dp, accent, RoundedCornerShape(9.dp))
                                        else Modifier
                                    )
                                    .drawBehind {
                                        if (wasHere) drawRoundRect(
                                            engraved.copy(alpha = .45f), cornerRadius = CornerRadius(9.dp.toPx()),
                                            style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)))
                                        )
                                        // Where a dragged tile would land: a bar on that side.
                                        if (marker != null) {
                                            val x = if (marker.second) size.width - 1.5.dp.toPx() else 1.5.dp.toPx()
                                            drawLine(accent, Offset(x, 4.dp.toPx()), Offset(x, size.height - 4.dp.toPx()), 3.dp.toPx())
                                        }
                                    }
                                    .pointerInput(item.id, enabled) {
                                        if (!enabled) return@pointerInput
                                        detectTapGestures { haptics.selection(); previewNow(item.id) }
                                    }
                                    .pointerInput(item.id, enabled) {
                                        if (!enabled) return@pointerInput
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                haptics.selection()
                                                dragId = item.id
                                                dragOffset = Offset.Zero
                                                target = null
                                            },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                dragOffset += amount
                                                val from = bounds[item.id] ?: return@detectDragGesturesAfterLongPress
                                                val at = from.center + dragOffset
                                                // Near the panel's top or bottom: scroll.
                                                val edge = 28.dp.toPx()
                                                if (at.y > viewport.bottom - edge) scope.launch { scroll.scrollBy(12f) }
                                                else if (at.y < viewport.top + edge) scope.launch { scroll.scrollBy(-12f) }
                                                // Only within the tile's own group (tone or film).
                                                val kind = looksNow.firstOrNull { it.id == item.id }?.film
                                                val over = bounds.entries.firstOrNull { (id, r) ->
                                                    id != item.id && r.contains(at) && looksNow.firstOrNull { it.id == id }?.film == kind
                                                }
                                                target = over?.let { (id, r) -> id to (at.x > r.center.x) }
                                            },
                                            onDragEnd = {
                                                val t = target
                                                val id = dragId
                                                dragId = null
                                                dragOffset = Offset.Zero
                                                target = null
                                                if (t != null && id != null) {
                                                    haptics.selection()
                                                    moveNow(id, t.first, t.second)
                                                }
                                            },
                                            onDragCancel = {
                                                dragId = null
                                                dragOffset = Offset.Zero
                                                target = null
                                            }
                                        )
                                    }
                                    .testTag("x14u_look_tile_${item.id}")
                                    .semantics { contentDescription = "${item.number} ${item.name}" }
                                    .padding(start = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(item.number, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = dpText(10.5f),
                                    color = if (selected) accent else engraved.copy(alpha = .55f))
                                Spacer(Modifier.width(5.dp))
                                Text(item.name, fontFamily = X14uFont, fontSize = dpText(11.5f),
                                    color = if (selected) accent else engraved.copy(alpha = .88f),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                // ★ pins to the LOOK tab's row.
                                Box(
                                    Modifier.size(30.dp, 36.dp)
                                        .captureClickable(shape = RoundedCornerShape(9.dp), enabled = enabled) {
                                            haptics.selection()
                                            onPin(item.id, !item.pinned)
                                        }
                                        .testTag("x14u_look_pin_${item.id}")
                                        .semantics { contentDescription = if (item.pinned) "Unpin ${item.name}" else "Pin ${item.name}" },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(if (item.pinned) "★" else "☆", fontSize = dpText(13f),
                                        color = if (item.pinned) accent else engraved.copy(alpha = .35f))
                                }
                            }
                        }
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
