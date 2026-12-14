package app.peerphotos.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** Test-only CLI used by Playwright to exercise the production Android protocol. */
object BrowserInteropPeer {
    @Serializable data class Fixture(val catalog: Catalog, val originals: Map<String, String>, val certificate: String, val output: String)
    @Serializable data class Result(val catalog: Catalog, val hashes: Map<String, String>, val received: Int)
    @JvmStatic fun main(args: Array<String>) {
        val fixture = json.decodeFromString<Fixture>(File(args.single()).readText())
        val repository = FixtureRepository(fixture)
        val album = repository.snapshot.albums.values.single()
        val config = requireNotNull(album.relay)
        val certificate = File(fixture.certificate).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }
        val tls = HandshakeCertificates.Builder().addTrustedCertificate(certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build()
        RelayTransport(config, client).use { transport ->
            transport.awaitOpen(); transport.readTimeoutSeconds = 30
            val initiator = Relay.join(transport.input, transport.output, album, repository.device) { println("WAITING"); System.out.flush() }
            val session = PeerSession(transport.input, transport.output, repository)
            if (initiator) session.connect(album.state.id) else session.accept(album.state.id)
        }
        File(fixture.output).writeText(json.encodeToString(Result(repository.snapshot, repository.bytes.mapValues { Crypto.hash(it.value) }, repository.received)))
        println("COMPLETE")
    }
    private class FixtureRepository(fixture: Fixture) : SyncRepository {
        var snapshot = fixture.catalog
        val device get() = snapshot.device
        val bytes = fixture.originals.mapValues { File(it.value).readBytes() }.toMutableMap()
        var received = 0
        override fun album(id: String) = snapshot.albums[id]
        override fun inventory(albumId: String): Inventory {
            val album = snapshot.albums.getValue(albumId)
            return Inventory(device, album.state, album.state.activeIds().mapNotNull { snapshot.photos[it]?.info })
        }
        override fun mergeInventory(inventory: Inventory): AlbumState {
            val local = snapshot.albums.getValue(inventory.album.id)
            val merged = local.state.merge(inventory.album)
            snapshot = snapshot.copy(albums = snapshot.albums + (merged.id to local.copy(state = merged)))
            return merged
        }
        override fun hasPhoto(id: String) = bytes.containsKey(id)
        override fun readPhoto(id: String) = bytes.getValue(id)
        override fun savePhoto(info: PhotoInfo, bytes: ByteArray, peer: Device) {
            check(Crypto.hash(bytes) == info.id && bytes.size == info.size)
            this.bytes[info.id] = bytes
            snapshot = snapshot.copy(photos = snapshot.photos + (info.id to Photo(info, System.currentTimeMillis())))
            received++
        }
        override fun recordCopy(id: String, peer: Device) {
            val photo = snapshot.photos[id] ?: return
            snapshot = snapshot.copy(photos = snapshot.photos + (id to photo.copy(copies = photo.copies + (peer.id to PeerCopy(peer.name, System.currentTimeMillis())))))
        }
    }
}
