package app.peerphotos

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import app.peerphotos.core.PeerSession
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
    private val trystero = TrysteroRuntime(context)
    private val localHost = LocalWifiHost(library, if (context.packageName.endsWith(".synctest")) 48489 else 48488)
    private val mutablePeers = MutableStateFlow<List<NearbyPeer>>(emptyList())
    val peers = mutablePeers.asStateFlow()
    val status = MutableStateFlow("Ready for a direct connection")
    val busy = MutableStateFlow(false)
    private var server: ServerSocket? = null
    private var nearbyJob: Job? = null
    private var listenerJob: Job? = null
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val sessionActive = AtomicBoolean(false)
    val automatic = AutomaticSync(library, rtcFactory, { sessionActive.compareAndSet(false, true).also { if (it) busy.value = true } }, { sessionActive.set(false); busy.value = false }, {}, trystero = trystero)
    private var serviceName = "PeerPhotos-${library.state.value.device.id.take(8)}"
    @Volatile private var running = false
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
        trystero.resume()
        localHost.resume()
        scope.launch {
            try {
                val catalog = library.state.value
                if (catalog.internet?.webrtc?.localHostId == catalog.device.id || catalog.albums.values.any { it.webrtc?.localHostId == catalog.device.id }) library.refreshLocalHost(localHost.configuration())
            } catch (error: Exception) { status.value = error.message ?: "Local Wi-Fi sharing unavailable" }
            synchronized(this@NearbySync) { if (running) automatic.start() }
        }
        runCatching {
            multicast.acquire()
            val socket = ServerSocket(0).also { server = it }
            manager.registerService(NsdServiceInfo().apply { serviceName = this@NearbySync.serviceName; serviceType = "_peerphotos._tcp."; port = socket.localPort }, NsdManager.PROTOCOL_DNS_SD, registration)
            manager.discoverServices("_peerphotos._tcp.", NsdManager.PROTOCOL_DNS_SD, discovery)
            nearbyJob = scope.launch {
                val lastAttempt = mutableMapOf<Pair<String, String>, Long>()
                while (isActive) {
                    val peersByName = peers.value.associateBy { it.name }
                    val candidates = peersByName.keys.flatMap { name -> library.state.value.albums.keys.map { name to it } }
                    lastAttempt.keys.retainAll(candidates.toSet())
                    val next = candidates.minByOrNull { lastAttempt[it] ?: 0L }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (next != null && (next !in lastAttempt || now - lastAttempt.getValue(next) >= 30_000)) {
                        if (connect(peersByName.getValue(next.first), next.second)) lastAttempt[next] = now
                    }
                    // Jitter keeps two discovering devices from repeatedly dialing each other together.
                    delay(kotlin.random.Random.nextLong(1000, 2500))
                }
            }
            listenerJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    val incoming = try { socket.accept() } catch (_: Exception) { break }
                    if (!sessionActive.compareAndSet(false, true)) { incoming.close(); continue }
                    scope.launch { runSession(incoming, null) }
                }
            }
        }.onFailure { status.value = it.message ?: "Cannot start nearby sharing" }
    }
    @Synchronized fun stop() {
        running = false
        nearbyJob?.cancel()
        automatic.stop()
        trystero.close()
        localHost.stop()
        runCatching { manager.stopServiceDiscovery(discovery) }; runCatching { manager.unregisterService(registration) }
        server?.close(); server = null; listenerJob?.cancel(); sockets.forEach { runCatching { it.close() } }
        if (multicast.isHeld) multicast.release()
        mutablePeers.value = emptyList()
    }
    fun useLocalWifi(albumId: String?, useForNewAlbums: Boolean) {
        check(running) { "Open PeerPhotos to start local sharing" }
        val config = localHost.configuration()
        check(running) { "Local sharing stopped" }
        library.refreshLocalHost(config); library.setManaged(albumId, config, useForNewAlbums)
    }
    fun cancelSync() { automatic.cancelActive(); sockets.forEach { runCatching { it.close() } } }
    @Suppress("DEPRECATION")
    private fun connect(peer: NearbyPeer, albumId: String): Boolean {
        if (!running || !sessionActive.compareAndSet(false, true)) return false
        busy.value = true; status.value = "Finding ${peer.name}…"
        try {
            manager.resolveService(peer.service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(service: NsdServiceInfo, code: Int) { sessionActive.set(false); busy.value = false; status.value = "Could not reach this device. Try again ($code)." }
                override fun onServiceResolved(service: NsdServiceInfo) {
                    if (!running) { sessionActive.set(false); busy.value = false; return }
                    scope.launch {
                        val socket = Socket()
                        try {
                            sockets.add(socket)
                            socket.connect(InetSocketAddress(service.host, service.port), 10000)
                            runSession(socket, albumId)
                        } catch (error: Exception) {
                            status.value = error.message ?: "Connection failed"; socket.close(); sockets.remove(socket); sessionActive.set(false); busy.value = false
                        }
                    }
                }
            })
        } catch (error: Exception) {
            sessionActive.set(false); busy.value = false
            status.value = error.message ?: "Local discovery unavailable"
        }
        return true
    }
    private fun runSession(socket: Socket, outgoingAlbum: String?) {
        var albumId = outgoingAlbum
        var reporting = false
        sockets.add(socket); busy.value = true
        try {
            socket.use {
                val session = PeerSession(it, library) { progress ->
                    val text = "${progress.message} · ${progress.sent} sent, ${progress.received} received"
                    reporting = true
                    status.value = text
                    albumId?.let { id -> automatic.status(id, text) }
                }
                session.onTransferPercent = { percent -> albumId?.let { id -> automatic.transferPercent(id, percent) } }
                if (outgoingAlbum != null) automatic.transferPercent(outgoingAlbum, -1)
                if (outgoingAlbum != null) session.connect(outgoingAlbum) else session.accept { id -> albumId = id; automatic.transferPercent(id, -1); reporting = true; automatic.status(id, "Syncing nearby…") }
            }
        } catch (error: Exception) {
            status.value = "${error.message ?: "Connection interrupted"}. Will retry automatically."
            if (reporting) albumId?.let { automatic.status(it, "Connection interrupted. Will retry automatically.") }
        }
        finally { automatic.endTransfer(); sockets.remove(socket); sessionActive.set(false); busy.value = false }
    }
}
