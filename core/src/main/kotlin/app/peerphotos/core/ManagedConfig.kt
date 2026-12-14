package app.peerphotos.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.net.URI

@Serializable data class IceServer(val urls: List<String>, val username: String? = null, val credential: String? = null) {
    fun validate() {
        require(urls.size in 1..8) { "Each ICE server needs 1–8 URLs" }
        urls.forEach { url ->
            require(url.length <= 2048 && url.matches(Regex("^(stun|stuns|turn|turns):([A-Za-z0-9.-]+|\\[[0-9A-Fa-f:.]+\\])(:[0-9]{1,5})?(\\?transport=(udp|tcp))?$"))) { "Use stun:, turn:, or turns: URLs, not a WebSocket address" }
            val authority = url.substringAfter(':').substringBefore('?')
            val port = if (authority.startsWith('[')) authority.substringAfter(']', "").removePrefix(":") else if (authority.contains(':')) authority.substringAfterLast(':') else ""
            require(port.isEmpty() || port.toIntOrNull() in 1..65535) { "Invalid ICE server port" }
        }
        require(username == null || (username.length <= 256 && username.none { it < ' ' }))
        require(credential == null || (credential.length <= 512 && credential.none { it < ' ' }))
        if (hasTurn()) require(!username.isNullOrEmpty() && !credential.isNullOrEmpty()) { "TURN URLs need a username and credential" }
    }
    fun hasTurn() = urls.any { it.startsWith("turn:") || it.startsWith("turns:") }
}

@Serializable data class ManagedConfig(
    val publishableKey: String,
    val iceServers: List<IceServer> = emptyList(),
    val signalingUrl: String = "wss://rms.metered.ca/v1",
    val channelPrefix: String = "peerphotos-",
    val forceRelay: Boolean = false,
) {
    fun validate() {
        require(publishableKey.matches(Regex("pk_live_[A-Za-z0-9_-]{8,256}"))) { "Use a Metered Realtime publishable key (pk_live_), not a TURN API key or secret key" }
        val endpoint = URI(signalingUrl)
        require(signalingUrl.length <= 2048 && endpoint.scheme == "wss" && !endpoint.host.isNullOrBlank() && endpoint.rawUserInfo == null && endpoint.rawQuery == null && endpoint.rawFragment == null && endpoint.path == "/v1" && (endpoint.port == -1 || endpoint.port in 1..65535)) { "Use a secure signaling URL ending in /v1" }
        require(channelPrefix.matches(Regex("[A-Za-z0-9_./-]{1,80}"))) { "Channel prefix must contain letters, digits, dots, slashes, underscores or hyphens" }
        require(iceServers.size <= 16); iceServers.forEach { it.validate() }
    }
    fun resolvedIce(welcome: JsonObject): List<IceServer> {
        val servers = if (iceServers.isNotEmpty()) iceServers else parseIceServers(welcome["metadata"]?.jsonObject?.get("iceServers"))
        require(servers.any { it.hasTurn() }) { "No TURN credentials were supplied. Paste the provider's ICE JSON or enable automatic TURN for your Metered account" }
        return servers
    }
}

fun parseIceServers(text: String): List<IceServer> = if (text.isBlank()) emptyList() else {
    require(text.length <= 24000) { "ICE configuration is too large" }
    parseIceServers(json.parseToJsonElement(text))
}
fun parseIceServers(value: JsonElement?): List<IceServer> {
    if (value == null || value == JsonNull) return emptyList()
    val root = if (value is JsonObject && value.containsKey("iceServers")) value["iceServers"]!! else value
    val entries = if (root is JsonArray) root else JsonArray(listOf(root))
    require(entries.size <= 16) { "Use at most 16 ICE servers" }
    return entries.map { entry ->
        val obj = entry.jsonObject
        val raw = obj["urls"] ?: error("Each ICE server needs urls")
        val urls = if (raw is JsonArray) raw.map { require(it is JsonPrimitive && it.isString); it.content } else { require(raw is JsonPrimitive && raw.isString); listOf(raw.content) }
        fun optional(name: String): String? { val v = obj[name]; if (v == null || v == JsonNull) return null; require(v is JsonPrimitive && v.isString); return v.content }
        IceServer(urls, optional("username"), optional("credential")).also { it.validate() }
    }
}
