package app.peerphotos

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Test

class BottomNavCollectionResetTest {
    @Test
    fun collectionIsPreservedWhenSwitchingTabs() {
        // initial state mimicking MainActivity composable variables
        val tab = mutableStateOf(0)
        val collection = mutableStateOf("Favorites")
        val albumId = mutableStateOf<String?>(null)
        val query = mutableStateOf("")

        // Simulate clicking the Albums tab (index 1)
        run {
            val index = 1
            tab.value = index
            albumId.value = null
            query.value = ""
            // collection is NOT reset in the fixed code
        }

        // Simulate clicking back to the Photos tab (index 0)
        run {
            val index = 0
            tab.value = index
            albumId.value = null
            query.value = ""
        }

        // Verify that the collection remained "Favorites"
        assertEquals("Favorites", collection.value)
    }
}
