package app.peerphotos

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReceiveIntentTest {
    @Test
    fun fileSchemeUriIsAcceptedWhenSharingViaSendIntent() {
        // Create a temporary file to obtain a file:// Uri
        val file = File.createTempFile("test", ".tmp")
        val uri = Uri.fromFile(file)
        // Build an ACTION_SEND intent with the file Uri
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
        }
        // Launch MainActivity with the intent and inspect the private incomingPhotos field
        ActivityScenario.launch<MainActivity>(intent).onActivity { activity ->
            val field = activity.javaClass.getDeclaredField("incomingPhotos")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val photos = field.get(activity) as List<Uri>
            assertTrue("Incoming photos should contain the file Uri", photos.contains(uri))
        }
        file.delete()
    }
}
