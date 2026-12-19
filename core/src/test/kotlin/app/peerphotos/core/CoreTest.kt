package app.peerphotos.core

import java.net.ServerSocket
import java.net.Socket
import java.io.DataOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

class CoreTest {
    private val actorA = "device-aaaaaaaa"
    private val actorB = "device-bbbbbbbb"
    private val base = AlbumState("album-fixture-0001", "Summer ☀️", "A shared story", 1700000000000, Revision(1, actorA))
    private val secret = "00".repeat(31) + "01"

    @Test fun `crypto matches independent Python AES-GCM and HKDF vector`() {
        val client = "11".repeat(16); val server = "22".repeat(16)
        val key = Crypto.sessionKey(secret, client, server, "client-to-server")
        assertEquals("c02de53c7789f62c198191d469e3d54d6bae92ff630f4c26608b784e933b8ddb", key.hex())
        assertEquals("426dab36ded0c6bdaab93d0ee987431df895f5cfcc2ed920b52b8f8142fd9eb1", Crypto.proof(secret, "server", base.id, client, server))
        val plain = "017b2274797065223a22646f6e65227d".unhex()
        val sealed = Crypto.seal(key, 0, plain)
        assertEquals("8c6df8b3e9d512b5a7d9ba9311f62bffe8371b6909e08784ae10f205514b8b74", sealed.hex())
        assertContentEquals(plain, Crypto.open(key, 0, sealed))
        assertFails { Crypto.open(key, 1, sealed) }
        assertFails { Crypto.open(key, 0, sealed.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() }) }
        assertFails { Crypto.open(Crypto.sessionKey(secret, client, server, "server-to-client"), 0, sealed) }
    }

    @Test fun `invitations preserve unicode and work without an endpoint`() {
        val album = Album(base, secret)
        val link = Invites.create(album)
        assertTrue(link.startsWith("peerphotos://join?invite="))
        assertEquals(Invitation(album = base, secret = secret), Invites.parse(link))
        assertFails { Invites.parse(link.replace("peerphotos://", "unknownphotos://")) }
        assertEquals(base.title, Invites.parse("https://photos.example/#" + link.substringAfter('?')).album.title)
        assertFalse(link.contains("Summer"))
        assertFails { Invites.parse(link.replace("peerphotos://join", "https://photos.example/")) }
        assertFails { Invites.parse("peerphotos://join?invite=invalid") }
        assertFails { Invites.parse("peerphotos://join?invite=" + "A".repeat(10000)) }
    }

    @Test fun `concurrent edits converge and offline removal tombstones survive`() {
        val hash = "a".repeat(64)
        val added = base.copy(entries = mapOf(hash to AlbumEntry(true, Revision(2, actorA))))
        val removed = added.copy(entries = mapOf(hash to AlbumEntry(false, Revision(3, actorB))))
        val renamed = added.copy(title = "New title", revision = Revision(3, actorA))
        assertEquals(removed.merge(renamed), renamed.merge(removed))
        assertEquals(removed.merge(renamed).merge(added), added.merge(removed.merge(renamed)))
        assertFalse(added.merge(removed).merge(added).entries.getValue(hash).present)
        assertEquals("New title", removed.merge(renamed).title)
        assertEquals(removed, removed.merge(removed))
        val concurrentAdd = added.copy(entries = mapOf(hash to AlbumEntry(true, Revision(3, actorA))))
        assertFalse(concurrentAdd.merge(removed).entries.getValue(hash).present)
    }

    @Test fun `shared purge dominates higher revisions and remains convergent after offline readds`() {
        val id = "ab".repeat(32)
        val purge = base.copy(entries = mapOf(id to AlbumEntry(false, Revision(2, actorA), purged = true)))
        val stale = base.copy(entries = mapOf(id to AlbumEntry(true, Revision(999, actorB))))
        val anotherPurge = base.copy(entries = mapOf(id to AlbumEntry(false, Revision(5, actorB), purged = true)))
        assertEquals(purge.merge(stale), stale.merge(purge))
        assertTrue(purge.merge(stale).activeIds().isEmpty())
        assertEquals(purge.merge(stale).merge(anotherPurge), purge.merge(stale.merge(anotherPurge)))
        assertEquals(anotherPurge, stale.merge(purge).merge(anotherPurge))
        assertFails { purge.copy(entries = mapOf(id to AlbumEntry(true, Revision(2, actorA), purged = true))).validate() }
        assertFalse(json.decodeFromString<AlbumEntry>("""{"present":true,"revision":{"counter":1,"actor":"$actorA"}}""").purged)
    }

    @Test fun `old clients cannot complete synchronization of albums containing shared purges`() {
        val a = MemoryRepo(actorA, Album(base, secret)); val b = MemoryRepo(actorB, Album(base, secret))
        val id = a.add(byteArrayOf(1, 3, 7))
        a.value = a.value.copy(state = a.value.state.copy(entries = mapOf(id to AlbumEntry(false, Revision(2, actorA), purged = true))))
        assertFails { exchange(a, b) }
        assertEquals(0, a.receives); assertEquals(0, b.receives)
    }

    @Test fun `relay invitation transports settings and uses the same room across platforms`() {
        val config = RelayConfig("wss://relay.example.com/ws", "test-relay-access-token")
        config.validate()
        val album = Album(base, secret, relay = config)
        assertEquals(config, Invites.parse(Invites.create(album)).relay)
        assertEquals("61d9f04dcf917993e8cc7c7f5b2bb7b0070195a1ff39779e0c2222bf97799a81", Relay.room(album))
        assertFails { config.copy(url = "ws://relay.example.com/ws").validate() }
        assertFails { config.copy(url = "wss://user:password@relay.example.com/ws").validate() }
        assertFails { config.copy(url = "wss://relay.example.com/ws?token=secret").validate() }
        assertFails { config.copy(accessToken = "invalid\r\nheader").validate() }
    }

    @Test fun `production Android WSS transport runs encrypted peer sessions through a relay`() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTLS = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTLS = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val server = MockWebServer()
        server.useHttps(serverTLS.sslSocketFactory(), false)
        val sockets = arrayOf(AtomicReference<WebSocket>(), AtomicReference<WebSocket>())
        fun control(text: String): ByteString { val bytes = text.toByteArray(); return (ByteBuffer.allocate(4).putInt(bytes.size).array() + bytes).toByteString() }
        for (index in 0..1) server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            var joined = false
            override fun onOpen(webSocket: WebSocket, response: Response) { sockets[index].set(webSocket) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!joined) {
                    joined = true
                    if (index == 0) webSocket.send(control("""{"type":"waiting"}"""))
                    else {
                        sockets[0].get().send(control("""{"type":"paired","role":"server"}"""))
                        webSocket.send(control("""{"type":"paired","role":"client"}"""))
                    }
                } else sockets[1 - index].get().send(bytes)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
        }))
        server.start()
        val config = RelayConfig(server.url("/ws").toString().replace("https://", "wss://"), "test-relay-access-token")
        fun client() = OkHttpClient.Builder().sslSocketFactory(clientTLS.sslSocketFactory(), clientTLS.trustManager).build()
        val a = MemoryRepo(actorA, Album(base, secret, relay = config)); val b = MemoryRepo(actorB, Album(base, secret, relay = config))
        val first = a.add(ByteArray(180001) { (it % 251).toByte() }); val second = b.add(ByteArray(92003) { (it % 199).toByte() })
        val percentages = mutableListOf<Int>()
        val executor = Executors.newFixedThreadPool(2)
        val waiting = java.util.concurrent.CountDownLatch(1)
        try {
            val futureA = executor.submit {
                RelayTransport(config, client()).use { transport ->
                    transport.awaitOpen(); transport.readTimeoutSeconds = 10
                    assertFalse(Relay.join(transport.input, transport.output, a.value, Device(actorA)) { waiting.countDown() })
                    PeerSession(transport.input, transport.output, a).accept(expectedAlbumId = base.id)
                }
            }
            assertTrue(waiting.await(5, TimeUnit.SECONDS))
            val futureB = executor.submit {
                RelayTransport(config, client()).use { transport ->
                    transport.awaitOpen(); transport.readTimeoutSeconds = 10
                    assertTrue(Relay.join(transport.input, transport.output, b.value, Device(actorB)) {})
                    PeerSession(transport.input, transport.output, b).apply { onTransferPercent = { percentages.add(it) } }.connect(base.id)
                }
            }
            futureA.get(15, TimeUnit.SECONDS); futureB.get(15, TimeUnit.SECONDS)
            assertEquals(0, percentages.first()); assertEquals(100, percentages.last())
            assertTrue(percentages.any { it in 1..99 }); assertTrue(percentages.zipWithNext().all { (a, b) -> a < b })
            assertTrue(a.hasPhoto(second)); assertTrue(b.hasPhoto(first))
            assertEquals(1, a.receives); assertEquals(1, b.receives)
            assertEquals("Bearer ${config.accessToken}", server.takeRequest(5, TimeUnit.SECONDS)?.getHeader("Authorization"))
        } finally { executor.shutdownNow(); server.close() }
    }

    @Test fun `two real socket peers sync both ways and skip saved originals on reconnect`() {
        val a = MemoryRepo(actorA, Album(base, secret)); val b = MemoryRepo(actorB, Album(base, secret))
        val one = a.add(ByteArray(150001) { (it % 251).toByte() })
        val two = b.add(ByteArray(77002) { (it % 197).toByte() })
        val private = a.add(byteArrayOf(4, 5, 6), shared = false)
        exchange(a, b)
        assertTrue(a.hasPhoto(two)); assertTrue(b.hasPhoto(one)); assertFalse(b.hasPhoto(private))
        assertEquals(1, a.receives); assertEquals(1, b.receives)
        assertEquals(a.album(base.id)!!.state, b.album(base.id)!!.state)
        assertTrue(a.copies.contains(one)); assertTrue(b.copies.contains(two))
        exchange(a, b)
        assertEquals(1, a.receives); assertEquals(1, b.receives)
        assertEquals(setOf(one, two), a.observationBatches.last().toSet())
        assertEquals(setOf(one, two), b.observationBatches.last().toSet())
        assertContentEquals(a.readPhoto(one), b.readPhoto(one))
    }

    @Test fun `failed disk commit never creates a replica acknowledgement and reconnect retries`() {
        val a = MemoryRepo(actorA, Album(base, secret)); val b = MemoryRepo(actorB, Album(base, secret))
        val photo = a.add(ByteArray(200000) { 23 })
        b.failWrites = true
        assertFails { exchange(a, b) }
        assertFalse(a.copies.contains(photo)); assertFalse(b.hasPhoto(photo))
        b.failWrites = false
        exchange(a, b)
        assertTrue(b.hasPhoto(photo)); assertTrue(a.copies.contains(photo)); assertEquals(1, b.receives)
    }

    @Test fun `wrong album secret cannot read an inventory`() {
        val a = MemoryRepo(actorA, Album(base, secret)); val b = MemoryRepo(actorB, Album(base, "ab".repeat(32)))
        a.add(byteArrayOf(1, 2, 3))
        assertFails { exchange(a, b) }
        assertEquals(0, a.merges); assertEquals(0, b.merges); assertEquals(0, b.receives)
    }
    @Test fun `internet responder rejects a relay rerouting to a different selected album`() {
        val a = MemoryRepo(actorA, Album(base, secret)); val b = MemoryRepo(actorB, Album(base, secret))
        assertFails { exchange(a, b, expectedAlbum = "album-not-selected") }
        assertEquals(0, a.merges); assertEquals(0, b.merges)
    }

    @Test fun `negative and oversized frames are rejected before allocation`() {
        for (length in listOf(-1, 0, 4097, Int.MAX_VALUE)) {
            val executor = Executors.newSingleThreadExecutor()
            ServerSocket(0).use { listener ->
                val future = executor.submit<Boolean> { listener.accept().use { socket -> runCatching { PeerSession(socket, MemoryRepo(actorB, Album(base, secret))).accept() }.isFailure } }
                Socket("127.0.0.1", listener.localPort).use { DataOutputStream(it.getOutputStream()).apply { writeInt(length); flush() } }
                assertTrue(future.get(5, TimeUnit.SECONDS))
            }
            executor.shutdownNow()
        }
    }

    @Test fun `removed entries never transfer and metadata validation rejects out of scope photos`() {
        val a = MemoryRepo(actorA, Album(base, secret)); val b = MemoryRepo(actorB, Album(base, secret))
        val id = a.add(byteArrayOf(1, 4, 9))
        b.value = b.value.copy(state = base.copy(entries = mapOf(id to AlbumEntry(false, Revision(10, actorB)))))
        exchange(a, b)
        assertFalse(b.hasPhoto(id)); assertFalse(a.value.state.entries.getValue(id).present)
        val invalid = PhotoInfo(id, "photo.jpg", "image/jpeg", 1, 1, 3, 1700000000000)
        assertFails { Inventory(Device(actorA), base, listOf(invalid)).validate() }
        assertFails { invalid.copy(size = MAX_PHOTO_BYTES + 1).validate() }
    }

    private fun exchange(a: MemoryRepo, b: MemoryRepo, expectedAlbum: String? = null) {
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0).use { listener ->
                val future = executor.submit { listener.accept().use { PeerSession(it, b).accept(expectedAlbumId = expectedAlbum) } }
                Socket("127.0.0.1", listener.localPort).use { PeerSession(it, a).connect(base.id) }
                future.get(10, TimeUnit.SECONDS)
            }
        } finally { executor.shutdownNow() }
    }
    private inner class MemoryRepo(id: String, var value: Album) : SyncRepository {
        private val device = Device(id, id)
        private val bytes = mutableMapOf<String, ByteArray>()
        private val metadata = mutableMapOf<String, PhotoInfo>()
        val copies = mutableSetOf<String>()
        var receives = 0; var merges = 0; var failWrites = false
        val observationBatches = mutableListOf<List<String>>()
        fun add(data: ByteArray, shared: Boolean = true): String {
            val id = Crypto.hash(data); bytes[id] = data; metadata[id] = PhotoInfo(id, "photo.jpg", "image/jpeg", 100, 100, data.size, 1700000000000)
            if (shared) value = value.copy(state = value.state.copy(entries = value.state.entries + (id to AlbumEntry(true, value.state.next(device.id)))))
            return id
        }
        override fun album(id: String) = value.takeIf { it.state.id == id }
        override fun inventory(albumId: String) = Inventory(device, value.state, metadata.values.filter { it.id in value.state.activeIds() })
        override fun mergeInventory(inventory: Inventory): AlbumState { merges++; value = value.copy(state = value.state.merge(inventory.album)); return value.state }
        override fun hasPhoto(id: String) = id in bytes
        override fun readPhoto(id: String) = bytes.getValue(id)
        override fun savePhoto(info: PhotoInfo, bytes: ByteArray, peer: Device) { check(!failWrites) { "Disk full" }; check(Crypto.hash(bytes) == info.id); this.bytes[info.id] = bytes; metadata[info.id] = info; receives++ }
        override fun recordCopy(id: String, peer: Device) { copies.add(id) }
        override fun recordCopies(ids: List<String>, peer: Device) { observationBatches.add(ids); copies.addAll(ids) }
    }
}
