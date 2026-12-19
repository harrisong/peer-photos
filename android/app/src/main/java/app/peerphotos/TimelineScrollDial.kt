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
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class TimelineMonth(val month: YearMonth, val index: Int)

internal fun <T> timelineMonths(days: Collection<List<T>>, takenAt: (T) -> Long): List<TimelineMonth> {
    val zone = ZoneId.systemDefault()
    return buildList {
        var index = 0
        for (items in days) {
            val month = YearMonth.from(Instant.ofEpochMilli(takenAt(items.first())).atZone(zone))
            if (lastOrNull()?.month != month) add(TimelineMonth(month, index))
            index += 1 + items.size // Each day begins with a full-width grid header.
        }
    }
}

@Composable internal fun TimelineScrollDial(grid: LazyGridState, months: List<TimelineMonth>, modifier: Modifier = Modifier) {
    if (months.size < 2) return
    var visible by remember { mutableStateOf(false) }
    var preview by remember(months) { mutableStateOf<Int?>(null) }
    val dragging = preview != null
    LaunchedEffect(grid.isScrollInProgress, dragging) {
        if (grid.isScrollInProgress || dragging) visible = true
        else { delay(1200); visible = false }
    }
    if (!visible) return
    val scope = rememberCoroutineScope()
    val current = months.binarySearchBy(grid.firstVisibleItemIndex) { it.index }.let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
    val index = preview ?: current
    val label = months[index].month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (dragging) Surface(shape = MaterialTheme.shapes.small, tonalElevation = 4.dp) {
            Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
        BoxWithConstraints(Modifier.width(48.dp).height(164.dp).semantics {
            contentDescription = "Scroll photos by month"
            stateDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..months.lastIndex.toFloat(), months.size - 2)
            setProgress { value -> scope.launch { grid.scrollToItem(months[value.roundToInt().coerceIn(months.indices)].index) }; true }
        }.pointerInput(months, grid) {
            fun monthAt(y: Float) = ((y / size.height).coerceIn(0f, 1f) * months.lastIndex).roundToInt()
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume(); preview = monthAt(down.position.y)
                scope.launch { grid.stopScroll() }
                try {
                    while (true) {
                        val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (point.isConsumed) break
                        point.consume(); preview = monthAt(point.position.y)
                        if (!point.pressed) {
                            val target = months[monthAt(point.position.y)].index
                            scope.launch { grid.scrollToItem(target) }; break
                        }
                    }
                } finally { preview = null }
            }
        }) {
            Box(Modifier.align(Alignment.Center).width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant, CircleShape))
            Box(Modifier.align(Alignment.TopCenter).offset(y = (maxHeight - 18.dp) * (index.toFloat() / months.lastIndex))
                .size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        }
    }
}
