package app.peerphotos

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.time.YearMonth
import java.time.ZoneId
import app.peerphotos.core.Photo
import app.peerphotos.core.PhotoInfo
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TimelineScrollDialTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun shortTimelinesUseDayHeadersThenIndividualPhotos() {
        val june = YearMonth.of(2024, 6).atDay(1).atStartOfDay(ZoneId.systemDefault())
        val today = june.toInstant().toEpochMilli(); val yesterday = june.minusDays(1).toInstant().toEpochMilli()
        val days = timelineStops(listOf(listOf(today, today), listOf(yesterday))) { it }
        assertEquals(listOf(0, 3), days.map { it.index }); assertTrue(days.all { it.unit == "day" })
        val photos = timelineStops(listOf(listOf(today, today))) { it }
        assertEquals(listOf(1, 2), photos.map { it.index }); assertTrue(photos.all { it.unit == "photo" })
        assertTrue(photos.last().label.endsWith("2/2"))
    }

    @Test fun albumGridJumpsToTheFirstDayOfTheSelectedMonth() {
        val ins = InstrumentationRegistry.getInstrumentation()
        ins.uiAutomation.grantRuntimePermission(ins.targetContext.packageName, if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES else android.Manifest.permission.READ_EXTERNAL_STORAGE)
        val photos = (0 until 96).map { i ->
            val date = YearMonth.of(2024, 12).minusMonths((i / 32).toLong()).atDay(28 - (i % 32) / 4)
            val time = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            Photo(PhotoInfo(i.toString(16).padStart(64, '0'), "Album image $i", "image/jpeg", 1, 1, 1, time), time)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                PhotoGrid(photos, (activity.application as PeerPhotosApplication).library, {}, Modifier.fillMaxSize(), showMonthDial = true)
            } }
            val dial = compose.onNodeWithContentDescription("Scroll photos by month")
            dial.assertDoesNotExist()
            compose.mainClock.autoAdvance = false
            compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
            compose.mainClock.advanceTimeBy(100)
            dial.performTouchInput { down(topCenter); moveTo(bottomCenter); up() }
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithContentDescription("Album image 64").assertIsDisplayed()
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun scrollingRevealsDialAndReleaseJumpsToOlderMonth() {
        val ins = InstrumentationRegistry.getInstrumentation()
        ins.uiAutomation.grantRuntimePermission(ins.targetContext.packageName, if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES else android.Manifest.permission.READ_EXTERNAL_STORAGE)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var grid: LazyGridState
            val months = (0..11).map { TimelineStop(it * 24, YearMonth.of(2024, 12).minusMonths(it.toLong()).toString(), "month") }
            scenario.onActivity { activity -> activity.setContent {
                grid = rememberLazyGridState()
                Box(Modifier.fillMaxSize()) {
                    LazyVerticalGrid(GridCells.Fixed(2), Modifier.testTag("timeline"), state = grid) {
                        items(288) { Text("Photo $it", Modifier.height(96.dp)) }
                    }
                    TimelineScrollDial(grid, months, Modifier.align(Alignment.CenterEnd))
                }
            } }
            val dial = compose.onNodeWithContentDescription("Scroll photos by month")
            dial.assertDoesNotExist()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithTag("timeline").performTouchInput { swipeUp() }
            compose.mainClock.advanceTimeBy(100)
            dial.assertIsDisplayed()
            dial.performTouchInput { down(topCenter); moveTo(bottomCenter) }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { assertTrue(grid.firstVisibleItemIndex < months.last().index) }
            dial.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(100)
            compose.runOnIdle { assertTrue(grid.firstVisibleItemIndex >= months.last().index) }
            compose.mainClock.advanceTimeBy(1500)
            dial.assertDoesNotExist()
            compose.mainClock.autoAdvance = true
        }
    }
}
