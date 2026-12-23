package app.peerphotos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.peerphotos.core.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class InsightsAndTrysteroTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    @Test fun packagedObjectModelAndCityIndexProduceSearchableTags() {
        val file = File.createTempFile("semantic-", ".jpg", context.cacheDir)
        try {
            instrumentation.context.assets.open("face-gps.jpg").use { input -> file.outputStream().use(input::copyTo) }
            SemanticTagger(context).use { tagger ->
                assertTrue(tagger.nearbyCity(requireNotNull(analyzeImage(file).location)).orEmpty().startsWith("San Francisco,"))
                assertNull(tagger.nearbyCity(GeoPoint(0.0, 0.0)))
                assertTrue(tagger.analyze(file).objects.contains("person"))
            }
        } finally { file.delete() }
    }
    @Test fun faceAndGpsAnalysisUsesOriginalMetadataAndCorrectsOrientation() {
        val directory = File(context.cacheDir, "insights-${newId()}").apply { mkdirs() }
        try {
            for (name in listOf("face-gps.jpg", "face-gps-rotated.jpg", "zero-gps.jpg")) {
                val file = File(directory, name); instrumentation.context.assets.open(name).use { input -> file.outputStream().use { output -> input.copyTo(output) } }
                val result = analyzeImage(file)
                assertNull(result.error); assertNotNull(result.location)
                val point = requireNotNull(result.location)
                if (name == "zero-gps.jpg") { assertEquals(0.0, point.latitude, 0.0); assertEquals(0.0, point.longitude, 0.0); assertTrue(result.faces.isEmpty()) }
                else { assertEquals(37.7749, point.latitude, 0.000001); assertEquals(-122.4194, point.longitude, 0.000001); assertTrue("$name should contain a detected face", result.faces.isNotEmpty()); assertTrue(result.faces.all { it.valid() }) }
            }
        } finally { directory.deleteRecursively() }
    }
    @Test fun trysteroRuntimeKeepsListenersAttachedAfterRapidCloseAndResume() {
        val runtime = TrysteroRuntime(context)
        val events = LinkedBlockingQueue<JsonObject>()
        try {
            runtime.attach("old-listener", {})
            runtime.close()
            runtime.resume()
            runtime.attach("bad id", { events.add(it) })
            runtime.command(buildJsonObject { put("type", "open"); put("id", "bad id") })
            val event = events.poll(30, TimeUnit.SECONDS)
            assertNotNull("New listener was dropped by stale runtime cleanup", event)
            assertEquals("error", event!!["type"]?.jsonPrimitive?.content)
            assertEquals("bad id", event["id"]?.jsonPrimitive?.content)
        } finally { runtime.close() }
    }
    @Test fun bundledTrysteroRuntimesTransferOriginalsThroughTheNativePeerProtocol() {
        val server = MockWebServer(); val clients = mutableMapOf<WebSocket, MutableSet<String>>(); val lock = Any()
        repeat(4) { server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(socket: WebSocket, response: Response) { synchronized(lock) { clients[socket] = mutableSetOf() } }
            override fun onMessage(socket: WebSocket, text: String) { synchronized(lock) {
                val message = json.parseToJsonElement(text).jsonObject; val topic = message["topic"]?.jsonPrimitive?.content ?: return
                when (message["type"]?.jsonPrimitive?.content) {
                    "subscribe" -> clients[socket]?.add(topic)
                    "unsubscribe" -> clients[socket]?.remove(topic)
                    "publish" -> clients.filterValues { topic in it }.keys.forEach { peer -> peer.send(buildJsonObject { put("topic", topic); put("payload", message.getValue("payload")) }.toString()) }
                }
            } }
            override fun onClosing(socket: WebSocket, code: Int, reason: String) { socket.close(code, reason) }
            override fun onClosed(socket: WebSocket, code: Int, reason: String) { synchronized(lock) { clients.remove(socket) } }
        })) }
        server.start()
        val directory = File(context.cacheDir, "trystero-${newId()}"); val a = Library(context, File(directory, "a")); val b = Library(context, File(directory, "b"))
        val runtimes = listOf(TrysteroRuntime(context), TrysteroRuntime(context)); val executor = Executors.newFixedThreadPool(2)
        try {
            val id = a.createAlbum("Trystero native test")
            a.setTrystero(id, TrysteroConfig("ws-relay", listOf("ws://127.0.0.1:${server.port}/relay"), emptyList(), localOnly = true))
            b.join(Invites.parse(Invites.create(a.album(id)!!)))
            val bytes = ByteArray(190001) { (it % 251).toByte() }; val hash = Crypto.hash(bytes)
            a.savePhoto(PhotoInfo(hash, "original.jpg", "image/jpeg", 100, 100, bytes.size, 1700000000000), bytes, a.state.value.device); a.changeMembership(id, setOf(hash), true)
            val peers = listOf(a, b).mapIndexed { index, library -> executor.submit {
                TrysteroTransport(runtimes[index], library.album(id)!!, library.state.value.device, { true }, {}).use { transport ->
                    val caller = transport.awaitConnection(); val session = PeerSession(transport.stream.input, transport.stream.output, library)
                    if (caller) session.connect(id) else session.accept(id)
                    transport.finish()
                }
            } }
            peers.forEach { it.get(90, TimeUnit.SECONDS) }
            assertArrayEquals(bytes, b.readPhoto(hash)); assertTrue(a.state.value.photos[hash]!!.copies.isNotEmpty())
        } finally { runtimes.forEach { it.close() }; executor.shutdownNow(); server.close(); directory.deleteRecursively() }
    }
}
