package app.peerphotos.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.URI

@Serializable data class RelayConfig(val url: String, val accessToken: String) {
    fun validate() {
        require(url.length <= 2048 && accessToken.length in 16..256 && accessToken.all { it in '!'..'~' }) { "Enter the relay's access token (16–256 characters)" }
        val endpoint = URI(url)
        require(endpoint.scheme == "wss" && !endpoint.host.isNullOrBlank() && endpoint.rawUserInfo == null && endpoint.rawQuery == null && endpoint.rawFragment == null && endpoint.path == "/ws" && (endpoint.port == -1 || endpoint.port in 1..65535)) { "Use a secure relay address such as wss://relay.example.com/ws" }
    }
}
@Serializable private data class RelayJoin(val type: String = "join", val version: Int = 1, val room: String, val deviceId: String)
@Serializable private data class RelayReply(val type: String, val role: String? = null)

object Relay {
    fun room(album: Album): String = Crypto.hmac(album.secret.unhex(), "peerphotos-relay-v1|${album.state.id}".toByteArray(Charsets.UTF_8)).hex()
    fun join(input: DataInputStream, output: DataOutputStream, album: Album, device: Device, waiting: () -> Unit): Boolean {
        val bytes = json.encodeToString(RelayJoin(room = room(album), deviceId = device.id)).toByteArray(Charsets.UTF_8)
        output.writeInt(bytes.size); output.write(bytes); output.flush()
        fun reply(): RelayReply {
            val count = input.readInt(); require(count in 1..4096) { "Invalid relay response" }
            val payload = ByteArray(count); input.readFully(payload)
            return json.decodeFromString(payload.toString(Charsets.UTF_8))
        }
        var message = reply()
        if (message.type == "waiting") { waiting(); message = reply() }
        require(message.type == "paired" && message.role in setOf("client", "server")) { "Could not pair with another album member" }
        return message.role == "client"
    }
}
