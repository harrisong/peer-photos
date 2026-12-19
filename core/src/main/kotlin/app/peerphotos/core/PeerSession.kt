package app.peerphotos.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket

@Serializable private data class Hello(val version: Int = 1, val albumId: String, val nonce: String)
@Serializable private data class Challenge(val nonce: String, val proof: String)
@Serializable private data class Proof(val proof: String)

// One framed, encrypted data record fits in a 64 KiB Trystero bridge write.
internal const val PHOTO_CHUNK_BYTES = 65536 - 4 - 16 - 1 // length, GCM tag, record type

class PeerSession(private val input: DataInputStream, private val output: DataOutputStream, private val repository: SyncRepository, private val progress: (SyncProgress) -> Unit = {}) {
    constructor(socket: Socket, repository: SyncRepository, progress: (SyncProgress) -> Unit = {}) : this(
        DataInputStream(socket.getInputStream().buffered()), DataOutputStream(socket.getOutputStream().buffered()), repository, progress
    ) { socket.soTimeout = 60000; socket.tcpNoDelay = true }
    private lateinit var sendKey: ByteArray
    private lateinit var receiveKey: ByteArray
    private var sendSequence = 0L
    private var receiveSequence = 0L
    private var sent = 0
    private var received = 0

    var onTransferPercent: (Int) -> Unit = {}
    private var plannedBytes = 0L
    private var transferredBytes = 0L
    private var lastPercent = -1
    private fun plan(local: Inventory, remote: Inventory, merged: AlbumState) {
        val active = merged.activeIds()
        fun missing(from: Inventory, at: Inventory): Long {
            val existing = at.photos.mapTo(hashSetOf()) { it.id }
            return from.photos.filter { it.id in active && it.id !in existing }.sumOf { it.size.toLong() }
        }
        plannedBytes = missing(local, remote) + missing(remote, local)
        advance(0)
    }
    private fun advance(bytes: Int) {
        transferredBytes += bytes
        if (plannedBytes == 0L) return
        val percent = (100 * transferredBytes / plannedBytes).coerceAtMost(100).toInt()
        if (lastPercent != percent) { lastPercent = percent; onTransferPercent(percent) }
    }

    fun connect(albumId: String) {
        val album = repository.album(albumId) ?: error("Join this album first")
        val clientNonce = Crypto.randomHex(16)
        writeRaw(json.encodeToString(Hello(albumId = albumId, nonce = clientNonce)).toByteArray())
        val challenge = json.decodeFromString<Challenge>(readRaw(4096).toString(Charsets.UTF_8))
        requireNonce(challenge.nonce)
        require(Crypto.equalHex(challenge.proof, Crypto.proof(album.secret, "server", albumId, clientNonce, challenge.nonce))) { "This device has a different album invitation" }
        writeRaw(json.encodeToString(Proof(Crypto.proof(album.secret, "client", albumId, clientNonce, challenge.nonce))).toByteArray())
        keys(album.secret, clientNonce, challenge.nonce, true)
        val local = repository.inventory(albumId)
        send(Message("inventory", inventory = local))
        val remote = expectInventory(albumId)
        val merged = repository.mergeInventory(remote)
        plan(local, remote, merged)
        pull(remote, merged)
        send(Message("turn"))
        serve(local, remote.device, "done")
        send(Message("done"))
        progress(SyncProgress("Up to date with ${remote.device.name}", sent, received))
    }

