package app.peerphotos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.peerphotos.core.*
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedDeletionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val bytes = ByteArray(131073) { (it % 251).toByte() }
    private val info = PhotoInfo(Crypto.hash(bytes), "original.png", "image/png", 32, 32, bytes.size, 1700000000000)
    private fun withLibraries(block: (List<Library>, File) -> Unit) {
        val root = File(context.cacheDir, "purge-test-${newId()}")
        try { block((0..2).map { Library(context, File(root, "$it")) }, root) } finally { root.deleteRecursively() }
    }
    private fun share(library: Library, album: String) {
        library.changeMembership(album, setOf(info.id), true)
        library.saveSharedPhoto(album, info, bytes, library.state.value.device)
    }
    private fun exchange(a: Library, b: Library, album: String) {
        val executor = Executors.newSingleThreadExecutor()
        try { ServerSocket(0).use { listener ->
            val future = executor.submit { listener.accept().use { PeerSession(it, b).accept(album) } }
            Socket("127.0.0.1", listener.localPort).use { PeerSession(it, a).connect(album) }
            future.get(15, TimeUnit.SECONDS)
        } } finally { executor.shutdownNow() }
    }
    @Test fun deletionReachesOfflinePeerThroughAnotherMemberAndRejectsLateTransfer() = withLibraries { libraries, root ->
        val (a, b, c) = libraries
        val album = a.createAlbum("Shared deletion"); val invite = Invites.parse(Invites.create(a.album(album)!!))
        b.join(invite); c.join(invite); share(a, album)
        exchange(a, b, album); exchange(b, c, album)
        assertTrue(c.hasPhoto(info.id))
        repeat(5) { c.changeMembership(album, setOf(info.id), true) }
        a.deleteForEveryone(album, setOf(info.id)); exchange(a, b, album)
        assertFalse(b.hasPhoto(info.id)); assertTrue(c.hasPhoto(info.id))
        exchange(b, c, album)
        for (library in libraries) {
            assertTrue(library.album(album)!!.state.entries.getValue(info.id).purged)
            assertFalse(library.original(info.id).exists()); assertFalse(library.hasPhoto(info.id))
            try { library.saveSharedPhoto(album, info, bytes, a.state.value.device); fail("Late transfer resurrected a purged original") } catch (_: IllegalArgumentException) { }
            try { library.changeMembership(album, setOf(info.id), true); fail("Re-add resurrected a purged entry") } catch (_: IllegalArgumentException) { }
        }
        val reopened = Library(context, File(root, "2"))
        assertTrue(reopened.album(album)!!.state.purgedIds().contains(info.id)); assertFalse(reopened.hasPhoto(info.id))
    }
    @Test fun otherAlbumsAndIndependentlyImportedCopiesArePreserved() = withLibraries { libraries, _ ->
        val (a, b, c) = libraries
        val album = a.createAlbum("Group"); val invite = Invites.parse(Invites.create(a.album(album)!!))
        b.join(invite); c.join(invite); share(a, album)
        // Same hash in a private library must not be advertised just because a peer names it.
        c.savePhoto(info, bytes, c.state.value.device)
        c.mergeInventory(a.inventory(album)); assertTrue(c.inventory(album).photos.isEmpty())
        exchange(a, b, album); exchange(a, c, album)
        val other = b.createAlbum("Another group"); b.changeMembership(other, setOf(info.id), true)
        a.deleteForEveryone(album, setOf(info.id)); exchange(a, b, album); exchange(a, c, album)
        assertTrue(b.hasPhoto(info.id)); assertTrue(c.hasPhoto(info.id)); assertTrue(b.inventory(album).photos.isEmpty())
        b.deleteForEveryone(other, setOf(info.id)); assertFalse(b.hasPhoto(info.id))
        // A later independent import stays local and cannot re-enter the purged album.
        a.savePhoto(info, bytes, a.state.value.device); exchange(a, c, album)
        assertTrue(a.hasPhoto(info.id)); assertTrue(a.inventory(album).photos.isEmpty())
    }
    @Test fun deletionJournalFinishesAfterRestart() = withLibraries { libraries, root ->
        val a = libraries[0]; val album = a.createAlbum("Journal"); share(a, album)
        // Simulate process death after catalog commit and before file removal.
        a.edit { catalog -> catalog.copy(photos = catalog.photos - info.id, pendingPurges = setOf(info.id)) }
        assertTrue(a.original(info.id).exists())
        val reopened = Library(context, File(root, "0"))
        assertFalse(reopened.original(info.id).exists()); assertTrue(reopened.state.value.pendingPurges.isEmpty())
    }
    @Test fun updaterReadsTheInstalledAndArchivedSigningIdentity() {
        val installed = AppUpdater.installedIdentity(context)
        val archive = context.packageManager.getPackageArchiveInfo(context.applicationInfo.sourceDir, AppUpdater.packageFlags())!!
        assertEquals(installed, AppUpdater.identity(archive))
        assertEquals("app.peerphotos", installed.packageName); assertEquals(BuildConfig.VERSION_CODE.toLong(), installed.versionCode)
        assertTrue(installed.signers.isNotEmpty())
    }
}
