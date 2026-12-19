package app.peerphotos

import app.peerphotos.core.*
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.random.Random
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** One lightweight rendezvous per album; a shared non-blocking gate admits one transfer. */
class AutomaticSync(private val library: Library, private val factory: RtcFactory,
    private val reserve: () -> Boolean, private val release: () -> Unit, private val progress: (String) -> Unit,
    private val client: () -> OkHttpClient = { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).pingInterval(25, TimeUnit.SECONDS).build() },
    private val trystero: TrysteroRuntime? = null) {
    private class Worker(val config: String) {
        @Volatile var transport: Closeable? = null
        @Volatile var next = 0L
        @Volatile var stopped = false
        var accepting = false
        @Volatile var content = ""
        var job: Job? = null
        val reserved = AtomicBoolean(false)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workers = ConcurrentHashMap<String, Worker>()
    private val mutable = MutableStateFlow<Map<String, String>>(emptyMap())
    val states = mutable.asStateFlow()
    private val transfer = MutableStateFlow<Pair<String, Int>?>(null)
    val transferProgress = transfer.asStateFlow()
    internal fun transferPercent(id: String, percent: Int) { transfer.value = id to percent }
    internal fun endTransfer() { transfer.value = null }
    @Volatile var activeAlbum: String? = null; private set
    private var monitor: Job? = null
    @Synchronized internal fun status(id: String, text: String) { mutable.value = mutable.value + (id to text) }
    @Synchronized fun start() {
        if (monitor != null) return
        monitor = scope.launch { while (isActive) { reconcile(); delay(1000) } }
    }
    @Synchronized fun stop() {
        monitor?.cancel(); monitor = null
        workers.values.forEach { it.stopped = true; it.transport?.close(); it.job?.cancel() }
        workers.clear()
    }
    @Synchronized private fun reconcile() {
        val catalog = library.state.value
        val albums = catalog.albums.values.filter { it.trystero != null || it.webrtc != null || it.relay != null }.associateBy { it.state.id }
        for ((id, worker) in workers) if (albums[id]?.let { configuration(it) } != worker.config) {
            worker.stopped = true; worker.transport?.close(); worker.job?.cancel(); workers.remove(id, worker)
        }
        for ((id, album) in albums) {
            val worker = workers.getOrPut(id) { Worker(configuration(album)) }
            val content = album.state.toString() + album.state.activeIds().sorted().joinToString { photoId -> "$photoId:${catalog.photos[photoId]?.trashedAt}:${catalog.photos.containsKey(photoId)}" }
            if (content != worker.content) { worker.content = content; worker.next = 0 }
            if (worker.job?.isCompleted != false && System.currentTimeMillis() >= worker.next) worker.job = scope.launch { sync(id, worker) }
        }
    }
    fun retry(id: String) { workers[id]?.next = 0; start() }
    fun cancelActive() { activeAlbum?.let { workers[it]?.transport?.close() } }
    private fun configuration(album: Album) = "${album.secret}|${album.webrtc}|${album.relay}|${album.trystero}"
    private fun acquire(id: String, worker: Worker) = synchronized(worker) {
        if (worker.stopped || !worker.accepting || !reserve()) throw IOException("Another album is syncing; queued for retry")
        worker.reserved.set(true); activeAlbum = id; transferPercent(id, -1)
    }
    private suspend fun sync(id: String, worker: Worker) {
        var succeeded = false
        val contentAtStart = worker.content
        synchronized(worker) { worker.accepting = !worker.stopped }
        try {
            val album = library.album(id) ?: return
            status(id, "Waiting for another device")
            val report: (String) -> Unit = { text -> if (!worker.stopped && worker.reserved.get()) { status(id, text); progress(text) } }
            if (album.trystero != null) {
                TrysteroTransport(requireNotNull(trystero), album, library.state.value.device, { acquire(id, worker); true }, report).use { connection ->
                    worker.transport = connection
                    if (worker.stopped) throw CancellationException()
                    val caller = connection.awaitConnection()
                    val session = PeerSession(connection.stream.input, connection.stream.output, library) { report("${connection.path} · ${it.message} · ${it.sent} sent, ${it.received} received") }
                    session.onTransferPercent = { transferPercent(id, it) }
                    if (caller) session.connect(id) else session.accept(id)
                    connection.finish()
                }
            } else if (album.webrtc != null) {
                val gated = RtcFactory { servers, force, caller, events -> acquire(id, worker); factory.create(servers, force, caller, events) }
                ManagedSignaling(album, library.state.value.device, gated, report, client()).use { connection ->
                    worker.transport = connection
                    if (worker.stopped) throw CancellationException()
                    val caller = connection.awaitConnection()
                    val session = PeerSession(connection.stream.input, connection.stream.output, library) { report("${connection.path} · ${it.message} · ${it.sent} sent, ${it.received} received") }
                    session.onTransferPercent = { transferPercent(id, it) }
                    if (caller) session.connect(id) else session.accept(id)
                    connection.finish()
                }
            } else {
                RelayTransport(requireNotNull(album.relay)).use { connection ->
                    worker.transport = connection
                    if (worker.stopped) throw CancellationException()
                    connection.awaitOpen()
                    val caller = Relay.join(connection.input, connection.output, album, library.state.value.device) { report("Waiting for another device") }
                    acquire(id, worker); connection.readTimeoutSeconds = 60
                    val session = PeerSession(connection.input, connection.output, library) { report("${it.message} · ${it.sent} sent, ${it.received} received") }
                    session.onTransferPercent = { transferPercent(id, it) }
                    if (caller) session.connect(id) else session.accept(id)
                }
            }
            succeeded = true
            if (!worker.stopped && mutable.value[id]?.contains("Up to date") != true) status(id, "Up to date")
        } catch (_: CancellationException) { /* Lifecycle or per-album pause. */ }
        catch (error: Exception) { if (!worker.stopped) status(id, "Could not sync. Will try again.") }
        finally {
            worker.transport?.close(); worker.transport = null
            synchronized(worker) { worker.accepting = false; if (worker.reserved.compareAndSet(true, false)) { endTransfer(); activeAlbum = null; release() } }
            worker.next = if (succeeded && worker.content != contentAtStart) 0 else System.currentTimeMillis() + if (succeeded) Random.nextLong(18000, 28000) else Random.nextLong(6000, 16000)
        }
    }
}
