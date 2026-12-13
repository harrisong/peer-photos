package app.gather.photos

import android.app.Application

class PeerPhotosApplication : Application() {
    val library by lazy { Library(this) }
    val nearby by lazy { NearbySync(this, library) }
}
