package app.peerphotos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class LibraryHasPhotoTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun hasPhotoConsidersThumbnailWhenOriginalIsMissing() {
        // Use a temporary directory for the library storage
        val tempDir = createTempDir(prefix = "peerphotos-test-")
        val library = Library(context, storageDirectory = tempDir)

        // Prepare dummy photo data
        val bytes = ByteArray(10) { it.toByte() }
        val id = Crypto.hash(bytes) // compute the expected id (hash of the bytes)
        val info = PhotoInfo(id = id, size = bytes.size, isVideo = false)
        val self = Device(id = "self", name = "self")

        // Save the photo – this creates both original and thumbnail files
        library.savePhoto(info, bytes, self)

        // Verify that hasPhoto is true initially
        assertTrue(library.hasPhoto(id))

        // Delete the original file, leaving only the thumbnail
        val originalFile = library.original(id)
        assertTrue(originalFile.delete())

        // Before the fix, hasPhoto would return false because only the thumbnail exists.
        // After the fix, it should return true.
        assertTrue(library.hasPhoto(id))
    }
}
