package com.eddyizm.tempus.lite

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/**
 * Drift Lite: long-press a row and drag it to a new place (playlists, songs in a playlist).
 * [canMove] says which LazyColumn keys take part; [onMove] swaps two of them in the data (called while dragging).
 */
class ReorderState internal constructor(
    private val list: LazyListState,
    private val haptic: HapticFeedback,
    private val canMove: (Any) -> Boolean,
    private val onMove: (from: Any, to: Any) -> Unit,
    private val onDone: () -> Unit,
) {
    var dragging by mutableStateOf<Any?>(null); private set
    var offset by mutableFloatStateOf(0f); private set

    /** A move not on screen yet: the row's new index and, when the first row is involved, the scroll position to keep. */
    private class Move(val index: Int, val first: Int, val scroll: Int, val keepFirst: Boolean)
    private var pending: Move? = null

    /** True while the last move waits to be laid out: positions read now would be the old ones. */
    private fun settling(): Boolean {
        val m = pending ?: return false
        if (list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == dragging }?.index != m.index) return true
        pending = null
        return false
    }

    internal fun start(key: Any) { dragging = key; offset = 0f; pending = null; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }

    internal fun drag(dy: Float) {
        val key = dragging ?: return
        offset += dy
        if (settling()) return
        val items = list.layoutInfo.visibleItemsInfo
        val cur = items.firstOrNull { it.key == key } ?: return
        val center = cur.offset + offset + cur.size / 2f
        val target = items.firstOrNull { it.key != key && canMove(it.key) && center >= it.offset && center <= it.offset + it.size } ?: return
        // the list keeps its first row in place: when that one moves, it would scroll along with it
        val first = list.firstVisibleItemIndex
        val move = Move(target.index, first, list.firstVisibleItemScrollOffset, cur.index == first || target.index == first)
        pending = move
        keepFirst(move)
        onMove(key, target.key)
        // the row moved in the list: keep it under the finger
        offset += cur.offset - target.offset
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    private fun keepFirst(m: Move) { if (m.keepFirst) list.requestScrollToItem(m.first, m.scroll) }

    /** One frame of scrolling while the dragged row is held near the top or the bottom of the list. */
    internal fun scrollAtEdges(edge: Float, maxStep: Float) {
        val key = dragging ?: return
        if (settling()) {
            // a touch may have measured the list with the old order, using up the request: ask again, the new order comes with this frame
            pending?.let { keepFirst(it) }
            return
        }
        val info = list.layoutInfo
        val cur = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val top = cur.offset + offset
        val step = edgeStep(top, top + cur.size, info.viewportStartOffset.toFloat(), (info.viewportEndOffset - info.afterContentPadding).toFloat(), edge, maxStep)
        if (step == 0f) return
        val moved = list.dispatchRawDelta(step)
        if (moved != 0f && dragging == key) { offset += moved; drag(0f) }
    }

    /** [key]: the row that ended its gesture. Rows scrolled off the screen report a cancelled one too: not the end of this drag. */
    internal fun end(key: Any) {
        if (dragging != key) return
        onDone()
        dragging = null; offset = 0f; pending = null
    }
}

@Composable
fun rememberReorderState(list: LazyListState, canMove: (Any) -> Boolean, onMove: (Any, Any) -> Unit, onDone: () -> Unit = {}): ReorderState {
    val haptic = LocalHapticFeedback.current
    val state = remember(list) { ReorderState(list, haptic, canMove, onMove, onDone) }
    val density = LocalDensity.current
    LaunchedEffect(state, state.dragging) {
        val edge = with(density) { 72.dp.toPx() }
        val step = with(density) { 9.dp.toPx() }
        // inside the frame callback: the new order must be composed before the list is measured again, or it follows the wrong row
        while (state.dragging != null) { withFrameNanos { state.scrollAtEdges(edge, step) } }
    }
    return state
}

/** Scroll of one frame for a row between [top] and [bottom]: faster the closer it is to an edge of the list, 0 in the middle. */
internal fun edgeStep(top: Float, bottom: Float, start: Float, end: Float, edge: Float, maxStep: Float): Float = when {
    top < start + edge -> -maxStep * ((start + edge - top) / edge).coerceAtMost(1f)
    bottom > end - edge -> maxStep * ((bottom - end + edge) / edge).coerceAtMost(1f)
    else -> 0f
}

/** Makes a row draggable after a long press; the dragged row floats above the others. */
fun Modifier.reorderable(state: ReorderState, key: Any): Modifier = this
    .then(if (state.dragging == key) Modifier.zIndex(1f).graphicsLayer { translationY = state.offset; scaleX = 1.02f; scaleY = 1.02f }
        .shadow(10.dp) else Modifier)
    .pointerInput(key) {
        detectDragGesturesAfterLongPress(
            onDragStart = { state.start(key) },
            onDrag = { change, amount -> change.consume(); if (state.dragging == key) state.drag(amount.y) },
            onDragEnd = { state.end(key) },
            onDragCancel = { state.end(key) },
        )
    }
