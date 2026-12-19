package app.peerphotos

import android.app.Application
import android.content.Context
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder

class PeerPhotosApplication : Application(), ImageLoaderFactory {
    override fun newImageLoader() = ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.build()
    val library by lazy { Library(this) }
    val nearby by lazy { NearbySync(this, library) }
    val updater by lazy { AppUpdater(this) }
    val insights by lazy { InsightIndexer(this, library, FaceRecognizer(this)) }
    private var syncUsers = 0
    // Activity and scheduled work can overlap. Only the last owner stops transfers.
    fun acquireSync() { if (syncUsers++ == 0) nearby.start() }
    fun releaseSync() { if (--syncUsers == 0) nearby.stop() }
    override fun onCreate() {
        super.onCreate()
        updater.schedule()
        val request = PeriodicWorkRequestBuilder<AlbumSyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("album-sync", ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

class AlbumSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as PeerPhotosApplication
        if (app.library.state.value.albums.isEmpty()) return Result.success()
        withContext(Dispatchers.Main) {
            app.acquireSync()
            try { delay(TimeUnit.MINUTES.toMillis(2)) } finally { app.releaseSync() }
        }
        return Result.success()
    }
}
