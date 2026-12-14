package app.peerphotos

import app.peerphotos.core.*
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class LocalWifiHost(private val library: Library, private val defaultPort: Int) {
    @Volatile private var server: LocalSignalingServer? = null
    private var address: String? = null
    private var enabled = false
    private var closing = CompletableFuture.completedFuture<Void>(null)
    @Synchronized fun resume() { enabled = true }
    fun configuration(): ManagedConfig {
        synchronized(this) { closing }.get(3, TimeUnit.SECONDS)
        val ip = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("tun") && !it.name.startsWith("ccmni") }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().map { it.hostAddress!! }.firstOrNull { isLocalIPv4(it) && !it.startsWith("127.") }
            ?: error("Connect to local Wi-Fi, Ethernet or a phone hotspot first")
        val active = synchronized(this) {
            check(enabled) { "Local sharing stopped" }
            if (address != ip) { val previous = server; server = null; if (previous != null) Thread { runCatching { previous.close() } }.start() }
            server ?: LocalSignalingServer(InetSocketAddress(ip, defaultPort)).also { server = it; address = ip }
        }
        val port = try { active.awaitPort() } catch (error: Exception) { synchronized(this) { if (server === active) server = null }; runCatching { active.close() }; throw error }
        synchronized(this) { check(enabled && server === active) { "Local sharing stopped" } }
        return ManagedConfig("", signalingUrl = "ws://$ip:$port/v1", localOnly = true, localHostId = library.state.value.device.id)
    }
    @Synchronized fun stop() { enabled = false; val previous = server; server = null; address = null; if (previous != null) closing = CompletableFuture.runAsync { runCatching { previous.close() } } }
}
