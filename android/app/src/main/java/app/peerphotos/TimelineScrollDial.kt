package app.peerphotos

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class TimelineStop(val index: Int, val label: String, val unit: String)

internal fun <T> timelineStops(days: Collection<List<T>>, takenAt: (T) -> Long): List<TimelineStop> {
    if (days.isEmpty()) return emptyList()
    val zone = ZoneId.systemDefault()
    fun date(item: T) = Instant.ofEpochMilli(takenAt(item)).atZone(zone)
    // Compute span from the earliest and latest photos across ALL groups,
    // rather than relying on first/last group order which may be inconsistent.
    val allDates = mutableListOf<Instant>()
    for (items in days) {
        for (item in items) {
            allDates.add(date(item))
        }
    }
    val minDate = allDates.minBy { it.toLocalDate().toEpochDay() }?.toLocalDate() ?: return emptyList()
    val maxDate = allDates.maxBy { it.toLocalDate().toEpochDay() }?.toLocalDate() ?: return emptyList()
    val span = maxDate.toEpochDay() - minDate.toEpochDay()
    val unit = when { days.size == 1 -> "photo"; span <= 31 -> "day"; else -> "month" }
    val pattern = when (unit) { "photo" -> "HH:mm"; "day" -> "MMM d, yyyy"; else -> "MMMM yyyy" }
    val format = DateTimeFormatter.ofPattern(pattern, Locale.getDefault())
    return buildList {
        var index = 0
        for (items in days) {
            if (unit == "photo") {
                items.forEachIndexed { offset, item -> add(TimelineStop(index + 1 + offset, "${format.format(date(item))} · ${offset + 1}/${items.size}", unit)) }
            } else {
                val label = format.format(date(items.first()))
                if (lastOrNull()?.label != label) add(TimelineStop(index, label, unit))
            }
            index += 1 + items.size // Each day begins with a full-width grid header.
        }
    }
}

@Composable internal fun TimelineScrollDial(grid: LazyGridState, stops: List<TimelineStop>, modifier: Modifier = Modifier) {
    if (stops.size < 2) return
    var visible by remember { mutableStateOf(false) }
    var preview by remember(stops) { mutableStateOf<Int?>(null) }
    val dragging = preview != null
    LaunchedEffect(grid.isScrollInProgress, dragging) {
        if (grid.isScrollInProgress || dragging) visible = true
        else { delay(1200); visible = false }
    }
    if (!visible) return
    val scope = rememberCoroutineScope()
    val current = stops.binarySearchBy(grid.firstVisibleItemIndex) { it.index }.let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
    val index = preview ?: current
    val label = stops[index].label
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (dragging) Surface(shape = MaterialTheme.shapes.small, tonalElevation = 4.dp) {
            Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
        BoxWithConstraints(Modifier.width(48.dp).height(164.dp).semantics {
            contentDescription = "Scroll photos by ${stops[index].unit}"
            stateDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..stops.lastIndex.toFloat(), stops.size - 2)
            setProgress { value -> scope.launch { grid.scrollToItem(stops[value.roundToInt().coerceIn(stops.indices)].index) }; true }
        }.pointerInput(stops, grid) {
            fun stopAt(y: Float) = ((y / size.height).coerceIn(0f, 1f) * stops.lastIndex).roundToInt()
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume(); preview = stopAt(down.position.y)
                scope.launch { grid.stopScroll() }
                try {
                    while (true) {
                        val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (point.isConsumed) break
                        point.consume(); preview = stopAt(point.position.y)
                        if (!point.pressed) {
                            val target = stops[stopAt(point.position.y)].index
                            scope.launch { grid.scrollToItem(target) }; break
                        }
                    }
                } finally { preview = null }
            }
        }) {
            Box(Modifier.align(Alignment.Center).width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant, CircleShape))
            Box(Modifier.align(Alignment.TopCenter).offset(y = (maxHeight - 18.dp) * (index.toFloat() / stops.lastIndex))
                .size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        }
    }
}
