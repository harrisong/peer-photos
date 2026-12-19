package app.peerphotos

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable internal fun DaySelectionButton(date: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(if (selected) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
            if (selected) "Toggle selection for $date" else "Select day: $date")
    }
}

@Composable internal fun <T : Any> Modifier.dragSelect(grid: LazyGridState, keys: List<T>, selected: Set<T>, update: (Set<T>) -> Unit): Modifier {
    val currentSelection by rememberUpdatedState(selected)
    val onSelect by rememberUpdatedState(update)
    return pointerInput(grid, keys) {
        val indices = keys.withIndex().associate { it.value as Any to it.index }
        fun indexAt(point: Offset): Int? {
            val item = grid.layoutInfo.visibleItemsInfo.firstOrNull {
                point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
                    point.y >= it.offset.y && point.y < it.offset.y + it.size.height
            } ?: return null
            return indices[item.key]
        }
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val start = indexAt(down.position) ?: return@awaitEachGesture
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                var position = held.position
                val before = currentSelection
                val removing = keys[start] in before
                var last = -1
                fun extend(index: Int) {
                    if (index == last) return
                    last = index
                    val range = keys.subList(minOf(start, index), maxOf(start, index) + 1).toSet()
                    onSelect(if (removing) before - range else before + range)
                }
                extend(start)
                val edge = 40.dp.toPx()
                val scroll = launch {
                    var previous = withFrameMillis { it }
                    while (true) {
                        val now = withFrameMillis { it }
                        val edgeSpeed = when {
                            position.y < edge -> (position.y - edge) / edge
                            position.y > size.height - edge -> (position.y - size.height + edge) / edge
                            else -> 0f
                        }
                        if (edgeSpeed != 0f) {
                            grid.scrollBy(edgeSpeed.coerceIn(-1f, 1f) * 0.6.dp.toPx() * (now - previous).coerceAtMost(32))
                            indexAt(position.copy(y = position.y.coerceIn(0f, (size.height - 1).coerceAtLeast(0).toFloat())))?.let(::extend)
                        }
                        previous = now
                    }
                }
                try {
                    do {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == held.id } ?: break
                        change.consume()
                        position = change.position
                        indexAt(position)?.let(::extend)
                    } while (change.pressed)
                } finally { scroll.cancel() }
            }
        }
    }
}
