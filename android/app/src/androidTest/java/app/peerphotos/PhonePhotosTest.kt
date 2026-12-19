package app.peerphotos

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.activity.compose.setContent
import app.peerphotos.core.Photo
import app.peerphotos.core.PhotoInfo
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.peerphotos.core.Crypto
import app.peerphotos.core.newId
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PhonePhotosTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun holdAndDragAddsAndRemovesARangeInThePhotoPicker() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val photos = (0..2).map { index ->
            Photo(PhotoInfo(Crypto.hash(byteArrayOf(index.toByte())), "Tile $index", "image/jpeg", 1, 1, 1, 1700000000000), 1700000000000)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                PhotoSelection(photos, (context.applicationContext as PeerPhotosApplication).library, {}) {}
            } }
            val first = compose.onNode(hasContentDescription("Tile 0"))
            val last = compose.onNode(hasContentDescription("Tile 2"))
            val distance = last.fetchSemanticsNode().boundsInRoot.center - first.fetchSemanticsNode().boundsInRoot.center
            fun dragRange() = first.performTouchInput {
                down(center); advanceEventTime(800); moveTo(center); moveBy(distance); up()
            }
            dragRange()
            compose.onNodeWithText("3 selected").assertIsDisplayed()
            dragRange()
            compose.onNodeWithText("0 selected").assertIsDisplayed()
        }
    }
    @Test fun importsVideoAndDeletingAlbumKeepsTheOriginal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val bytes = android.util.Base64.decode(instrumentation.context.assets.open("clip.mp4.base64").bufferedReader().use { it.readText() }, android.util.Base64.DEFAULT)
        val values = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "Clip-${newId()}.mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4"); if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/PeerPhotos-test") }
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        val directory = File(context.cacheDir, "video-import-${newId()}")
        try {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            val library = Library(context, directory); val id = library.createAlbum("Video album")
            library.importPhoto(uri, id)
            val hash = Crypto.hash(bytes)
            assertEquals("video/mp4", library.state.value.photos[hash]?.info?.mimeType)
            assertEquals(32, library.state.value.photos[hash]?.info?.width)
            library.deleteAlbum(id)
            assertNull(library.album(id)); assertArrayEquals(bytes, library.readPhoto(hash))
            assertTrue(library.export(requireNotNull(library.state.value.photos[hash])).name.endsWith(".mp4"))
        } finally { context.contentResolver.delete(uri, null, null); directory.deleteRecursively() }
    }
    @Test fun discoversExistingPhonePhotoAndImportsIntoSelectedAlbum() {
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        assertTrue(PhonePhotos.canRead(context))
        val name = "PeerPhotos-test-${newId()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PeerPhotos-test")
        }
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        val directory = File(context.cacheDir, "phone-import-${newId()}")
        try {
            val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888); image.eraseColor(android.graphics.Color.BLUE)
            val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(); image.recycle()
            context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            val discovered = PhonePhotos.page(context, null, 0).first { it.name == name }
            val capturedDay = discovered.takenAt - 1000..discovered.takenAt + 1000
            assertTrue(PhonePhotos.page(context, null, 0, Int.MAX_VALUE, capturedDay).any { it.uri == discovered.uri })
            ActivityScenario.launch(MainActivity::class.java).use {
                val tile = hasContentDescription(name)
                try {
                    compose.waitUntilExactlyOneExists(tile, timeoutMillis = 15_000)
                    compose.onNode(tile).assertIsDisplayed()
                } catch (failure: Throwable) {
                    val tree = runCatching { compose.onRoot(useUnmergedTree = true).printToString() }.getOrElse { "No Compose root: $it" }
                    throw AssertionError("Phone photo $name was not displayed on launch.\n$tree", failure)
                }
                val app = context.applicationContext as PeerPhotosApplication
                assertFalse(app.library.state.value.photos.containsKey(Crypto.hash(bytes)))
                val searchField = compose.onNodeWithText("Search photos, captions, dates, albums")
                searchField.assertDoesNotExist()
                compose.onNode(hasContentDescription("Search photos")).performClick()
                searchField.performTextInput("no-matching-$name")
                compose.onNode(tile).assertDoesNotExist()
                compose.onNode(hasContentDescription("Close photo search")).performClick()
                searchField.assertDoesNotExist()
                compose.onNode(tile).assertIsDisplayed()
                compose.onNode(hasContentDescription("Search photos")).performClick()
                searchField.performTextInput(name)
                compose.onNode(hasContentDescription("Select day:", substring = true)).performClick()
                compose.onNodeWithText("1 selected").assertIsDisplayed()
                compose.onNodeWithText("Add to album").performClick()
                compose.onNodeWithText("Create new album").assertIsDisplayed()
            }
            val library = Library(context, directory); val id = library.createAlbum("From my phone")
            library.importPhoto(discovered.uri, id); library.importPhoto(discovered.uri, id)
            val hash = Crypto.hash(bytes)
            assertEquals(discovered.takenAt, library.state.value.photos.getValue(hash).info.takenAt)
            // Reproduce the pre-fix catalog for an original imported a week after the gallery date.
            val oldImportDate = discovered.takenAt + 7L * 24 * 60 * 60 * 1000
            library.changePhoto(hash) { it.copy(importedAt = oldImportDate, info = it.info.copy(takenAt = oldImportDate), favorite = true) }
            library.repairImportedDates()
            val repaired = Library(context, directory).state.value.photos.getValue(hash)
            assertEquals(discovered.takenAt, repaired.info.takenAt)
            assertEquals(oldImportDate, repaired.importedAt)
            assertTrue(repaired.favorite)
            assertEquals(setOf(hash), library.album(id)?.state?.activeIds())
            assertEquals(1, library.state.value.photos.size)
            assertEquals(discovered.uri.toString(), Library(context, directory).state.value.photos[Crypto.hash(bytes)]?.deviceUri)
            assertArrayEquals(bytes, library.readPhoto(Crypto.hash(bytes)))
            assertTrue(PhonePhotos.folders(context).isNotEmpty())
        } finally { context.contentResolver.delete(uri, null, null); directory.deleteRecursively() }
    }
}
