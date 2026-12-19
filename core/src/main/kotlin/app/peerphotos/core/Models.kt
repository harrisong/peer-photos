package app.peerphotos.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

const val MAX_PHOTO_BYTES = 50 * 1024 * 1024
const val MAX_ALBUM_ITEMS = 2000
const val SHARED_DELETE_CAPABILITY = "album-purge-v1"
val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
fun newId(): String = UUID.randomUUID().toString()
fun String.limited(units: Int): String = take(units).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
fun requireId(value: String) = require(value.matches(Regex("[a-zA-Z0-9_-]{8,80}"))) { "Invalid identifier" }
fun requireHash(value: String) = require(value.matches(Regex("[a-f0-9]{64}"))) { "Invalid photo hash" }

@Serializable data class Device(val id: String = newId(), val name: String = "My Android") {
    fun validate() { requireId(id); require(name.isNotBlank() && name.length <= 80) }
}
@Serializable data class Revision(val counter: Long, val actor: String) : Comparable<Revision> {
    override fun compareTo(other: Revision): Int = compareValuesBy(this, other, { it.counter }, { it.actor })
    fun validate() { require(counter in 0..9_007_199_254_740_990); requireId(actor) }
}
// Unlike a reversible membership removal, a purge is absorbing: revisions cannot undo it.
@Serializable data class AlbumEntry(val present: Boolean, val revision: Revision, val purged: Boolean = false)
@Serializable data class PeerCopy(val name: String, val lastSeen: Long)
@Serializable data class AlbumState(
    val id: String, val title: String, val description: String = "", val createdAt: Long,
    val revision: Revision, val entries: Map<String, AlbumEntry> = emptyMap(),
) {
    fun validate() {
        requireId(id); require(title.isNotBlank() && title.length <= 120 && description.length <= 1000)
        require(createdAt > 0); revision.validate(); require(entries.size <= MAX_ALBUM_ITEMS)
        entries.forEach { (id, entry) -> requireHash(id); entry.revision.validate(); require(!entry.purged || !entry.present) }
    }
    fun next(actor: String) = Revision(maxOf(revision.counter, entries.values.maxOfOrNull { it.revision.counter } ?: 0) + 1, actor)
    fun activeIds() = entries.filterValues { it.present && !it.purged }.keys
    fun purgedIds() = entries.filterValues { it.purged }.keys
    fun merge(remote: AlbumState): AlbumState {
        validate(); remote.validate(); require(id == remote.id)
        val result = entries.toMutableMap()
        remote.entries.forEach { (id, incoming) ->
            val old = result[id]
            if (old == null || (incoming.purged && !old.purged) || (incoming.purged == old.purged && incoming.revision > old.revision)) result[id] = incoming
        }
        require(result.size <= MAX_ALBUM_ITEMS) { "Album limit reached (2,000 photo entries)" }
        return (if (revision >= remote.revision) this else remote).copy(entries = result)
    }
}
@Serializable data class Album(val state: AlbumState, val secret: String, val peers: Map<String, PeerCopy> = emptyMap(), val relay: RelayConfig? = null, val webrtc: ManagedConfig? = null, val trystero: TrysteroConfig? = null)
@Serializable data class ConnectionProfile(val relay: RelayConfig? = null, val webrtc: ManagedConfig? = null, val trystero: TrysteroConfig? = null)
@Serializable data class PhotoInfo(
    val id: String, val fileName: String, val mimeType: String,
    val width: Int, val height: Int, val size: Int, val takenAt: Long, val caption: String = "",
) {
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    fun validate() {
        requireHash(id); require(fileName.length in 1..240 && caption.length <= 1000)
        require(mimeType in setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/gif", "image/avif", "video/mp4", "video/quicktime", "video/webm", "video/3gpp", "video/x-matroska", "video/x-m4v"))
        require(width in 1..100000 && height in 1..100000) { "This device could not read valid media dimensions" }
        require(size in 1..MAX_PHOTO_BYTES) { "Invalid original size (maximum 50 MB)" }
        require(takenAt in 0..8_640_000_000_000_000) { "Invalid capture date" }
    }
}
@Serializable data class Photo(
    val info: PhotoInfo, val importedAt: Long, val favorite: Boolean = false,
    val archived: Boolean = false, val trashedAt: Long? = null, val copies: Map<String, PeerCopy> = emptyMap(),
    // Local grants prevent remote hash claims from exposing/deleting an unrelated private copy.
    val sharedWith: Set<String>? = null, val retained: Boolean = false,
    val insights: MediaInsights? = null,
    val faceIndex: FaceIndex? = null,
    val deviceUri: String? = null,
    val semanticTags: SemanticTags? = null,
)
@Serializable data class Catalog(
    val version: Int = 4, val device: Device = Device(),
    val albums: Map<String, Album> = emptyMap(), val photos: Map<String, Photo> = emptyMap(),
    val internet: ConnectionProfile? = null,
    val pendingPurges: Set<String> = emptySet(),
    val people: Map<String, Person> = emptyMap(),
    val peopleDeduplicated: Boolean = false,
    val placeNames: Map<String, String> = emptyMap(),
)
@Serializable data class Invitation(val version: Int = 1, val album: AlbumState, val secret: String, val relay: RelayConfig? = null, val webrtc: ManagedConfig? = null, val trystero: TrysteroConfig? = null)
@Serializable data class Inventory(val device: Device, val album: AlbumState, val photos: List<PhotoInfo>, val capabilities: List<String> = emptyList()) {
    fun validate() {
        device.validate(); album.validate(); require(photos.size <= MAX_ALBUM_ITEMS)
        require(photos.map { it.id }.distinct().size == photos.size)
        require(capabilities.size <= 16 && capabilities.all { it.length <= 64 })
        photos.forEach { it.validate(); require(it.id in album.activeIds()) { "Photo outside shared album" } }
    }
}
@Serializable data class Message(val type: String, val inventory: Inventory? = null, val id: String? = null)

interface SyncRepository {
    fun album(id: String): Album?
    fun inventory(albumId: String): Inventory
    fun mergeInventory(inventory: Inventory): AlbumState
    fun hasPhoto(id: String): Boolean
    fun hasSharedPhoto(albumId: String, id: String): Boolean = hasPhoto(id)
    fun readPhoto(id: String): ByteArray
    fun savePhoto(info: PhotoInfo, bytes: ByteArray, peer: Device)
    fun saveSharedPhoto(albumId: String, info: PhotoInfo, bytes: ByteArray, peer: Device) {
        require(album(albumId)?.state?.entries?.get(info.id)?.purged == false) { "This item was removed from the shared album" }
        savePhoto(info, bytes, peer)
    }
    fun recordCopy(id: String, peer: Device)
    fun recordCopies(ids: List<String>, peer: Device) { ids.forEach { recordCopy(it, peer) } }
}

data class SyncProgress(val message: String, val sent: Int = 0, val received: Int = 0)
