package app.peerphotos

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineStopsTest {
    @Test fun monthGranularityUsesTheFullRangeOfDayGroups() {
        val march = LocalDate.of(2026, 3, 2).atStartOfDay(ZoneId.systemDefault())
        val days = listOf(march, march.minusDays(32), march.minusDays(2))
            .map { listOf(it.toInstant().toEpochMilli()) }

        val stops = timelineStops(days) { it }

        assertEquals(listOf("month", "month", "month"), stops.map { it.unit })
        assertEquals(listOf(0, 2, 4), stops.map { it.index })
    }
}
