package app.peerphotos.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

@Serializable data class RtcCandidate(val candidate: String, val sdpMid: String? = null, val sdpMLineIndex: Int = 0) {
    fun validate() { require(candidate.length in 1..4096 && sdpMLineIndex in 0..64 && (sdpMid == null || sdpMid.length <= 64)) }
}
interface RtcEvents {
    fun ice(candidate: RtcCandidate)
    fun opened(path: String)
    fun bytes(bytes: ByteArray)
    fun text(value: String)
    fun ended(message: String)
}
interface RtcEndpoint : Closeable {
    fun offer(): String
    fun answer(): String
    fun remoteDescription(kind: String, sdp: String)
    fun candidate(value: RtcCandidate)
    fun send(bytes: ByteArray)
    fun text(value: String)
}
fun interface RtcFactory { fun create(servers: List<IceServer>, forceRelay: Boolean, initiator: Boolean, events: RtcEvents): RtcEndpoint }

/** Metered's documented JSON WebSocket protocol, independent of the RTC SDK. */
class ManagedSignaling(
    private val album: Album, private val device: Device, private val factory: RtcFactory,
    private val progress: (String) -> Unit,
    private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).pingInterval(25, TimeUnit.SECONDS).build(),
) : Closeable {
    private val config = requireNotNull(album.webrtc).also { it.validate() }
    private val channel = SignalCodec.channel(album, config.channelPrefix)
    private val instance = newId()
    private val executor = Executors.newSingleThreadExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val closed = AtomicBoolean(false)
    private val connected = CompletableFuture<Boolean>()
    private val finishAck = CountDownLatch(1)
    private val initialized = CountDownLatch(1)
    private val sequenceByPeer = mutableMapOf<String, Long>()
    private val roster = mutableSetOf<String>()
    @Volatile private var localId = ""
    private var remoteId: String? = null
    private var session: String? = null
    private var initiator = false
    private var sequence = 0L
    private var subscribed = false
    private var servers: List<IceServer> = emptyList()
    @Volatile private var peer: RtcEndpoint? = null
    @Volatile private var dataOpen = false
    @Volatile var path = "WebRTC"; private set
    private var localSdpSent = false
    private var remoteSdpSet = false
    private val localIce = mutableListOf<RtcCandidate>()
    private val remoteIce = mutableListOf<RtcCandidate>()
    val stream = PeerByteStream { bytes -> (peer ?: throw IOException("WebRTC is not connected")).send(bytes) }
    private val socket: WebSocket

    init {
        val endpoint = config.signalingUrl.replaceFirst("wss://", "https://").replaceFirst("ws://", "http://").toHttpUrl().newBuilder().apply { if (!config.localOnly) addQueryParameter("key", config.publishableKey) }.build()
        socket = client.newWebSocket(Request.Builder().url(endpoint).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { post { require(text.toByteArray(Charsets.UTF_8).size <= 65536); handle(json.parseToJsonElement(text).jsonObject) } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { post { if (!dataOpen) fail(if (config.localOnly) "Local signaling unavailable. Keep the host app open on the same Wi-Fi, or join a fresh local invitation." else if (response?.code == 401) "Metered rejected the signaling publishable key" else "Managed signaling connection failed. Check the publishable key and network.") }; response?.close() }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, ""); post { if (!dataOpen) fail("Signaling closed before WebRTC connected. Check the key's permissions and quota.") } }
        })
        timer.schedule({ if (localId.isEmpty()) fail("Signaling timed out. Check the Metered publishable key and network.") }, 20, TimeUnit.SECONDS)
        initialized.countDown()
    }
    fun awaitConnection(): Boolean = try { connected.get(330, TimeUnit.SECONDS) } catch (error: ExecutionException) { throw (error.cause ?: error) } catch (_: TimeoutException) { fail("No album member is available yet. Keep the other app open."); throw IOException("No album member is available yet") }
    fun finish() { if (!closed.get() && dataOpen) runCatching { peer?.text(RTC_FINISH); finishAck.await(3, TimeUnit.SECONDS) } }
    private fun post(action: () -> Unit) {
        if (closed.get()) return
        try { executor.execute { initialized.await(); if (!closed.get()) try { action() } catch (error: Exception) { fail(error.message ?: "Invalid signaling message") } } } catch (_: RejectedExecutionException) {}
    }
    private fun send(message: JsonObject) {
        val text = message.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= 65536) { "Signaling message exceeds the provider limit" }
        if (!socket.send(text)) throw IOException("Signaling connection is closed")
    }
    private fun signal(kind: String, to: String, sessionId: String, payload: JsonObject) {
        val envelope = SignalCodec.sign(SignalEnvelope(channel = channel, from = localId, to = to, session = sessionId, kind = kind, sequence = ++sequence, payload = payload.toString()), album.secret)
        send(buildJsonObject {
            put("type", if (to == "*") "publish" else "send")
            if (to == "*") put("channel", channel) else put("to", to)
            put("data", json.encodeToJsonElement(envelope)); put("requestId", "sig-$sequence")
        })
    }
    private fun hello() { if (subscribed) signal("hello", "*", instance, buildJsonObject { put("deviceId", device.id) }) }
    private fun handle(message: JsonObject) {
        when (message["type"]?.jsonPrimitive?.content) {
            "welcome" -> {
                require(localId.isEmpty())
                localId = message.getValue("peerId").jsonPrimitive.content; SignalCodec.requirePeerId(localId)
                servers = config.resolvedIce(message)
                send(buildJsonObject { put("type", "subscribe"); put("channel", channel); put("requestId", "subscribe") })
                progress(if (config.localOnly) "Waiting for an album member on local Wi-Fi" else "Waiting for an album member on Metered. Keep the other app open.")
            }
            "ack" -> if (message["requestId"]?.jsonPrimitive?.content == "subscribe") { subscribed = true; hello() }
            "error" -> if (!dataOpen) fail(when (message["code"]?.jsonPrimitive?.content) {
                "channel_not_authorized" -> "Allow ${config.channelPrefix}* in the Metered key's channel patterns"
                "action_not_permitted" -> "Enable Publish, Subscribe, Presence and Send on the Metered publishable key"
                "peer_not_found" -> "The other device went offline. Reconnect on both devices."
                else -> "Metered signaling rejected the request. Check key permissions and usage limits."
            })
            "presence" -> {
                if (message["channel"]?.jsonPrimitive?.content != channel) return
                val joined = message["joined"]?.jsonArray ?: JsonArray(emptyList())
                require(joined.size <= 64)
                joined.forEach { entry -> val id = entry.jsonObject.getValue("peerId").jsonPrimitive.content; SignalCodec.requirePeerId(id); if (id != localId) roster.add(id) }
                require(roster.size <= 64) { "Too many members are trying to sync this album at once" }
                (message["left"]?.jsonArray ?: JsonArray(emptyList())).forEach { entry ->
                    val id = entry.jsonObject.getValue("peerId").jsonPrimitive.content; roster.remove(id)
                    if (id == remoteId && !dataOpen) fail("The other device left. Reconnect on both devices.")
                }
                if (joined.isNotEmpty()) hello()
            }
            "message", "direct" -> {
                if (localId.isEmpty()) return
                val broadcast = message["type"]?.jsonPrimitive?.content == "message"
                if (broadcast && message["channel"]?.jsonPrimitive?.content != channel) return
                val from = message["from"]?.jsonPrimitive?.content ?: return
                if (from == localId) return
                val envelope = runCatching { json.decodeFromJsonElement<SignalEnvelope>(message.getValue("data")) }.getOrNull() ?: return
                if (!SignalCodec.verify(envelope, album.secret, channel, from, localId)) return
                if ((envelope.kind == "hello") != broadcast) return
                if (envelope.sequence <= (sequenceByPeer[from] ?: 0)) return
                if (sequenceByPeer.size >= 64 && from !in sequenceByPeer) return
                sequenceByPeer[from] = envelope.sequence
                incoming(envelope)
            }
            "going_away" -> if (!dataOpen) fail("Signaling is restarting. Try again in a moment.")
        }
    }
    private fun incoming(envelope: SignalEnvelope) {
        val payload = json.parseToJsonElement(envelope.payload).jsonObject
        when (envelope.kind) {
            "hello" -> {
                val id = payload.getValue("deviceId").jsonPrimitive.content; requireId(id)
                if (id == device.id || remoteId != null || localId >= envelope.from) return
                setup(envelope.from, newId(), true)
                val sdp = peer!!.offer(); sendSdp("offer", sdp)
            }
            "offer" -> {
                if (envelope.from >= localId) return
                if (remoteId != null) { if (remoteId != envelope.from || session != envelope.session) signal("busy", envelope.from, envelope.session, buildJsonObject {}); return }
                setup(envelope.from, envelope.session, false)
                peer!!.remoteDescription("offer", sdp(payload)); remoteSdpSet = true; flushRemoteIce()
                sendSdp("answer", peer!!.answer())
            }
            "answer" -> {
                if (remoteId != envelope.from || session != envelope.session || !initiator || remoteSdpSet) return
                peer!!.remoteDescription("answer", sdp(payload)); remoteSdpSet = true; flushRemoteIce()
            }
            "ice" -> {
                if (remoteId != envelope.from || session != envelope.session) return
                val candidate = json.decodeFromJsonElement<RtcCandidate>(payload); candidate.validate()
                if (config.localOnly && !isLocalIce(candidate.candidate)) return
                if (remoteSdpSet) peer!!.candidate(candidate) else { require(remoteIce.size < 256); remoteIce.add(candidate) }
            }
            "busy" -> if (remoteId == envelope.from && session == envelope.session && !dataOpen) fail("That member is already syncing. Try again when their sync finishes.")
        }
    }
    private fun sdp(payload: JsonObject): String = payload.getValue("sdp").jsonPrimitive.content.also { value -> require(value.length in 10..48000); if (config.localOnly) require(value.lineSequence().filter { it.startsWith("a=candidate:") }.all { isLocalIce(it.removePrefix("a=")) }) { "Offline Wi-Fi requires local ICE candidates" } }
    private fun sendSdp(kind: String, sdp: String) {
        require(sdp.length in 10..48000)
        signal(kind, remoteId!!, session!!, buildJsonObject { put("sdp", sdp) }); localSdpSent = true
        localIce.forEach { sendIce(it) }; localIce.clear()
    }
    private fun sendIce(candidate: RtcCandidate) { signal("ice", remoteId!!, session!!, json.encodeToJsonElement(candidate).jsonObject) }
    private fun flushRemoteIce() { remoteIce.forEach { peer!!.candidate(it) }; remoteIce.clear() }
    private fun setup(remote: String, id: String, caller: Boolean) {
        remoteId = remote; session = id; initiator = caller
        progress(if (config.localOnly) "Connecting directly over local Wi-Fi…" else "Finding a direct WebRTC path, with TURN fallback…")
        peer = factory.create(servers, config.forceRelay, caller, object : RtcEvents {
            override fun ice(candidate: RtcCandidate) { post { candidate.validate(); if (config.localOnly && !isLocalIce(candidate.candidate)) return@post; if (localSdpSent) sendIce(candidate) else { require(localIce.size < 256); localIce.add(candidate) } } }
            override fun opened(path: String) { if (!closed.get()) { dataOpen = true; this@ManagedSignaling.path = path; connected.complete(caller) } }
            override fun bytes(bytes: ByteArray) { stream.receive(bytes) }
            override fun text(value: String) {
                when (value) {
                    RTC_FINISH -> post { peer?.text(RTC_FINISH_ACK) }
                    RTC_FINISH_ACK -> finishAck.countDown()
                    else -> fail("Unexpected WebRTC control message")
                }
            }
            override fun ended(message: String) { stream.end(IOException(message)); if (!dataOpen) fail(message) }
        })
        timer.schedule({ if (!dataOpen) fail("WebRTC could not connect. Check TURN URLs, username, credential and the network, then retry.") }, 60, TimeUnit.SECONDS)
    }
    private fun fail(message: String) {
        if (closed.get()) return
        val error = IOException(message); stream.end(error); connected.completeExceptionally(error)
        closeResources()
    }
    override fun close() { stream.abort(); connected.completeExceptionally(IOException("Sync cancelled")); closeResources() }
    private fun closeResources() {
        if (!closed.compareAndSet(false, true)) return
        finishAck.countDown()
        socket.close(1000, ""); timer.shutdownNow()
        try { executor.execute { runCatching { peer?.close() }; peer = null }; executor.shutdown() } catch (_: RejectedExecutionException) {}
        client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
    }
}
