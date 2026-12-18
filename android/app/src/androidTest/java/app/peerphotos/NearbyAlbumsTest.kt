package app.peerphotos

import androidx.test.platform.app.InstrumentationRegistry
import app.peerphotos.core.Crypto
import app.peerphotos.core.Invites
import app.peerphotos.core.PhotoInfo
import app.peerphotos.core.newId
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NearbyAlbumsTest {
    @Test fun discoveryTransfersEverySharedAlbumWithoutSelectingOne() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "nearby-${newId()}")
        val sender = Library(context, File(root, "sender"))
        val receiver = Library(context, File(root, "receiver"))
        val outgoing = NearbySync(context, sender)
        val incoming = NearbySync(context, receiver)
        try {
            val hashes = (0..2).map { index ->
                val bytes = "Album $index original".toByteArray()
                val hash = Crypto.hash(bytes)
                sender.savePhoto(PhotoInfo(hash, "$index.jpg", "image/jpeg", 1, 1, bytes.size, 1700000000000), bytes, sender.state.value.device)
                val id = sender.createAlbum("Album $index", setOf(hash))
                sender.setRelay(id, null)
                if (index > 0) {
                    receiver.join(Invites.parse(Invites.webLink(requireNotNull(sender.album(id)))))
                    receiver.setRelay(id, null)
                }
                hash
            }
            outgoing.start()
            incoming.start()
            runBlocking { withTimeout(90_000) { receiver.state.first { it.photos.keys.containsAll(hashes.drop(1)) } } }
            hashes.drop(1).forEach { assertArrayEquals(sender.readPhoto(it), receiver.readPhoto(it)) }
            assertFalse(receiver.state.value.photos.containsKey(hashes.first()))
        } finally {
            outgoing.stop()
            incoming.stop()
            root.deleteRecursively()
        }
    }
}
