package app.peerphotos.core

import java.io.*
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

const val RTC_FRAGMENT_BYTES = 12000
const val RTC_FINISH = "peerphotos-finish-v1"
const val RTC_FINISH_ACK = "peerphotos-finish-ack-v1"

/** Ordered RTC messages become the existing framed byte stream, with a hard memory bound. */
class PeerByteStream(private val fragmentBytes: Int = RTC_FRAGMENT_BYTES, private val send: (ByteArray) -> Unit) {
    init { require(fragmentBytes in 1..65536) }
    private val chunks = LinkedBlockingQueue<ByteArray>()
    private val queued = AtomicLong()
    @Volatile private var failure: IOException? = null
    @Volatile private var cancelled = false
    fun receive(bytes: ByteArray) {
        if (cancelled || failure != null) return
        if (bytes.isEmpty() || bytes.size > 65536 || queued.addAndGet(bytes.size.toLong()) > MAX_PHOTO_BYTES + 8 * 1024 * 1024 + 65536) { end(IOException("Peer exceeded the receive buffer limit")); return }
        chunks.offer(bytes)
    }
    fun end(error: IOException = IOException("Peer disconnected")) { failure = error; chunks.offer(ByteArray(0)) }
    fun abort() { cancelled = true; chunks.clear(); queued.set(0); end(IOException("Sync cancelled")) }
    val input = DataInputStream(object : InputStream() {
        var current = ByteArray(0); var offset = 0
        override fun read(): Int { val byte = ByteArray(1); read(byte, 0, 1); return byte[0].toInt() and 255 }
        override fun read(target: ByteArray, start: Int, count: Int): Int {
            if (count == 0) return 0
            if (cancelled) throw IOException("Sync cancelled")
            if (offset == current.size) {
                if (chunks.isEmpty()) failure?.let { throw it }
                current = chunks.poll(60, TimeUnit.SECONDS) ?: throw IOException("Peer stopped sending data. Reconnect to finish.")
                offset = 0
                if (current.isEmpty()) throw failure ?: IOException("Peer disconnected")
                queued.addAndGet(-current.size.toLong())
            }
            val size = minOf(count, current.size - offset); current.copyInto(target, start, offset, offset + size); offset += size; return size
        }
    })
    val output = DataOutputStream(object : OutputStream() {
        val buffer = ByteArrayOutputStream()
        override fun write(value: Int) { checkWritable(); buffer.write(value) }
        override fun write(bytes: ByteArray, offset: Int, count: Int) { checkWritable(); require(buffer.size() + count <= 8 * 1024 * 1024 + 4); buffer.write(bytes, offset, count) }
        override fun flush() {
            checkWritable(); val bytes = buffer.toByteArray(); buffer.reset()
            if (bytes.isEmpty()) return
            if (bytes.size <= fragmentBytes) { send(bytes); return }
            var offset = 0
            while (offset < bytes.size) { checkWritable(); val end = minOf(offset + fragmentBytes, bytes.size); send(bytes.copyOfRange(offset, end)); offset = end }
        }
        fun checkWritable() { if (cancelled) throw IOException("Sync cancelled"); failure?.let { throw it } }
    })
}
