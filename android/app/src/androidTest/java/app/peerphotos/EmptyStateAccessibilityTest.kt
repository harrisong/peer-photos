package app.peerphotos

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertExists
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.core.app.ActivityScenario
import androidx.activity.ComponentActivity
import androidx.compose.material3.icons.Icons
import androidx.compose.material3.icons.filled.Info
import androidx.compose.ui.graphics.vector.ImageVector
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class EmptyStateAccessibilityTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun emptyStateIconHasContentDescription() {
        val icon: ImageVector = Icons.Filled.Info
        val title = "No photos"
        val detail = "Add some pictures to get started"
        composeRule.setContent {
            EmptyState(icon = icon, title = title, detail = detail)
        }
        // The icon should expose the title as its content description for accessibility.
        composeRule.onNodeWithContentDescription(title).assertExists()
    }
}
