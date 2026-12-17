package app.peerphotos

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PhotoZoomTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun pinchZoomAndPanWithoutLosingSwipeNavigation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val photo = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        photo.eraseColor(Color.BLACK)
        Canvas(photo).drawRect(48f, 0f, 80f, 128f, Paint().apply { color = Color.WHITE })
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var pager: PagerState
            scenario.onActivity { activity -> activity.setContent {
                pager = rememberPagerState { 2 }
                HorizontalPager(pager, Modifier.size(250.dp).testTag("viewer")) { page ->
                    ZoomImage(photo, "Photo $page", Modifier.fillMaxSize())
                }
            } }
            val viewer = compose.onNodeWithTag("viewer")
            fun stripe(): List<Int> {
                val pixels = viewer.captureToImage().toPixelMap()
                return (0 until pixels.width).filter { pixels[it, pixels.height / 2].green > 0.95f }
            }
            val viewportWidth = viewer.captureToImage().width
            compose.waitUntil(timeoutMillis = 5000) { stripe().size in viewportWidth / 5..viewportWidth / 3 }
            val original = stripe()
            viewer.performTouchInput {
                down(0, center - Offset(width * .12f, 0f)); down(1, center + Offset(width * .12f, 0f))
                // Both fingers often drift sideways before their span changes.
                updatePointerTo(0, center - Offset(width * .22f, 0f)); updatePointerTo(1, center + Offset(width * .02f, 0f)); move()
                updatePointerTo(0, center - Offset(width * .24f, 0f)); updatePointerTo(1, center + Offset(width * .24f, 0f)); move()
                up(1); up(0)
            }
            val enlarged = stripe()
            assertTrue("Pinch should double the visible stripe width", enlarged.size > original.size * 1.8)
            viewer.performTouchInput { swipeLeft() }
            compose.runOnIdle { assertEquals(0, pager.settledPage) }
            assertTrue("Drag should pan the enlarged photo", stripe().first() < enlarged.first())
            viewer.performTouchInput {
                down(0, center - Offset(width * .3f, 0f)); down(1, center + Offset(width * .3f, 0f))
                updatePointerTo(0, center - Offset(width * .1f, 0f)); updatePointerTo(1, center + Offset(width * .1f, 0f)); move()
                up(1); up(0)
            }
            assertEquals(original.size, stripe().size)
            viewer.performTouchInput { swipeLeft() }
            compose.runOnIdle { assertEquals(1, pager.settledPage) }
            viewer.performTouchInput { swipeRight() }
            compose.runOnIdle { assertEquals(0, pager.settledPage) }
        }
    }
}
