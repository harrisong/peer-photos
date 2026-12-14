package app.peerphotos.core

import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// A bounded byte-stream adapter preserves the exact authenticated peer protocol
// over WSS. Platform TLS validation is enabled; the relay sees ciphertext only.
class RelayTransport(config: RelayConfig, private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).pingInterval(25, TimeUnit.SECONDS).build()) : Closeable {
    private val opened = CountDownLatch(1)
    private val incoming = LinkedBlockingQueue<ByteArray>(160)
    private val queuedBytes = AtomicLong(0)
    @Volatile private var failure: IOException? = null
    @Volatile private var closed = false
    @Volatile var readTimeoutSeconds: Long = 330
    private val socket: WebSocket
    init {
        config.validate()
        val request = Request.Builder().url(config.url).header("Authorization", "Bearer ${config.accessToken}").build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { opened.countDown() }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                if (data.isEmpty() || data.size > 8 * 1024 * 1024 + 4 || queuedBytes.addAndGet(data.size.toLong()) > 10 * 1024 * 1024 || !incoming.offer(data)) {
                    fail(IOException("Relay sent more data than this device can receive")); webSocket.cancel()
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) { fail(IOException("Invalid relay message")); webSocket.cancel() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                fail(IOException(if (response?.code == 401) "Relay access token was rejected" else "Cannot reach the relay. Check its address and connection.", t))
                response?.close()
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason); fail(IOException(reason.ifBlank { "Other device disconnected" })) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { fail(IOException(reason.ifBlank { "Relay connection closed" })) }
        })
    }
    fun awaitOpen() {
        if (!opened.await(20, TimeUnit.SECONDS)) throw IOException("Relay connection timed out")
        failure?.let { throw it }
    }
    private fun fail(error: IOException) { failure = error; opened.countDown(); incoming.offer(ByteArray(0)) }
    val input = DataInputStream(object : InputStream() {
        private var current = ByteArray(0); private var offset = 0
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 255 }
        override fun read(target: ByteArray, start: Int, count: Int): Int {
            if (count == 0) return 0
            if (offset == current.size) {
                if (closed) throw IOException("Sync cancelled")
                if (incoming.isEmpty()) failure?.let { throw it }
                current = incoming.poll(readTimeoutSeconds, TimeUnit.SECONDS) ?: throw IOException("No member connected in time. Try internet sync again on both phones.")
                offset = 0
                if (current.isEmpty()) throw failure ?: IOException("Connection closed")
                queuedBytes.addAndGet(-current.size.toLong())
            }
            val size = minOf(count, current.size - offset)
            current.copyInto(target, start, offset, offset + size); offset += size
            return size
        }
    })
    val output = DataOutputStream(object : OutputStream() {
        private val buffer = ByteArrayOutputStream()
        override fun write(value: Int) { buffer.write(value) }
        override fun write(bytes: ByteArray, offset: Int, count: Int) { require(buffer.size() + count <= 8 * 1024 * 1024 + 4); buffer.write(bytes, offset, count) }
        override fun flush() {
            if (buffer.size() == 0) return
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (socket.queueSize() > 512 * 1024) {
                failure?.let { throw it }; if (closed || System.nanoTime() > deadline) throw IOException("Relay stopped receiving photos")
                Thread.sleep(15)
            }
            failure?.let { throw it }; if (closed || !socket.send(buffer.toByteArray().toByteString())) throw IOException("Relay connection closed")
            buffer.reset()
        }
    })
    override fun close() {
        closed = true; fail(IOException("Sync cancelled"))
        socket.close(1000, "Sync finished"); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
    }
}
