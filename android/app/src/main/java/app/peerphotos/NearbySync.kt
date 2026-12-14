package app.peerphotos

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import app.peerphotos.core.PeerSession
import app.peerphotos.core.Relay
import app.peerphotos.core.RelayTransport
import app.peerphotos.core.ManagedSignaling
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class NearbyPeer(val name: String, val service: NsdServiceInfo)
class NearbySync(context: Context, private val library: Library) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val multicast = wifi.createMulticastLock("peerphotos-discovery").apply { setReferenceCounted(false) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rtcFactory = AndroidRtcFactory(context)
    private val mutablePeers = MutableStateFlow<List<NearbyPeer>>(emptyList())
    val peers = mutablePeers.asStateFlow()
    val status = MutableStateFlow("Ready for a direct connection")
    val busy = MutableStateFlow(false)
    private var server: ServerSocket? = null
    private var listenerJob: Job? = null
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val sessionActive = AtomicBoolean(false)
    val automatic = AutomaticSync(library, rtcFactory, { sessionActive.compareAndSet(false, true).also { if (it) busy.value = true } }, { sessionActive.set(false); busy.value = false }, { status.value = it })
    private var serviceName = "PeerPhotos-${library.state.value.device.id.take(8)}"
    private var running = false
    @Volatile private var internet: Closeable? = null
    @Volatile private var internetCancelled = false
    private val registration = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(service: NsdServiceInfo) { serviceName = service.serviceName }
        override fun onRegistrationFailed(service: NsdServiceInfo, code: Int) { status.value = "Local discovery could not start ($code)" }
        override fun onServiceUnregistered(service: NsdServiceInfo) {}
        override fun onUnregistrationFailed(service: NsdServiceInfo, code: Int) {}
    }
    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) { status.value = "Check your Wi-Fi connection ($code)" }
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
        override fun onServiceFound(service: NsdServiceInfo) {
            if (!service.serviceName.startsWith("PeerPhotos-") || service.serviceName.startsWith("PeerPhotos-${library.state.value.device.id.take(8)}")) return
            synchronized(mutablePeers) { mutablePeers.value = (mutablePeers.value.filterNot { it.name == service.serviceName } + NearbyPeer(service.serviceName, service)) }
        }
        override fun onServiceLost(service: NsdServiceInfo) { synchronized(mutablePeers) { mutablePeers.value = mutablePeers.value.filterNot { it.name == service.serviceName } } }
    }
    fun start() {
        if (running) return
        running = true
        automatic.start()
        runCatching {
            multicast.acquire()
            val socket = ServerSocket(0).also { server = it }
            manager.registerService(NsdServiceInfo().apply { serviceName = this@NearbySync.serviceName; serviceType = "_peerphotos._tcp."; port = socket.localPort }, NsdManager.PROTOCOL_DNS_SD, registration)
            manager.discoverServices("_peerphotos._tcp.", NsdManager.PROTOCOL_DNS_SD, discovery)
            listenerJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    val incoming = try { socket.accept() } catch (_: Exception) { break }
                    if (!sessionActive.compareAndSet(false, true)) { incoming.close(); continue }
                    scope.launch { runSession(incoming) { it.accept() } }
                }
            }
        }.onFailure { status.value = it.message ?: "Cannot start nearby sharing" }
    }
    fun stop() {
        running = false
        automatic.stop()
        internetCancelled = true
        runCatching { manager.stopServiceDiscovery(discovery) }; runCatching { manager.unregisterService(registration) }
        server?.close(); server = null; listenerJob?.cancel(); sockets.forEach { runCatching { it.close() } }
        internet?.close()
        if (multicast.isHeld) multicast.release()
        mutablePeers.value = emptyList()
    }
    fun connectInternet(albumId: String) {
        val album = library.album(albumId) ?: return
        if (album.autoSync && (album.webrtc != null || album.relay != null)) { automatic.retry(albumId); return }
        if (album.relay == null && album.webrtc == null) { status.value = "Set up internet sharing for this album first"; return }
        if (!sessionActive.compareAndSet(false, true)) return
        internetCancelled = false
        busy.value = true; status.value = "Connecting for internet sync…"
        scope.launch {
            try {
                if (album.webrtc != null) ManagedSignaling(album, library.state.value.device, rtcFactory, { status.value = it }).use { transport ->
                    internet = transport
                    if (!running || internetCancelled) throw java.io.IOException("Sync cancelled")
                    val client = transport.awaitConnection()
                    val session = PeerSession(transport.stream.input, transport.stream.output, library) { progress -> status.value = "${transport.path} · ${progress.message} · ${progress.sent} sent, ${progress.received} received" }
                    if (client) session.connect(albumId) else session.accept(expectedAlbumId = albumId)
                    transport.finish()
                } else RelayTransport(requireNotNull(album.relay)).use { transport ->
                    internet = transport
                    if (!running || internetCancelled) throw java.io.IOException("Sync cancelled")
                    transport.awaitOpen()
                    val client = Relay.join(transport.input, transport.output, album, library.state.value.device) {
                        status.value = "Waiting for an album member. Tap Internet sync on their phone too."
                    }
                    transport.readTimeoutSeconds = 60
                    val session = PeerSession(transport.input, transport.output, library) { progress -> status.value = "Internet · ${progress.message} · ${progress.sent} sent, ${progress.received} received" }
                    if (client) session.connect(albumId) else session.accept(expectedAlbumId = albumId)
                }
            } catch (error: Exception) { status.value = "${error.message ?: "Internet sync interrupted"}. Saved photos are kept; reconnect to finish." }
            finally { internet = null; sessionActive.set(false); busy.value = false }
        }
    }
    fun cancelSync() { automatic.pauseActive(); internetCancelled = true; internet?.close(); sockets.forEach { runCatching { it.close() } } }
    @Suppress("DEPRECATION")
    fun connect(peer: NearbyPeer, albumId: String) {
        if (!sessionActive.compareAndSet(false, true)) return
        busy.value = true; status.value = "Finding ${peer.name}…"
        manager.resolveService(peer.service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(service: NsdServiceInfo, code: Int) { sessionActive.set(false); busy.value = false; status.value = "Could not reach this device. Try again ($code)." }
            override fun onServiceResolved(service: NsdServiceInfo) {
                if (!running) { sessionActive.set(false); busy.value = false; return }
                scope.launch {
                    val socket = Socket()
                    try {
                        sockets.add(socket)
                        socket.connect(InetSocketAddress(service.host, service.port), 10000)
                        runSession(socket) { it.connect(albumId) }
                    } catch (error: Exception) {
                        status.value = error.message ?: "Connection failed"; socket.close(); sockets.remove(socket); sessionActive.set(false); busy.value = false
                    }
                }
            }
        })
    }
    private fun runSession(socket: Socket, action: (PeerSession) -> Unit) {
        sockets.add(socket); busy.value = true
        try {
            socket.use { action(PeerSession(it, library) { progress -> status.value = "${progress.message} · ${progress.sent} sent, ${progress.received} received" }) }
        } catch (error: Exception) { status.value = "${error.message ?: "Connection interrupted"}. Reconnect to retry; saved photos are kept." }
        finally { sockets.remove(socket); sessionActive.set(false); busy.value = false }
    }
}
