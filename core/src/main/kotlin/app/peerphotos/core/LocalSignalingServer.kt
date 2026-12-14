package app.peerphotos.core

import kotlinx.serialization.json.*
import org.java_websocket.WebSocket
import org.java_websocket.WebSocketImpl
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.protocols.Protocol
import org.java_websocket.server.WebSocketServer
import java.io.Closeable
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** In-memory LAN rendezvous only. Peers authenticate all SDP/ICE with the album secret. */
class LocalSignalingServer(address: InetSocketAddress) : Closeable {
    private data class Peer(val socket: WebSocket, val id: String = "lan-${newId()}", var channel: String? = null, var window: Long = System.nanoTime(), var messages: Int = 0)
    private val peers = mutableMapOf<WebSocket, Peer>()
    private val ready = CompletableFuture<Int>()
    @Volatile private var closed = false
    private val server = object : WebSocketServer(address, 1, listOf(Draft_6455(emptyList(), listOf(Protocol("")), 65536))) {
        override fun onStart() { connectionLostTimeout = 30; ready.complete(port) }
        override fun onOpen(socket: WebSocket, handshake: ClientHandshake) = opened(socket, handshake)
        override fun onMessage(socket: WebSocket, text: String) = received(socket, text)
        override fun onMessage(socket: WebSocket, bytes: ByteBuffer) { socket.closeConnection(1003, "Signaling requires text JSON") }
        override fun onClose(socket: WebSocket, code: Int, reason: String, remote: Boolean) = departed(socket)
        override fun onError(socket: WebSocket?, error: Exception) { if (socket == null) ready.completeExceptionally(error) else socket.closeConnection(1011, "Local signaling error") }
    }
    init { require(isLocalIPv4(address.address.hostAddress)) { "Bind local signaling to a private IPv4 interface" }; server.isReuseAddr = true; server.start() }
    fun awaitPort(): Int = ready.get(10, TimeUnit.SECONDS)
    @Synchronized private fun opened(socket: WebSocket, handshake: ClientHandshake) {
        if (closed || peers.size >= 32 || handshake.resourceDescriptor != "/v1" || !isLocalIPv4(socket.remoteSocketAddress.address.hostAddress)) { socket.closeConnection(1008, "Local connection unavailable"); return }
        val peer = Peer(socket); peers[socket] = peer
        send(peer, buildJsonObject { put("type", "welcome"); put("peerId", peer.id); put("maxMessageSize", 65536) })
    }
    private fun send(peer: Peer, message: JsonObject) {
        if (!peer.socket.isOpen) return
        if (((peer.socket as? WebSocketImpl)?.outQueue?.sumOf { it.remaining().toLong() } ?: 0L) > 1024 * 1024) { peer.socket.closeConnection(1009, "Slow signaling receiver"); return }
        runCatching { peer.socket.send(message.toString()) }
    }
    @Synchronized private fun received(socket: WebSocket, text: String) {
        val peer = peers[socket] ?: return
        try {
            require(text.toByteArray(Charsets.UTF_8).size <= 65536)
            val now = System.nanoTime(); if (now - peer.window > TimeUnit.SECONDS.toNanos(1)) { peer.window = now; peer.messages = 0 }
            require(++peer.messages <= 100)
            val message = json.parseToJsonElement(text).jsonObject
            val requestId = message["requestId"]?.jsonPrimitive?.content.orEmpty(); require(requestId.length <= 128)
            when (message["type"]?.jsonPrimitive?.content) {
                "subscribe" -> {
                    require(peer.channel == null)
                    val channel = message.getValue("channel").jsonPrimitive.content
                    require(channel.matches(Regex("[A-Za-z0-9_./-]{1,80}[a-f0-9]{64}")))
                    val others = peers.values.filter { it.channel == channel }; peer.channel = channel
                    send(peer, buildJsonObject { put("type", "ack"); put("requestId", requestId); put("ok", true) })
                    send(peer, presence(channel, others.map { it.id }, emptyList()))
                    others.forEach { send(it, presence(channel, listOf(peer.id), emptyList())) }
                    return
                }
                "publish", "send" -> {
                    val channel = requireNotNull(peer.channel)
                    val envelope = message.getValue("data").jsonObject
                    require(envelope["from"]?.jsonPrimitive?.content == peer.id && envelope["channel"]?.jsonPrimitive?.content == channel)
                    require(envelope["kind"]?.jsonPrimitive?.content in setOf("hello", "offer", "answer", "ice", "busy"))
                    if (message["type"]?.jsonPrimitive?.content == "publish") {
                        require(message["channel"]?.jsonPrimitive?.content == channel && envelope["kind"]?.jsonPrimitive?.content == "hello")
                        peers.values.toList().filter { it !== peer && it.channel == channel }.forEach { send(it, buildJsonObject { put("type", "message"); put("channel", channel); put("from", peer.id); put("data", envelope) }) }
                    } else {
                        val recipient = peers.values.firstOrNull { it.id == message["to"]?.jsonPrimitive?.content && it.channel == channel }
                        if (recipient == null) { send(peer, buildJsonObject { put("type", "error"); put("code", "peer_not_found"); put("requestId", requestId) }); return }
                        send(recipient, buildJsonObject { put("type", "direct"); put("from", peer.id); put("data", envelope) })
                    }
                }
                else -> error("Unsupported signaling operation")
            }
            send(peer, buildJsonObject { put("type", "ack"); put("ok", true); put("requestId", requestId) })
        } catch (_: Exception) { socket.closeConnection(1008, "Invalid local signaling message") }
    }
    @Synchronized private fun departed(socket: WebSocket) {
        val peer = peers.remove(socket) ?: return; val channel = peer.channel ?: return
        peers.values.toList().filter { it.channel == channel }.forEach { send(it, presence(channel, emptyList(), listOf(peer.id))) }
    }
    private fun presence(channel: String, joined: List<String>, left: List<String>) = buildJsonObject {
        put("type", "presence"); put("channel", channel)
        put("joined", JsonArray(joined.map { buildJsonObject { put("peerId", it) } })); put("left", JsonArray(left.map { buildJsonObject { put("peerId", it) } }))
    }
    override fun close() { closed = true; ready.completeExceptionally(java.io.IOException("Local signaling stopped")); server.stop(1000) }
}
