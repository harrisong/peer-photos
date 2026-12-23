package app.peerphotos

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.peerphotos.core.*
import kotlinx.serialization.json.*
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** One bundled networking runtime per app. No remote HTML or scripts are loaded. */
class TrysteroRuntime(private val context: Context) : Closeable {
    private data class Listener(val generation: Long, val callback: (JsonObject) -> Unit)
    private data class Pending(val generation: Long, val value: JsonObject)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ConcurrentHashMap<String, Listener>()
    private val pending = mutableListOf<Pending>()
    private val generation = AtomicLong(0)
    @Volatile private var web: WebView? = null
    @Volatile private var webGeneration = -1L
    private var ready = false
    @Volatile private var active = true
    fun attach(id: String, listener: (JsonObject) -> Unit) { listeners[id] = Listener(generation.get(), listener) }
    fun detach(id: String) { listeners.remove(id) }
    @Synchronized fun resume() { active = true }
    fun command(value: JsonObject) {
        val requestGeneration = generation.get()
        main.post {
            if (requestGeneration != generation.get()) return@post
            if (!active) { fail(requestGeneration, "Open PeerPhotos to reconnect"); return@post }
            if (web == null && value["type"]?.jsonPrimitive?.content == "close") return@post
            try {
                ensureRuntime()
                if (ready && webGeneration == requestGeneration) send(requestGeneration, value)
                else {
                    check(pending.size < 256)
                    pending.add(Pending(requestGeneration, value))
                }
            } catch (error: Exception) { fail(requestGeneration, error.message ?: "Could not open Trystero networking") }
        }
    }
    private fun fail(generation: Long, message: String) {
        listeners.forEach { (id, entry) ->
            if (entry.generation == generation) entry.callback(buildJsonObject { put("type", "error"); put("id", id); put("message", message) })
        }
    }
    private fun send(generation: Long, value: JsonObject) {
        if (generation != this.generation.get() || webGeneration != generation) return
        web?.evaluateJavascript("void window.PeerPhotosBridge.command($value)", null)
    }
    private fun isCurrent(generation: Long, instance: WebView?) =
        generation == this.generation.get() && webGeneration == generation && web === instance
    @SuppressLint("SetJavaScriptEnabled") private fun ensureRuntime() {
        val currentGeneration = generation.get()
        val existing = web
        if (existing != null && webGeneration == currentGeneration) return
        if (existing != null) {
            web = null; webGeneration = -1; ready = false
            runCatching { existing.destroy() }
        }
        pending.removeAll { it.generation != currentGeneration }
        val instance = WebView(context.applicationContext)
        instance.settings.javaScriptEnabled = true; instance.settings.domStorageEnabled = true
        instance.settings.allowFileAccess = false; instance.settings.allowContentAccess = false
        instance.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        instance.addJavascriptInterface(object {
            @JavascriptInterface fun receive(text: String) {
                if (text.length > 131072 || currentGeneration != generation.get()) return
                val event = try { json.parseToJsonElement(text).jsonObject } catch (error: Exception) {
                    main.post { if (isCurrent(currentGeneration, instance)) fail(currentGeneration, error.message ?: "Invalid networking response") }
                    return
                }
                if (event["type"]?.jsonPrimitive?.content == "ready") main.post {
                    if (!isCurrent(currentGeneration, instance)) return@post
                    if (event["crypto"]?.jsonPrimitive?.booleanOrNull != true || event["rtc"]?.jsonPrimitive?.booleanOrNull != true) fail(currentGeneration, "Update Android System WebView to use Trystero")
                    else {
                        ready = true
                        val queued = pending.filter { it.generation == currentGeneration }.map { it.value }
                        pending.removeAll { it.generation == currentGeneration }
                        queued.forEach { send(currentGeneration, it) }
                    }
                } else {
                    if (!isCurrent(currentGeneration, instance)) return
                    val id = event["id"]?.jsonPrimitive?.content ?: return
                    val entry = listeners[id] ?: return
                    if (entry.generation == currentGeneration) entry.callback(event)
                }
            }
        }, "PeerPhotosNative")
        instance.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val uri = request.url
                val path = uri.path.orEmpty()
                val model = path in listOf("/face-models/face_landmark_68_tiny_model.bin", "/face-models/face_landmark_68_tiny_model-weights_manifest.json", "/face-models/face_recognition_model.bin", "/face-models/face_recognition_model-weights_manifest.json")
                if (uri.scheme == "https" && uri.host == "peerphotos.local" && (path in listOf("/index.html", "/trystero.js") || model)) {
                    val mime = when { path.endsWith(".js") -> "text/javascript"; path.endsWith(".json") -> "application/json"; path.endsWith(".bin") -> "application/octet-stream"; else -> "text/html" }
                    return WebResourceResponse(mime, "UTF-8", context.assets.open("trystero$path"))
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), "Bundled app assets only".byteInputStream())
            }
        }
        web = instance; webGeneration = currentGeneration; ready = false
        instance.loadUrl("https://peerphotos.local/index.html")
        main.postDelayed({
            if (isCurrent(currentGeneration, instance) && !ready) {
                web = null; webGeneration = -1
                pending.removeAll { it.generation == currentGeneration }
                runCatching { instance.destroy() }
                fail(currentGeneration, "Trystero runtime did not start. Update Android System WebView.")
            }
        }, 15000)
    }
    override fun close() {
        synchronized(this) {
            if (!active) return
            active = false
            val closingGeneration = generation.getAndIncrement()
            val closing = listeners.entries.filter { it.value.generation <= closingGeneration }.associate { it.key to it.value }
            main.post {
                closing.forEach { (id, entry) ->
                    if (listeners.remove(id, entry)) entry.callback(buildJsonObject { put("type", "error"); put("id", id); put("message", "Sync cancelled") })
                }
                pending.removeAll { it.generation <= closingGeneration }
                if (webGeneration in 0..closingGeneration) {
                    val closingWeb = web
                    web = null; webGeneration = -1; ready = false
                    if (closingWeb != null) runCatching { closingWeb.destroy() }
                }
            }
        }
    }
}

