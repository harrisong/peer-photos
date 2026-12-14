package app.peerphotos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import app.peerphotos.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Locale

class Library(private val context: Context, storageDirectory: File = File(context.noBackupFilesDir, "peerphotos")) : SyncRepository {
    private val directory = storageDirectory.apply { mkdirs() }
    private val catalogFile = File(directory, "catalog.json")
    private val mutable = MutableStateFlow(if (catalogFile.exists()) json.decodeFromString<Catalog>(catalogFile.readText()) else Catalog())
    val state = mutable.asStateFlow()
    init {
        require(mutable.value.version == 1) { "Update PeerPhotos to open this library" }
        directory.listFiles()?.filter { it.name.endsWith(".partial") }?.forEach { it.delete() }
        if (!catalogFile.exists()) edit { it }
    }
    @Synchronized fun edit(transform: (Catalog) -> Catalog) {
        val next = transform(mutable.value)
        atomicWrite(catalogFile, json.encodeToString(next).toByteArray())
        mutable.value = next
    }
    private fun atomicWrite(file: File, bytes: ByteArray) {
        val temp = File(file.parentFile, file.name + ".partial")
        temp.outputStream().use { it.write(bytes); it.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    fun original(id: String): File { requireHash(id); return File(directory, "$id.original") }
    fun thumbnail(id: String): File { requireHash(id); return File(directory, "$id.jpg").takeIf { it.exists() } ?: original(id) }
    override fun album(id: String) = state.value.albums[id]
    override fun hasPhoto(id: String) = state.value.photos.containsKey(id) && original(id).exists()
    override fun readPhoto(id: String): ByteArray = original(id).readBytes()
    override fun inventory(albumId: String): Inventory {
        val snapshot = state.value
        val album = requireNotNull(snapshot.albums[albumId])
        val photos = album.state.activeIds().mapNotNull { snapshot.photos[it] }.filter { it.trashedAt == null && original(it.info.id).exists() }.map { it.info }
        return Inventory(snapshot.device, album.state, photos)
    }
    override fun mergeInventory(inventory: Inventory): AlbumState {
        inventory.validate()
        var result = inventory.album
        edit { catalog ->
            val local = requireNotNull(catalog.albums[inventory.album.id])
            result = local.state.merge(inventory.album)
            catalog.copy(albums = catalog.albums + (local.state.id to local.copy(state = result, peers = local.peers + (inventory.device.id to PeerCopy(inventory.device.name, System.currentTimeMillis())))))
        }
        return result
    }
    override fun recordCopy(id: String, peer: Device) = edit { catalog ->
        val photo = catalog.photos[id] ?: return@edit catalog
        catalog.copy(photos = catalog.photos + (id to photo.copy(copies = photo.copies + (peer.id to PeerCopy(peer.name, System.currentTimeMillis())))))
    }
    @Synchronized override fun savePhoto(info: PhotoInfo, bytes: ByteArray, peer: Device) {
        info.validate(); require(bytes.size == info.size && Crypto.hash(bytes) == info.id) { "Photo integrity check failed" }
        if (!original(info.id).exists()) atomicWrite(original(info.id), bytes)
        makeThumbnail(info.id, info.isVideo)
        edit { catalog ->
            val old = catalog.photos[info.id] ?: Photo(info, System.currentTimeMillis())
            val copies = if (peer.id == catalog.device.id) old.copies else old.copies + (peer.id to PeerCopy(peer.name, System.currentTimeMillis()))
            catalog.copy(photos = catalog.photos + (info.id to old.copy(copies = copies)))
        }
    }
    fun createAlbum(title: String): String {
        require(title.isNotBlank())
        val id = newId()
        edit { catalog -> catalog.copy(albums = catalog.albums + (id to Album(AlbumState(id, title.trim().limited(120), createdAt = System.currentTimeMillis(), revision = Revision(1, catalog.device.id)), Crypto.randomHex(), relay = catalog.internet?.relay, webrtc = catalog.internet?.webrtc))) }
        return id
    }
    fun join(invite: Invitation): String {
        edit { catalog ->
            val existing = catalog.albums[invite.album.id]
            require(existing == null || existing.secret == invite.secret) { "Invitation does not match this album" }
            if (existing != null) catalog.copy(albums = catalog.albums + (invite.album.id to existing.copy(
                relay = if (invite.webrtc != null) null else invite.relay ?: existing.relay,
                webrtc = if (invite.relay != null) null else invite.webrtc ?: existing.webrtc,
            ))) else catalog.copy(albums = catalog.albums + (invite.album.id to Album(invite.album, invite.secret, relay = invite.relay, webrtc = invite.webrtc)))
        }
        return invite.album.id
    }
    fun setRelay(albumId: String?, relay: RelayConfig?, useForNewAlbums: Boolean = false) {
        relay?.validate()
        edit { catalog -> catalog.copy(internet = if (albumId == null || useForNewAlbums) relay?.let { ConnectionProfile(relay = it) } else catalog.internet,
            albums = if (albumId == null) catalog.albums else catalog.albums + (albumId to requireNotNull(catalog.albums[albumId]).copy(relay = relay, webrtc = null))) }
    }
    fun setManaged(albumId: String?, config: ManagedConfig, useForNewAlbums: Boolean = false) {
        config.validate()
        edit { catalog -> catalog.copy(internet = if (albumId == null || useForNewAlbums) ConnectionProfile(webrtc = config) else catalog.internet,
            albums = if (albumId == null) catalog.albums else catalog.albums + (albumId to requireNotNull(catalog.albums[albumId]).copy(webrtc = config, relay = null))) }
    }
    fun changeMembership(albumId: String, ids: Set<String>, present: Boolean) = edit { catalog ->
        val album = requireNotNull(catalog.albums[albumId])
        val revision = album.state.next(catalog.device.id)
        val entries = album.state.entries + ids.associateWith { AlbumEntry(present, revision) }
        require(entries.size <= MAX_ALBUM_ITEMS) { "An album can hold 2,000 photo entries in this release" }
        catalog.copy(albums = catalog.albums + (albumId to album.copy(state = album.state.copy(entries = entries))))
    }
    fun deleteAlbum(id: String) = edit { it.copy(albums = it.albums - id) }
    fun refreshLocalHost(config: ManagedConfig) {
        require(config.localOnly && config.localHostId == state.value.device.id); config.validate()
        val old = state.value
        if (old.albums.values.none { it.webrtc?.localHostId == config.localHostId && it.webrtc != config } && (old.internet?.webrtc?.localHostId != config.localHostId || old.internet?.webrtc == config)) return
        edit { catalog -> catalog.copy(albums = catalog.albums.mapValues { (_, album) -> if (album.webrtc?.localOnly == true && album.webrtc?.localHostId == config.localHostId) album.copy(webrtc = config) else album }, internet = if (catalog.internet?.webrtc?.localHostId == config.localHostId) ConnectionProfile(webrtc = config) else catalog.internet) }
    }
    fun renameAlbum(id: String, title: String) = edit { catalog ->
        val album = requireNotNull(catalog.albums[id]); require(title.isNotBlank())
        catalog.copy(albums = catalog.albums + (id to album.copy(state = album.state.copy(title = title.trim().limited(120), revision = album.state.next(catalog.device.id)))))
    }
    fun changePhoto(id: String, transform: (Photo) -> Photo) = edit { catalog ->
        val old = catalog.photos[id] ?: return@edit catalog
        catalog.copy(photos = catalog.photos + (id to transform(old)))
    }
    @Synchronized fun deletePhoto(id: String) {
        edit { it.copy(photos = it.photos - id) }
        original(id).delete(); File(directory, "$id.jpg").delete()
    }
    fun importPhoto(uri: Uri, albumId: String? = null) {
        var name = "Photo.jpg"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getString(0) ?: name
                require(cursor.isNull(1) || cursor.getLong(1) <= MAX_PHOTO_BYTES) { "$name exceeds 50 MB" }
            }
        }
        val bytes = context.contentResolver.openInputStream(uri)!!.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            while (true) { val count = stream.read(buffer); if (count < 0) break; require(out.size() + count <= MAX_PHOTO_BYTES) { "Photo exceeds 50 MB" }; out.write(buffer, 0, count) }
            out.toByteArray()
        }
        val mime = context.contentResolver.getType(uri)
        if (mime?.startsWith("video/") == true) {
            val temporary = File.createTempFile("video-import-", ".video", context.cacheDir)
            try {
                temporary.writeBytes(bytes)
                val metadata = MediaMetadataRetriever()
                try {
                    metadata.setDataSource(temporary.absolutePath)
                    val width = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val height = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    // An unset MP4 creation time may be exposed as the 1904
                    // container epoch. Use import time for dates outside our wire range.
                    val captured = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { value -> runCatching { SimpleDateFormat("yyyyMMdd'T'HHmmss.SSSX", Locale.US).apply { isLenient = false }.parse(value)?.time }.getOrNull() }?.takeIf { it in 0..8_640_000_000_000_000 } ?: System.currentTimeMillis()
                    val info = PhotoInfo(Crypto.hash(bytes), name.limited(240), mime, width, height, bytes.size, captured)
                    savePhoto(info, bytes, state.value.device); changePhoto(info.id) { it.copy(trashedAt = null) }
                    if (albumId != null) changeMembership(albumId, setOf(info.id), true)
                } finally { metadata.release() }
            } finally { temporary.delete() }
            return
        }
        val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
        val exif = runCatching { ExifInterface(bytes.inputStream()) }.getOrNull()
        val date = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { runCatching { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time }.getOrNull() }?.takeIf { it in 0..8_640_000_000_000_000 } ?: System.currentTimeMillis()
        val info = PhotoInfo(Crypto.hash(bytes), name.limited(240), context.contentResolver.getType(uri) ?: dimensions.outMimeType ?: "image/jpeg", dimensions.outWidth, dimensions.outHeight, bytes.size, date)
        savePhoto(info, bytes, state.value.device)
        changePhoto(info.id) { it.copy(trashedAt = null) }
        if (albumId != null) changeMembership(albumId, setOf(info.id), true)
    }
    private fun makeThumbnail(id: String, video: Boolean) {
        runCatching {
            val target = File(directory, "$id.jpg")
            if (target.exists()) return
            if (video) {
                val metadata = MediaMetadataRetriever()
                try {
                    metadata.setDataSource(original(id).absolutePath)
                    val frame = metadata.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return
                    val scale = minOf(1.0, 500.0 / maxOf(frame.width, frame.height))
                    val thumbnail = Bitmap.createScaledBitmap(frame, maxOf(1, (frame.width * scale).toInt()), maxOf(1, (frame.height * scale).toInt()), true)
                    target.outputStream().use { thumbnail.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                    if (thumbnail !== frame) thumbnail.recycle(); frame.recycle()
                } finally { metadata.release() }
                return
            }
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(original(id).path, size)
            val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(size.outWidth, size.outHeight) / 500) }
            val bitmap = BitmapFactory.decodeFile(original(id).path, options) ?: return
            val orientation = ExifInterface(original(id)).rotationDegrees
            val matrix = android.graphics.Matrix().apply { postRotate(orientation.toFloat()) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            target.outputStream().use { rotated.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (rotated !== bitmap) rotated.recycle(); bitmap.recycle()
        }
    }
    fun export(photo: Photo): File {
        val folder = File(context.cacheDir, "exports").apply { mkdirs() }
        val extension = when (photo.info.mimeType) { "video/mp4" -> "mp4"; "video/quicktime" -> "mov"; "video/webm" -> "webm"; "video/3gpp" -> "3gp"; "video/x-matroska" -> "mkv"; "video/x-m4v" -> "m4v"; "image/png" -> "png"; "image/heic", "image/heif" -> "heic"; "image/webp" -> "webp"; "image/gif" -> "gif"; "image/avif" -> "avif"; else -> "jpg" }
        return original(photo.info.id).copyTo(File(folder, "${photo.info.id.take(12)}.$extension"), overwrite = true)
    }
}
