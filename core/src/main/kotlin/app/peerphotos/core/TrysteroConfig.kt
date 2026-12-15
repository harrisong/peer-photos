package app.peerphotos.core

import kotlinx.serialization.Serializable
import java.net.URI

@Serializable data class TrysteroConfig(
    val strategy: String = "nostr", val relayUrls: List<String> = emptyList(),
    val iceServers: List<IceServer> = listOf(IceServer(listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"))),
    val forceRelay: Boolean = false, val localOnly: Boolean = false,
) {
    fun validate() {
        require(strategy in listOf("nostr", "ws-relay") && relayUrls.size <= 8)
        require(strategy != "ws-relay" || relayUrls.isNotEmpty()) { "A self-hosted Trystero room needs a relay URL" }
        require(!localOnly || (strategy == "ws-relay" && iceServers.isEmpty() && !forceRelay)) { "Offline Trystero uses only a local relay and no ICE services" }
        relayUrls.forEach { value ->
            val url = URI(value)
            require(value.length <= 2048 && !url.host.isNullOrEmpty() && url.userInfo == null && url.query == null && url.fragment == null && (url.port == -1 || url.port in 1..65535)) { "Invalid Trystero relay URL" }
            require(if (localOnly) url.scheme == "ws" && isLocalIPv4(url.host) else url.scheme == "wss") { "Use a secure relay, or a private IPv4 relay in offline mode" }
        }
        require(iceServers.size <= 16); iceServers.forEach { it.validate() }
        require(!forceRelay || iceServers.any { it.hasTurn() }) { "Force TURN needs TURN credentials" }
    }
}
