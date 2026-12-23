package app.peerphotos

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.FileProvider
import androidx.work.*
import app.peerphotos.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class UpdateState(
    val phase: String = "idle",
    val message: String = "Updates are checked automatically.",
    val update: AppUpdate? = null,
    val downloadedBytes: Long = 0,
    val automatic: Boolean = true,
) {
    // Compose's determinate progress indicator uses 1.0 for a complete download.
    val progress: Float get() = update?.let { downloadedBytes.toFloat() / it.artifact.size } ?: 0f
}

class AppUpdater(private val context: Context) {
    val supported = BuildConfig.GITHUB_UPDATES
    private val preferences = context.getSharedPreferences("github-updates", Context.MODE_PRIVATE)
    private val directory = File(context.cacheDir, "updates").apply { mkdirs() }
    private val mutable = MutableStateFlow(UpdateState(automatic = preferences.getBoolean("automatic", true)))
    val state = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .followSslRedirects(false).addNetworkInterceptor { chain -> check(chain.request().url.isHttps) { "Update downloads require HTTPS" }; chain.proceed(chain.request()) }.build()
    fun schedule() {
        if (!supported) return
        if (!mutable.value.automatic) { WorkManager.getInstance(context).cancelUniqueWork("peerphotos-updates"); return }
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS).setInitialDelay(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("peerphotos-updates", ExistingPeriodicWorkPolicy.KEEP, request)
    }
    fun setAutomatic(value: Boolean) { preferences.edit().putBoolean("automatic", value).apply(); mutable.value = mutable.value.copy(automatic = value); schedule(); if (value) onForeground() }
    fun onForeground() { if (supported) scope.launch { checkForUpdates(false) } }
    fun checkNow() { if (supported) scope.launch { checkForUpdates(true) } }
    fun downloadNow() { if (supported) scope.launch { mutex.withLock { mutable.value.update?.let { download(it, false) } } } }
    private fun publish(phase: String, message: String, update: AppUpdate? = mutable.value.update, downloadedBytes: Long = 0) {
        mutable.value = UpdateState(phase, message, update, downloadedBytes, preferences.getBoolean("automatic", true))
    }
    private fun internet(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
    private fun unmetered() = internet() && !context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    private fun candidateFile(update: AppUpdate) = File(directory, "${update.artifact.sha256}.apk")
    suspend fun checkForUpdates(force: Boolean) = withContext(Dispatchers.IO) {
        if (!supported) return@withContext
        mutex.withLock {
            val installed = installedIdentity(context)
            val cached = preferences.getString("candidate", null)?.let { runCatching { json.decodeFromString<AppUpdate>(it).also(AppUpdate::validate) }.getOrNull() }
            if (cached != null && UpdatePolicy.isNewer(cached.artifact, installed)) {
                if (candidateFile(cached).exists()) {
                    try { verifyFile(cached); publish("ready", "${cached.artifact.versionName} (build ${cached.artifact.buildNumber}) is ready to install", cached) }
                    catch (_: Exception) { candidateFile(cached).delete(); publish("available", "Update available", cached) }
                } else publish("available", "Update available", cached)
            } else {
                preferences.edit().remove("candidate").apply()
                directory.listFiles()?.forEach { it.delete() }
                publish("idle", "PeerPhotos ${BuildConfig.VERSION_NAME} · build ${installed.buildNumber}", null)
            }
            if (!force && (!mutable.value.automatic || System.currentTimeMillis() - preferences.getLong("checked", 0) < TimeUnit.HOURS.toMillis(6))) {
                if (cached != null && mutable.value.automatic && mutable.value.phase == "available" && unmetered()) download(cached, true)
                return@withLock
            }
            if (!internet()) { if (force) publish("error", "Connect to the internet to check GitHub releases"); return@withLock }
            publish("checking", "Checking GitHub releases…")
            try {
                val releases = json.parseToJsonElement(readUrl("https://api.github.com/repos/harrisong/peer-photos/releases?per_page=20", 2 * 1024 * 1024)).jsonArray
                val candidates = mutableListOf<AppUpdate>()
                for (release in releases.take(20)) {
                    val value = release.jsonObject
                    if (value["draft"]?.jsonPrimitive?.booleanOrNull == true) continue
                    val tag = value["tag_name"]?.jsonPrimitive?.content ?: continue
                    if (!tag.matches(Regex("android-build-[0-9]+"))) continue
                    val assets = value["assets"]?.jsonArray ?: continue
                    if (assets.none { it.jsonObject["name"]?.jsonPrimitive?.content == "updates.json" }) continue
                    val index = json.decodeFromString<UpdateIndex>(readUrl("https://github.com/harrisong/peer-photos/releases/download/$tag/updates.json", 65536))
                    require(index.format == 1 && index.artifacts.size <= 4) { "Unsupported update manifest" }
                    index.artifacts.forEach { artifact -> val update = AppUpdate(tag, artifact); update.validate(); if (UpdatePolicy.isNewer(artifact, installed)) candidates.add(update) }
                    if (candidates.size >= 3) break
                }
                preferences.edit().putLong("checked", System.currentTimeMillis()).apply()
                val newest = candidates.maxWithOrNull(compareBy<AppUpdate> { it.artifact.versionCode }.thenBy { it.artifact.buildNumber })
                if (newest == null) { publish("current", "You're up to date", null); return@withLock }
                preferences.edit().putString("candidate", json.encodeToString(newest)).apply()
                publish("available", "${newest.artifact.versionName} (build ${newest.artifact.buildNumber}) is available", newest)
                if (candidateFile(newest).exists() || (mutable.value.automatic && unmetered())) download(newest, true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val ready = mutable.value.update?.let { runCatching { verifyFile(it) }.isSuccess } == true
                publish(if (ready) "ready" else "error", error.message ?: "Could not check GitHub releases")
            }
        }
    }
    private fun readUrl(url: String, limit: Int): String {
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").header("User-Agent", "PeerPhotos/${BuildConfig.VERSION_NAME}").build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException(if (response.code == 403 || response.code == 429) "GitHub rate limit reached; try again later" else "GitHub returned HTTP ${response.code}")
            val body = requireNotNull(response.body); require(body.contentLength() <= limit)
            body.byteStream().use { stream -> val bytes = stream.readBytesBounded(limit); String(bytes, Charsets.UTF_8) }
        }
    }
    private suspend fun download(update: AppUpdate, automatic: Boolean) {
        val target = candidateFile(update); val temporary = File(directory, "${update.artifact.sha256}.part")
        try {
            if (target.exists()) { verifyFile(update); publish("ready", "Update ready to install", update); return }
            publish("downloading", "Downloading ${update.artifact.versionName}…", update)
            client.newCall(Request.Builder().url(update.url).header("User-Agent", "PeerPhotos/${BuildConfig.VERSION_NAME}").build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Download returned HTTP ${response.code}")
                val body = requireNotNull(response.body); require(body.contentLength() == -1L || body.contentLength() == update.artifact.size) { "Unexpected APK size" }
                body.byteStream().use { input -> temporary.outputStream().use { output ->
                    val buffer = ByteArray(65536); var copied = 0L; var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (automatic && (!mutable.value.automatic || !unmetered())) throw IOException("Automatic download paused; reconnect to Wi-Fi or tap Download")
                        val count = input.read(buffer); if (count < 0) break
                        copied += count; require(copied <= update.artifact.size) { "APK exceeds its declared size" }; output.write(buffer, 0, count)
                        if (System.currentTimeMillis() - lastReport > 250) { lastReport = System.currentTimeMillis(); publish("downloading", "Downloading update…", update, downloadedBytes = copied) }
                    }
                    output.fd.sync(); require(copied == update.artifact.size) { "APK download was interrupted" }
                } }
            }
            require(sha256(temporary) == update.artifact.sha256) { "APK checksum did not match" }
            require(temporary.renameTo(target)) { "Could not save the update" }
            verifyFile(update); target.setWritable(false)
            directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
            publish("ready", "Update ready to install", update)
        } catch (error: Exception) {
            temporary.delete(); target.delete()
            if (error is CancellationException) throw error
            publish("available", error.message ?: "Download failed. Tap Download to retry.", update)
        }
    }
    private fun verifyFile(update: AppUpdate): File {
        update.validate(); val file = candidateFile(update)
        require(file.length() == update.artifact.size && sha256(file) == update.artifact.sha256) { "APK checksum did not match" }
        val archive = context.packageManager.getPackageArchiveInfo(file.path, packageFlags()) ?: error("Android could not read this APK")
        UpdatePolicy.verify(update, identity(archive), installedIdentity(context), Build.VERSION.SDK_INT)
        return file
    }
    suspend fun installationIntent(): Intent = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(supported); val update = requireNotNull(mutable.value.update) { "Download an update first" }; val file = verifyFile(update)
            Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.files", file), "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    companion object {
        const val BUILD_METADATA = "app.peerphotos.GITHUB_BUILD"
        @Suppress("DEPRECATION") fun packageFlags() = (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES) or PackageManager.GET_META_DATA
        fun installedIdentity(context: Context): AppIdentity = identity(context.packageManager.getPackageInfo(context.packageName, packageFlags()))
        @Suppress("DEPRECATION") fun identity(info: PackageInfo): AppIdentity {
            val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners ?: info.signatures else info.signatures
            return AppIdentity(requireNotNull(info.packageName), if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(), info.applicationInfo?.metaData?.getInt(BUILD_METADATA, 0)?.toLong() ?: 0,
                signatures.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.toSet(), info.applicationInfo?.minSdkVersion ?: 26)
        }
        fun sha256(file: File): String { val digest = MessageDigest.getInstance("SHA-256"); file.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }; return digest.digest().hex() }
    }
}
private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
    while (true) { val count = read(buffer); if (count < 0) break; require(output.size() + count <= limit) { "Update response is too large" }; output.write(buffer, 0, count) }
    return output.toByteArray()
}
class UpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result { (applicationContext as PeerPhotosApplication).updater.checkForUpdates(false); return Result.success() }
}
