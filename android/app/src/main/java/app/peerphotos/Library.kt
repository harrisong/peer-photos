package app.peerphotos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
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
import java.security.MessageDigest

class Library(private val context: Context, storageDirectory: File = File(context.noBackupFilesDir, "peerphotos")) : SyncRepository {
    private val directory = storageDirectory.apply { mkdirs() }
    private val catalogFile = File(directory, "catalog.json")
    private val mutable = MutableStateFlow(if (catalogFile.exists()) json.decodeFromString<Catalog>(catalogFile.readText()) else Catalog())
    val state = mutable.asStateFlow()
    init {
        require(mutable.value.version in 1..4) { "Update PeerPhotos to open this library" }
        val upgradeDiscovery = mutable.value.version < 3
        directory.listFiles()?.filter { it.name.endsWith(".partial") }?.forEach { it.delete() }
        if (!catalogFile.exists() || mutable.value.version < 4 || mutable.value.photos.values.any { it.sharedWith == null }) edit { catalog ->
            catalog.copy(version = 4,
                albums = if (upgradeDiscovery) catalog.albums.mapValues { (_, album) -> if (album.trystero == null && album.relay == null && album.webrtc?.localOnly != true) album.copy(trystero = trysteroFrom(album.webrtc), webrtc = null) else album } else catalog.albums,
                internet = if (upgradeDiscovery && catalog.internet?.webrtc?.localOnly == false) ConnectionProfile(trystero = trysteroFrom(catalog.internet?.webrtc)) else catalog.internet,
                photos = catalog.photos.mapValues { (id, photo) ->
                if (photo.sharedWith != null) photo else {
                    val grants = catalog.albums.values.filter { id in it.state.entries }.map { it.state.id }.toSet()
                    photo.copy(sharedWith = grants, retained = catalog.albums.values.none { id in it.state.activeIds() })
                }
            })
        }
        runCatching { drainPurges() }
    }
    @Synchronized fun edit(transform: (Catalog) -> Catalog) {
        val next = People.prune(transform(mutable.value))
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
    override fun hasPhoto(id: String) = state.value.photos.containsKey(id) && (original(id).exists() || File(directory, "$id.jpg").exists())
    override fun hasSharedPhoto(albumId: String, id: String) = albumId in state.value.photos[id]?.sharedWith.orEmpty() && hasPhoto(id)
    override fun readPhoto(id: String): ByteArray = original(id).readBytes()
    override fun inventory(albumId: String): Inventory {
        val snapshot = state.value
        val album = requireNotNull(snapshot.albums[albumId])
        val photos = album.state.activeIds().mapNotNull { snapshot.photos[it] }.filter { albumId in it.sharedWith.orEmpty() && it.trashedAt == null && original(it.info.id).exists() }.map { it.info }
        return Inventory(snapshot.device, album.state, photos, listOf(SHARED_DELETE_CAPABILITY))
    }
    @Synchronized override fun mergeInventory(inventory: Inventory): AlbumState {
        inventory.validate()
        var result = inventory.album
        edit { catalog ->
            val local = requireNotNull(catalog.albums[inventory.album.id])
            result = local.state.merge(inventory.album)
            val updated = catalog.copy(albums = catalog.albums + (local.state.id to local.copy(state = result, peers = local.peers + (inventory.device.id to PeerCopy(inventory.device.name, System.currentTimeMillis())))))
            applyPurges(updated, local.state.id, result.purgedIds() - local.state.purgedIds(), false)
        }
        drainPurges()
        return result
    }
    override fun recordCopy(id: String, peer: Device) = recordCopies(listOf(id), peer)
    override fun recordCopies(ids: List<String>, peer: Device) = edit { catalog ->
        val copy = PeerCopy(peer.name, System.currentTimeMillis())
        val updated = catalog.photos.toMutableMap()
        for (id in ids) updated[id]?.let { photo -> updated[id] = photo.copy(copies = photo.copies + (peer.id to copy)) }
        catalog.copy(photos = updated)
    }
    override fun savePhoto(info: PhotoInfo, bytes: ByteArray, peer: Device) = storePhoto(info, bytes, peer, null)
    override fun saveSharedPhoto(albumId: String, info: PhotoInfo, bytes: ByteArray, peer: Device) = storePhoto(info, bytes, peer, albumId)
    @Synchronized private fun storePhoto(info: PhotoInfo, bytes: ByteArray, peer: Device, albumId: String?) {
        if (albumId != null) require(state.value.albums[albumId]?.state?.entries?.get(info.id)?.purged != true && state.value.albums.containsKey(albumId)) { "This item was deleted from the shared album" }
        info.validate(); require(bytes.size == info.size && Crypto.hash(bytes) == info.id) { "Photo integrity check failed" }
        if (!original(info.id).exists()) atomicWrite(original(info.id), bytes)
        makeThumbnail(info.id, info.isVideo)
        edit { catalog ->
            val old = catalog.photos[info.id] ?: Photo(info, System.currentTimeMillis(), sharedWith = emptySet())
            val copies = if (peer.id == catalog.device.id) old.copies else old.copies + (peer.id to PeerCopy(peer.name, System.currentTimeMillis()))
            catalog.copy(photos = catalog.photos + (info.id to old.copy(copies = copies, sharedWith = old.sharedWith.orEmpty() + listOfNotNull(albumId), retained = old.retained || albumId == null)), pendingPurges = catalog.pendingPurges - info.id)
        }
    }
    fun createAlbum(title: String, ids: Set<String> = emptySet()): String {
        require(title.isNotBlank())
        val id = newId()
        edit { catalog ->
            val state = AlbumState(id, title.trim().limited(120), createdAt = System.currentTimeMillis(), revision = Revision(1, catalog.device.id))
            val album = Album(state, Crypto.randomHex(), relay = catalog.internet?.relay, webrtc = catalog.internet?.webrtc, trystero = catalog.internet?.trystero ?: if (catalog.internet?.relay == null && catalog.internet?.webrtc == null) TrysteroConfig() else null)
            val created = catalog.copy(albums = catalog.albums + (id to album))
            if (ids.isEmpty()) created else withMembership(created, id, ids, true)
        }
        return id
    }
    fun join(invite: Invitation): String {
        edit { catalog ->
            val existing = catalog.albums[invite.album.id]
            require(existing == null || existing.secret == invite.secret) { "Invitation does not match this album" }
            if (existing != null) catalog.copy(albums = catalog.albums + (invite.album.id to existing.copy(
                relay = if (invite.webrtc != null || invite.trystero != null) null else invite.relay ?: existing.relay,
                webrtc = if (invite.relay != null || invite.trystero != null) null else invite.webrtc ?: existing.webrtc,
                trystero = if (invite.webrtc != null || invite.relay != null) null else invite.trystero ?: existing.trystero,
            ))) else catalog.copy(albums = catalog.albums + (invite.album.id to Album(invite.album, invite.secret, relay = invite.relay, webrtc = invite.webrtc, trystero = invite.trystero ?: if (invite.webrtc == null && invite.relay == null) TrysteroConfig() else null)))
        }
        return invite.album.id
    }
    fun setRelay(albumId: String?, relay: RelayConfig?, useForNewAlbums: Boolean = false) {
        relay?.validate()
        edit { catalog -> catalog.copy(internet = if (albumId == null || useForNewAlbums) relay?.let { ConnectionProfile(relay = it) } else catalog.internet,
            albums = if (albumId == null) catalog.albums else catalog.albums + (albumId to requireNotNull(catalog.albums[albumId]).copy(relay = relay, webrtc = null, trystero = null))) }
    }
    fun setManaged(albumId: String?, config: ManagedConfig, useForNewAlbums: Boolean = false) {
        config.validate()
        edit { catalog -> catalog.copy(internet = if (albumId == null || useForNewAlbums) ConnectionProfile(webrtc = config) else catalog.internet,
            albums = if (albumId == null) catalog.albums else catalog.albums + (albumId to requireNotNull(catalog.albums[albumId]).copy(webrtc = config, relay = null, trystero = null))) }
    }
    fun setTrystero(albumId: String?, config: TrysteroConfig, useForNewAlbums: Boolean = false) {
        config.validate()
        edit { catalog -> catalog.copy(internet = if (albumId == null || useForNewAlbums) ConnectionProfile(trystero = config) else catalog.internet,
            albums = if (albumId == null) catalog.albums else catalog.albums + (albumId to requireNotNull(catalog.albums[albumId]).copy(trystero = config, webrtc = null, relay = null))) }
    }
    private fun trysteroFrom(old: ManagedConfig?) = TrysteroConfig(iceServers = old?.iceServers?.takeIf { it.isNotEmpty() } ?: TrysteroConfig().iceServers, forceRelay = old?.forceRelay ?: false)
    fun changeMembership(albumId: String, ids: Set<String>, present: Boolean) = edit { catalog ->
        withMembership(catalog, albumId, ids, present)
    }
    private fun withMembership(catalog: Catalog, albumId: String, ids: Set<String>, present: Boolean): Catalog {
        val album = requireNotNull(catalog.albums[albumId])
        require(!present || ids.none { album.state.entries[it]?.purged == true }) { "This original was deleted for everyone and cannot be re-added to this album" }
        val revision = album.state.next(catalog.device.id)
        val entries = album.state.entries + ids.associateWith { album.state.entries[it]?.takeIf { entry -> entry.purged } ?: AlbumEntry(present, revision) }
        require(entries.size <= MAX_ALBUM_ITEMS) { "An album can hold 2,000 photo entries in this release" }
        return catalog.copy(albums = catalog.albums + (albumId to album.copy(state = album.state.copy(entries = entries))), photos = catalog.photos.mapValues { (id, photo) -> if (id !in ids) photo else photo.copy(sharedWith = photo.sharedWith.orEmpty() + albumId, retained = photo.retained || !present) })
    }
    fun deleteAlbum(id: String) = edit { catalog -> catalog.copy(albums = catalog.albums - id, photos = catalog.photos.mapValues { (_, photo) -> if (id in photo.sharedWith.orEmpty()) photo.copy(retained = true) else photo }) }
    @Synchronized fun deleteForEveryone(albumId: String, ids: Set<String>) {
        edit { catalog ->
            val album = requireNotNull(catalog.albums[albumId]); require(ids.isNotEmpty() && ids.all { it in album.state.entries })
            val newly = ids - album.state.purgedIds(); val revision = album.state.next(catalog.device.id).also { it.validate() }
            val entries = album.state.entries + newly.associateWith { AlbumEntry(false, revision, purged = true) }
            applyPurges(catalog.copy(albums = catalog.albums + (albumId to album.copy(state = album.state.copy(entries = entries)))), albumId, newly, true)
        }
        drainPurges()
    }
    private fun applyPurges(catalog: Catalog, albumId: String, ids: Set<String>, requestedHere: Boolean): Catalog {
        val stillUsed = catalog.albums.values.flatMap { it.state.activeIds() }.toSet()
        val remove = ids.filter { id -> val photo = catalog.photos[id]; id !in stillUsed && photo != null && albumId in photo.sharedWith.orEmpty() && (requestedHere || !photo.retained) }.toSet()
        return catalog.copy(photos = catalog.photos - remove, pendingPurges = catalog.pendingPurges + remove)
    }
    @Synchronized private fun drainPurges() {
        val done = mutableSetOf<String>()
        for (id in state.value.pendingPurges) {
            requireHash(id)
            if (state.value.photos.containsKey(id)) { done.add(id); continue }
            val file = original(id); val preview = File(directory, "$id.jpg")
            if ((!file.exists() || file.delete()) && (!preview.exists() || preview.delete())) done.add(id)
        }
        if (done.isNotEmpty()) edit { it.copy(pendingPurges = it.pendingPurges - done) }
        check(state.value.pendingPurges.isEmpty()) { "Original deletion is pending; check device storage and retry sync" }
    }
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
    fun prepareFaces(id: String) = edit { People.prepare(it, id) }
    fun applyFaceEmbeddings(id: String, generation: String, descriptors: Map<String, String?>, error: String?) = edit { People.apply(it, id, generation, descriptors, error) }
    fun renamePerson(id: String, name: String) = edit { People.rename(it, id, name) }
    fun assignFace(photoId: String, faceId: String, personId: String?, name: String = "") = edit { People.assign(it, photoId, faceId, personId, name) }
    fun mergePeople(source: String, target: String) = edit { People.merge(it, source, target) }
    fun retryFaces(id: String) = edit { People.retry(it, id) }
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
        val galleryDate = PhonePhotos.galleryDate(context, uri)
        val source = originalUri(uri)
        val input = runCatching { context.contentResolver.openInputStream(source) }.getOrElse { context.contentResolver.openInputStream(uri) }
        val bytes = requireNotNull(input).use { stream ->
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
                    val captured = galleryDate ?: metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { value -> runCatching { SimpleDateFormat("yyyyMMdd'T'HHmmss.SSSX", Locale.US).apply { isLenient = false }.parse(value)?.time }.getOrNull() }?.takeIf { it in 0..8_640_000_000_000_000 } ?: System.currentTimeMillis()
                    val info = PhotoInfo(Crypto.hash(bytes), name.limited(240), mime, width, height, bytes.size, captured)
                    storePhoto(info, bytes, state.value.device, albumId); finishImport(info.id, uri, galleryDate)
                    if (albumId != null) changeMembership(albumId, setOf(info.id), true)
                } finally { metadata.release() }
            } finally { temporary.delete() }
            return
        }
        val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
        val exif = runCatching { ExifInterface(bytes.inputStream()) }.getOrNull()
        val date = galleryDate ?: exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { runCatching { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time }.getOrNull() }?.takeIf { it in 0..8_640_000_000_000_000 } ?: System.currentTimeMillis()
        val info = PhotoInfo(Crypto.hash(bytes), name.limited(240), context.contentResolver.getType(uri) ?: dimensions.outMimeType ?: "image/jpeg", dimensions.outWidth, dimensions.outHeight, bytes.size, date)
        storePhoto(info, bytes, state.value.device, albumId)
        finishImport(info.id, uri, galleryDate)
        if (albumId != null) changeMembership(albumId, setOf(info.id), true)
    }
    private fun originalUri(uri: Uri): Uri = if (Build.VERSION.SDK_INT >= 29 && uri.authority == MediaStore.AUTHORITY && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) MediaStore.setRequireOriginal(uri) else uri

    private fun finishImport(id: String, uri: Uri, galleryDate: Long?) = changePhoto(id) { photo ->
        photo.copy(info = photo.info.copy(takenAt = galleryDate ?: photo.info.takenAt), trashedAt = null, deviceUri = deviceUri(uri) ?: photo.deviceUri)
    }

    fun repairImportedDates() {
        val corrections = mutableMapOf<String, Pair<Photo, Long>>()
        for (photo in state.value.photos.values) {
            val uri = photo.deviceUri?.let(Uri::parse) ?: continue
            // Old imports without a capture date were stamped immediately before storage.
            if (kotlin.math.abs(photo.importedAt - photo.info.takenAt) > 300_000) continue
            val date = PhonePhotos.galleryDate(context, uri) ?: continue
            if (date == photo.info.takenAt) continue
            // MediaStore can reuse an ID. Verify the source before rewriting a saved date.
            if (listOf(originalUri(uri), uri).distinct().any { matchesOriginal(it, photo) }) corrections[photo.info.id] = photo to date
        }
        if (corrections.isNotEmpty()) edit { catalog -> catalog.copy(photos = catalog.photos.mapValues { (id, current) ->
            val correction = corrections[id]
            if (correction != null && current.deviceUri == correction.first.deviceUri && current.info.takenAt == correction.first.info.takenAt)
                current.copy(info = current.info.copy(takenAt = correction.second)) else current
        }) }
    }

    private fun matchesOriginal(uri: Uri, photo: Photo): Boolean = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > photo.info.size) return@use false
                digest.update(buffer, 0, count)
            }
            total == photo.info.size.toLong() && digest.digest().hex() == photo.info.id
        } == true
    } catch (_: Exception) { false }

    private fun deviceUri(uri: Uri): String? {
        if (uri.authority != MediaStore.AUTHORITY || uri.pathSegments.firstOrNull() != "external") return null
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        return android.content.ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id).toString()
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