class TrysteroTransport(private val runtime: TrysteroRuntime, album: Album, device: Device, private val reserve: () -> Boolean, private val progress: (String) -> Unit) : Closeable {
    private val id = newId(); private val connection = CompletableFuture<Boolean>()
    private val replies = ConcurrentHashMap<String, CompletableFuture<Unit>>()
    @Volatile private var closed = false
    val path = "Trystero WebRTC"
    val stream = PeerByteStream(fragmentBytes = 65536) { bytes -> request("write", Base64.encodeToString(bytes, Base64.NO_WRAP)) }
    init {
        val config = requireNotNull(album.trystero); config.validate()
        runtime.attach(id, ::receive)
        runtime.command(buildJsonObject {
            put("type", "open"); put("id", id)
            putJsonObject("options") { put("albumId", album.state.id); put("secret", album.secret); put("deviceId", device.id); put("config", json.encodeToJsonElement(config)) }
        })
    }
    private fun receive(event: JsonObject) {
        if (closed) return
        try {
            when (event["type"]?.jsonPrimitive?.content) {
                "reserve" -> runtime.command(buildJsonObject { put("type", "reserve"); put("id", id); put("accepted", runCatching(reserve).getOrDefault(false)) })
                "connected" -> connection.complete(event.getValue("caller").jsonPrimitive.boolean)
                "status" -> progress(event.getValue("message").jsonPrimitive.content.take(500))
                "data" -> stream.receive(Base64.decode(event.getValue("data").jsonPrimitive.content, Base64.NO_WRAP))
                "completed" -> replies.remove(event["request"]?.jsonPrimitive?.content)?.complete(Unit)
                "error" -> fail(IOException(event["message"]?.jsonPrimitive?.content?.take(500) ?: "Trystero connection failed"))
            }
        } catch (error: Exception) { fail(IOException("Invalid networking response", error)) }
    }
    private fun fail(error: IOException) { connection.completeExceptionally(error); stream.end(error); replies.values.forEach { it.completeExceptionally(error) }; replies.clear() }
    fun awaitConnection(): Boolean = connection.get(345, TimeUnit.SECONDS)
    private fun request(type: String, data: String? = null) {
        check(!closed) { "Sync cancelled" }; val request = newId(); val reply = CompletableFuture<Unit>(); replies[request] = reply
        try {
            runtime.command(buildJsonObject { put("type", type); put("id", id); put("request", request); data?.let { put("data", it) } })
            reply.get(if (type == "finish") 5 else 60, TimeUnit.SECONDS)
        } finally { replies.remove(request) }
    }
    fun finish() = request("finish")
    override fun close() {
        if (closed) return; closed = true; fail(IOException("Sync cancelled")); stream.abort()
        runtime.command(buildJsonObject { put("type", "close"); put("id", id) }); runtime.detach(id)
    }
}
