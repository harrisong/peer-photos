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

/** One bundled networking runtime per app. No remote HTML or scripts are loaded. */
class TrysteroRuntime(private val context: Context) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ConcurrentHashMap<String, (JsonObject) -> Unit>()
    private var web: WebView? = null; private var ready = false
    @Volatile private var active = true
    private val pending = mutableListOf<JsonObject>()
    fun attach(id: String, listener: (JsonObject) -> Unit) { listeners[id] = listener }
    fun detach(id: String) { listeners.remove(id) }
    fun resume() { active = true }
    fun command(value: JsonObject) { main.post {
        if (!active) { failAll("Open PeerPhotos to reconnect"); return@post }
        if (web == null && value["type"]?.jsonPrimitive?.content == "close") return@post
        try { ensureRuntime(); if (ready) send(value) else { check(pending.size < 256); pending.add(value) } }
        catch (error: Exception) { failAll(error.message ?: "Could not open Trystero networking") }
    } }
    private fun send(value: JsonObject) { web?.evaluateJavascript("void window.PeerPhotosBridge.command($value)", null) }
    @SuppressLint("SetJavaScriptEnabled") private fun ensureRuntime() {
        if (web != null) return
        web = WebView(context.applicationContext).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.allowFileAccess = false; settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            addJavascriptInterface(object {
                @JavascriptInterface fun receive(text: String) {
                    if (text.length > 131072) return
                    runCatching {
                        val event = json.parseToJsonElement(text).jsonObject
                        if (event["type"]?.jsonPrimitive?.content == "ready") main.post {
                            if (event["crypto"]?.jsonPrimitive?.booleanOrNull != true || event["rtc"]?.jsonPrimitive?.booleanOrNull != true) failAll("Update Android System WebView to use Trystero")
                            else { ready = true; pending.toList().also { pending.clear() }.forEach(::send) }
                        } else listeners[event["id"]?.jsonPrimitive?.content]?.invoke(event)
                    }.onFailure { failAll(it.message ?: "Invalid networking response") }
                }
            }, "PeerPhotosNative")
            webViewClient = object : WebViewClient() {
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
            loadUrl("https://peerphotos.local/index.html")
        }
        val instance = web
        main.postDelayed({ if (web === instance && !ready) failAll("Trystero runtime did not start. Update Android System WebView.") }, 15000)
    }
    private fun failAll(message: String) { listeners.forEach { (id, listener) -> listener(buildJsonObject { put("type", "error"); put("id", id); put("message", message) }) } }
    override fun close() { active = false; main.post { failAll("Sync cancelled"); listeners.clear(); pending.clear(); ready = false; web?.destroy(); web = null } }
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
