package app.peerphotos.core

import kotlinx.serialization.Serializable

@Serializable data class SignalEnvelope(
    val version: Int = 1, val channel: String, val from: String, val to: String,
    val session: String, val kind: String, val sequence: Long, val payload: String, val mac: String = "",
)
object SignalCodec {
    fun channel(album: Album, prefix: String): String = prefix + Crypto.hmac(album.secret.unhex(), "peerphotos-webrtc-room-v1|${album.state.id}".toByteArray(Charsets.UTF_8)).hex()
    fun signingBytes(signal: SignalEnvelope): ByteArray {
        val values = listOf(signal.channel, signal.from, signal.to, signal.session, signal.kind, signal.sequence.toString(), signal.payload)
        return "peerphotos-signal-v1\n".toByteArray() + values.fold(ByteArray(0)) { acc, value -> val bytes = value.toByteArray(Charsets.UTF_8); acc + "${bytes.size}:".toByteArray() + bytes }
    }
    fun sign(signal: SignalEnvelope, secret: String) = signal.copy(mac = Crypto.hmac(secret.unhex(), signingBytes(signal)).hex())
    fun verify(signal: SignalEnvelope, secret: String, channel: String, sender: String, recipient: String): Boolean = runCatching {
        require(signal.version == 1 && signal.channel == channel && signal.from == sender)
        requirePeerId(signal.from)
        require(signal.to == recipient || (signal.kind == "hello" && signal.to == "*"))
        requireId(signal.session); require(signal.sequence in 1..9_007_199_254_740_990)
        require(signal.kind in setOf("hello", "offer", "answer", "ice", "busy"))
        require(signal.payload.toByteArray(Charsets.UTF_8).size <= 48000)
        requireHash(signal.mac)
        Crypto.equalHex(signal.mac, Crypto.hmac(secret.unhex(), signingBytes(signal)).hex())
    }.getOrDefault(false)
    fun requirePeerId(id: String) = require(id.matches(Regex("[!-~]{1,128}"))) { "Invalid signaling peer ID" }
}
