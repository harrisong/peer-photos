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

@RunWith(AndroidJUnit4::class)
class ManagedRtcTest {
    @Test fun nativeWebRtcTransfersOriginalsBothWays() {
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
        val album = Album(AlbumState("album-native-rtc", "Native RTC", createdAt = 1700000000000, revision = Revision(1, "device-aaaaaaaa")), "00".repeat(31) + "01", webrtc = config)
        val a = Repository(Device("device-aaaaaaaa", "Native A"), album); val b = Repository(Device("device-bbbbbbbb", "Native B"), album)
        val first = a.add(ByteArray(190001) { (it % 251).toByte() }); val second = b.add(ByteArray(160033) { (it % 197).toByte() })
        val factory = AndroidRtcFactory(InstrumentationRegistry.getInstrumentation().targetContext)
        val executor = Executors.newFixedThreadPool(2); val waiting = CountDownLatch(1)
        fun client() = OkHttpClient.Builder().sslSocketFactory(clientTLS.sslSocketFactory(), clientTLS.trustManager).build()
        val connectionA = ManagedSignaling(a.value, a.device, factory, { if (it.startsWith("Waiting")) waiting.countDown() }, client())
        var connectionB: ManagedSignaling? = null
        try {
            val futureA = executor.submit {
                val initiator = connectionA.awaitConnection(); val session = PeerSession(connectionA.stream.input, connectionA.stream.output, a)
                if (initiator) session.connect(album.state.id) else session.accept(album.state.id)
                connectionA.finish()
            }
            assertTrue(waiting.await(10, TimeUnit.SECONDS))
            val other = ManagedSignaling(b.value, b.device, factory, {}, client()); connectionB = other
            val futureB = executor.submit {
                val initiator = other.awaitConnection(); val session = PeerSession(other.stream.input, other.stream.output, b)
                if (initiator) session.connect(album.state.id) else session.accept(album.state.id)
                other.finish()
            }
            futureA.get(75, TimeUnit.SECONDS); futureB.get(75, TimeUnit.SECONDS)
            assertArrayEquals(a.files.getValue(first), b.files.getValue(first)); assertArrayEquals(a.files.getValue(second), b.files.getValue(second))
            assertEquals("Direct WebRTC", connectionA.path)
            assertEquals(1, a.received); assertEquals(1, b.received)
        } finally { connectionA.close(); connectionB?.close(); executor.shutdownNow(); server.close() }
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