    fun accept(expectedAlbumId: String? = null, authenticated: (String) -> Unit = {}) {
        val hello = json.decodeFromString<Hello>(readRaw(4096).toString(Charsets.UTF_8))
        require(hello.version == 1); requireId(hello.albumId); requireNonce(hello.nonce)
        require(expectedAlbumId == null || hello.albumId == expectedAlbumId) { "Relay connected a different album" }
        val album = repository.album(hello.albumId) ?: error("This device has not joined that album")
        val serverNonce = Crypto.randomHex(16)
        writeRaw(json.encodeToString(Challenge(serverNonce, Crypto.proof(album.secret, "server", hello.albumId, hello.nonce, serverNonce))).toByteArray())
        val proof = json.decodeFromString<Proof>(readRaw(4096).toString(Charsets.UTF_8))
        require(Crypto.equalHex(proof.proof, Crypto.proof(album.secret, "client", hello.albumId, hello.nonce, serverNonce))) { "Album authentication failed" }
        authenticated(hello.albumId)
        keys(album.secret, hello.nonce, serverNonce, false)
        val remote = expectInventory(hello.albumId)
        val merged = repository.mergeInventory(remote)
        val local = repository.inventory(hello.albumId)
        plan(local, remote, merged)
        send(Message("inventory", inventory = local))
        serve(local, remote.device, "turn")
        pull(remote, merged)
        send(Message("done"))
        require(readMessage().type == "done")
        progress(SyncProgress("Up to date with ${remote.device.name}", sent, received))
    }
    private fun keys(secret: String, clientNonce: String, serverNonce: String, client: Boolean) {
        sendKey = Crypto.sessionKey(secret, clientNonce, serverNonce, if (client) "client-to-server" else "server-to-client")
        receiveKey = Crypto.sessionKey(secret, clientNonce, serverNonce, if (client) "server-to-client" else "client-to-server")
    }
    private fun expectInventory(albumId: String): Inventory {
        val message = readMessage()
        require(message.type == "inventory")
        val inventory = requireNotNull(message.inventory)
        inventory.validate(); require(inventory.album.id == albumId); require(inventory.device.id != repository.inventory(albumId).device.id) { "Cannot sync with this same device" }
        require(SHARED_DELETE_CAPABILITY in inventory.capabilities || (inventory.album.purgedIds().isEmpty() && repository.album(albumId)?.state?.purgedIds().isNullOrEmpty())) { "Update the other device to support shared deletions" }
        return inventory
    }
    private fun pull(remote: Inventory, merged: AlbumState) {
        val active = merged.activeIds()
        val observed = mutableListOf<String>()
        remote.photos.filter { it.id in active }.forEach { info ->
            if (repository.album(remote.album.id)?.state?.entries?.get(info.id)?.purged == true) return@forEach
            if (repository.hasSharedPhoto(remote.album.id, info.id)) { observed.add(info.id); return@forEach }
            progress(SyncProgress("Receiving ${info.fileName}", sent, received))
            send(Message("get", id = info.id))
            val start = readMessage(); require(start.type == "start" && start.id == info.id)
            val bytes = ByteArray(info.size)
            var offset = 0
            while (offset < info.size) {
                val chunk = readEncrypted(65536 + 17)
                require(chunk.isNotEmpty() && chunk[0] == 2.toByte() && chunk.size > 1 && offset + chunk.size - 1 <= info.size) { "Invalid photo chunk" }
                chunk.copyInto(bytes, offset, 1); offset += chunk.size - 1; advance(chunk.size - 1)
            }
            val end = readMessage(); require(end.type == "end" && end.id == info.id)
            require(Crypto.hash(bytes) == info.id) { "Photo integrity check failed" }
            repository.saveSharedPhoto(remote.album.id, info, bytes, remote.device)
            received++; send(Message("ack", id = info.id))
        }
        if (observed.isNotEmpty()) repository.recordCopies(observed, remote.device)
    }
    private fun serve(local: Inventory, peer: Device, terminal: String) {
        val available = local.photos.associateBy { it.id }
        val served = mutableSetOf<String>()
        while (true) {
            val request = readMessage()
            if (request.type == terminal) return
            require(request.type == "get")
            val id = requireNotNull(request.id)
            require(served.add(id) && id in available && repository.album(local.album.id)?.state?.entries?.get(id)?.present == true) { "Photo is outside the shared album" }
            val info = available.getValue(id)
            val bytes = repository.readPhoto(id)
            require(bytes.size == info.size && Crypto.hash(bytes) == id) { "A local original is damaged" }
            progress(SyncProgress("Sending ${info.fileName}", sent, received))
            send(Message("start", id = id))
            var offset = 0
            while (offset < bytes.size) {
                require(repository.album(local.album.id)?.state?.entries?.get(id)?.purged == false) { "This item was deleted from the shared album" }
                val end = minOf(offset + PHOTO_CHUNK_BYTES, bytes.size)
                val record = ByteArray(end - offset + 1); record[0] = 2
                bytes.copyInto(record, 1, offset, end)
                writeEncrypted(record); advance(end - offset); offset = end
            }
            send(Message("end", id = id))
            val ack = readMessage(); require(ack.type == "ack" && ack.id == id)
            repository.recordCopy(id, peer); sent++
        }
    }
    private fun send(message: Message) = writeEncrypted(byteArrayOf(1) + json.encodeToString(message).toByteArray(Charsets.UTF_8))
    private fun readMessage(): Message {
        val bytes = readEncrypted(8 * 1024 * 1024)
        require(bytes.isNotEmpty() && bytes[0] == 1.toByte()) { "Expected a control message" }
        return json.decodeFromString(bytes.copyOfRange(1, bytes.size).toString(Charsets.UTF_8))
    }
    private fun writeEncrypted(plain: ByteArray) { require(sendSequence < Long.MAX_VALUE); writeRaw(Crypto.seal(sendKey, sendSequence++, plain)) }
    private fun readEncrypted(max: Int): ByteArray { require(receiveSequence < Long.MAX_VALUE); return Crypto.open(receiveKey, receiveSequence++, readRaw(max)) }
    private fun writeRaw(bytes: ByteArray) { require(bytes.size in 1..8 * 1024 * 1024); output.writeInt(bytes.size); output.write(bytes); output.flush() }
    private fun readRaw(max: Int): ByteArray { val count = input.readInt(); require(count in 1..max) { "Invalid frame length" }; return ByteArray(count).also { input.readFully(it) } }
    private fun requireNonce(nonce: String) = require(nonce.matches(Regex("[a-f0-9]{32}"))) { "Invalid handshake nonce" }
}
