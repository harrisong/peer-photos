package app.peerphotos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.peerphotos.core.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File

@RunWith(AndroidJUnit4::class)
class ManagedRtcTest {
    @Test fun automaticSyncTransfersOriginalsAndReusesConnectionProfile() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTLS = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTLS = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val server = MockWebServer(); server.useHttps(serverTLS.sslSocketFactory(), false)
        val peers = mutableMapOf<String, WebSocket>(); val channels = mutableMapOf<String, String>(); val lock = Any()
        fun send(peer: WebSocket, value: JsonObject) { peer.send(value.toString()) }
        for (index in 1..2) server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            val id = "peer-$index"
            override fun onOpen(ws: WebSocket, response: Response) { synchronized(lock) {
                peers[id] = ws
                send(ws, buildJsonObject { put("type", "welcome"); put("peerId", id); put("maxMessageSize", 65536) })
            } }
            override fun onMessage(ws: WebSocket, text: String) { synchronized(lock) {
                val message = json.parseToJsonElement(text).jsonObject
                when (message["type"]?.jsonPrimitive?.content) {
                    "subscribe" -> {
                        val channel = message.getValue("channel").jsonPrimitive.content; channels[id] = channel
                        send(ws, buildJsonObject { put("type", "ack"); put("requestId", "subscribe"); put("ok", true) })
                        send(ws, buildJsonObject { put("type", "presence"); put("channel", channel); putJsonArray("joined") { channels.filter { it.key != id && it.value == channel }.keys.forEach { peer -> add(buildJsonObject { put("peerId", peer) }) } }; putJsonArray("left") {} })
                        channels.filter { it.key != id && it.value == channel }.keys.forEach { peer -> send(peers.getValue(peer), buildJsonObject { put("type", "presence"); put("channel", channel); putJsonArray("joined") { add(buildJsonObject { put("peerId", id) }) }; putJsonArray("left") {} }) }
                    }
                    "publish" -> channels.filter { it.key != id && it.value == message["channel"]?.jsonPrimitive?.content }.keys.forEach { peer -> send(peers.getValue(peer), buildJsonObject { put("type", "message"); put("from", id); put("channel", message.getValue("channel")); put("data", message.getValue("data")) }) }
                    "send" -> peers[message["to"]?.jsonPrimitive?.content]?.let { peer -> send(peer, buildJsonObject { put("type", "direct"); put("from", id); put("data", message.getValue("data")) }) }
                }
            } }
            override fun onClosing(ws: WebSocket, code: Int, reason: String) { ws.close(code, reason) }
        }))
        server.start()
        // Both native peers share one emulator. A TURN entry is present but the
        // test deliberately verifies the direct ICE path; browser tests force
        // traffic through a real coturn server separately.
        val config = ManagedConfig("pk_live_peerphotos_instrumentation", listOf(IceServer(listOf("turn:127.0.0.1:9"), "test", "test")), server.url("/v1").toString().replace("https://", "wss://"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "automatic-test-${newId()}")
        val a = Library(context, File(directory, "a")); val b = Library(context, File(directory, "b"))
        a.setManaged(null, config)
        val id = a.createAlbum("Native automatic album")
        assertEquals(config, a.album(id)?.webrtc)
        b.join(Invites.parse(Invites.webLink(requireNotNull(a.album(id)))))
        assertNull(b.state.value.internet)
        fun add(library: Library, bytes: ByteArray): String {
            val hash = Crypto.hash(bytes); library.savePhoto(PhotoInfo(hash, "test.jpg", "image/jpeg", 100, 100, bytes.size, 1700000000000), bytes, library.state.value.device); library.changeMembership(id, setOf(hash), true); return hash
        }
        val first = add(a, ByteArray(190001) { (it % 251).toByte() }); val second = add(b, ByteArray(160033) { (it % 197).toByte() })
        val factory = AndroidRtcFactory(context)
        val completed = CountDownLatch(2)
        fun client() = OkHttpClient.Builder().sslSocketFactory(clientTLS.sslSocketFactory(), clientTLS.trustManager).build()
        fun automatic(library: Library): AutomaticSync {
            val gate = AtomicBoolean(false); val finished = AtomicBoolean(false)
            return AutomaticSync(library, factory, { gate.compareAndSet(false, true) }, { gate.set(false) }, { if (it.contains("Up to date") && finished.compareAndSet(false, true)) completed.countDown() }, ::client)
        }
        val connectionA = automatic(a); val connectionB = automatic(b)
        try {
            connectionA.start(); connectionB.start()
            assertTrue("${connectionA.states.value} / ${connectionB.states.value}", completed.await(75, TimeUnit.SECONDS))
            assertArrayEquals(a.readPhoto(first), b.readPhoto(first)); assertArrayEquals(a.readPhoto(second), b.readPhoto(second))
            assertEquals(2, a.state.value.photos.size); assertEquals(2, b.state.value.photos.size)
            a.setAutoSync(id, false)
            assertEquals(false, Library(context, File(directory, "a")).album(id)?.autoSync)
        } finally { connectionA.stop(); connectionB.stop(); server.close(); directory.deleteRecursively() }
    }
    private class Repository(val device: Device, var value: Album) : SyncRepository {
        val files = mutableMapOf<String, ByteArray>(); val infos = mutableMapOf<String, PhotoInfo>(); var received = 0
        fun add(bytes: ByteArray): String { val id = Crypto.hash(bytes); files[id] = bytes; infos[id] = PhotoInfo(id, "test.jpg", "image/jpeg", 100, 100, bytes.size, 1700000000000); value = value.copy(state = value.state.copy(entries = value.state.entries + (id to AlbumEntry(true, value.state.next(device.id))))); return id }
        override fun album(id: String) = value.takeIf { it.state.id == id }
        override fun inventory(albumId: String) = Inventory(device, value.state, infos.values.filter { it.id in value.state.activeIds() })
        override fun mergeInventory(inventory: Inventory): AlbumState { value = value.copy(state = value.state.merge(inventory.album)); return value.state }
        override fun hasPhoto(id: String) = files.containsKey(id)
        override fun readPhoto(id: String) = files.getValue(id)
        override fun savePhoto(info: PhotoInfo, bytes: ByteArray, peer: Device) { check(Crypto.hash(bytes) == info.id); files[info.id] = bytes; infos[info.id] = info; received++ }
        override fun recordCopy(id: String, peer: Device) {}
    }
}
