package app.peerphotos

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder

class PeerPhotosApplication : Application(), ImageLoaderFactory {
    override fun newImageLoader() = ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.build()
    val library by lazy { Library(this) }
    val nearby by lazy { NearbySync(this, library) }
    val updater by lazy { AppUpdater(this) }
    val insights by lazy { InsightIndexer(library, FaceRecognizer(this)) }
    override fun onCreate() { super.onCreate(); updater.schedule() }
}
