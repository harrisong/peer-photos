package app.peerphotos

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PhonePhoto(val uri: Uri, val name: String, val takenAt: Long, val video: Boolean)
data class PhoneFolder(val id: String, val name: String)
object PhonePhotos {
    private val collection get() = MediaStore.Files.getContentUri("external")
    private const val mediaSelection = "(media_type = 1 OR media_type = 3)"
    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    fun canRead(context: Context) = permissions().any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    fun importPermissions() = permissions() + if (Build.VERSION.SDK_INT >= 29) arrayOf(Manifest.permission.ACCESS_MEDIA_LOCATION) else emptyArray()
    fun limited(context: Context) = Build.VERSION.SDK_INT >= 33 && (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED)
    private fun galleryDate(taken: Long, addedSeconds: Long): Long? =
        taken.takeIf { it in 1..8_640_000_000_000_000L }
            ?: addedSeconds.takeIf { it in 1..8_640_000_000_000L }?.times(1000)

    fun galleryDate(context: Context, uri: Uri): Long? {
        if (uri.authority != MediaStore.AUTHORITY) return null
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED), null, null, null)?.use {
                if (it.moveToFirst()) galleryDate(it.getLong(0), it.getLong(1)) else null
            }
        } catch (_: RuntimeException) { null } // Some picker providers do not expose these columns.
    }
    fun folders(context: Context): List<PhoneFolder> {
        val result = linkedMapOf<String, String>()
        context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media.BUCKET_ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME), mediaSelection, null, null)?.use { cursor ->
            while (cursor.moveToNext()) result[cursor.getString(0) ?: ""] = cursor.getString(1) ?: "Photos"
        }
        return result.map { PhoneFolder(it.key, it.value) }.sortedBy { it.name.lowercase() }
    }
    fun page(context: Context, folder: String?, offset: Int, limit: Int = 200, day: LongRange? = null): List<PhonePhoto> {
        val result = mutableListOf<PhonePhoto>()
        context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.Images.Media.DATE_TAKEN),
            mediaSelection + (day?.let { " AND ((datetaken BETWEEN ${it.first} AND ${it.last}) OR ((datetaken IS NULL OR datetaken <= 0) AND date_added BETWEEN ${it.first / 1000} AND ${it.last / 1000}))" } ?: "") + (folder?.let { " AND ${MediaStore.Images.Media.BUCKET_ID} = ?" } ?: ""), folder?.let { arrayOf(it) }, "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC")?.use { cursor ->
            if (offset > 0 && !cursor.moveToPosition(offset - 1)) return result
            while (result.size < limit && cursor.moveToNext()) result.add(PhonePhoto(ContentUris.withAppendedId(collection, cursor.getLong(0)), cursor.getString(1) ?: "Photo", galleryDate(cursor.getLong(4), cursor.getLong(2)) ?: 0L, cursor.getInt(3) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO))
        }
        return result
    }
}

@Composable fun mediaStoreRevision(): Int {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(context, lifecycle) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) { revision++ } }
        context.contentResolver.registerContentObserver(Uri.parse("content://${MediaStore.AUTHORITY}"), true, observer)
        val listener = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.lifecycle.addObserver(listener)
        onDispose { context.contentResolver.unregisterContentObserver(observer); lifecycle.lifecycle.removeObserver(listener) }
    }
    return revision
}

/** Browses MediaStore thumbnails only. Originals are copied only after selection. */
@Composable fun PhonePhotoBrowser(add: (List<Uri>) -> Unit, systemPicker: () -> Unit) {
    val context = LocalContext.current
    val revision = mediaStoreRevision()
    var accessRevision by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(PhonePhotos.canRead(context)) }
    var photos by remember { mutableStateOf(emptyList<PhonePhoto>()) }
    var folders by remember { mutableStateOf(emptyList<PhoneFolder>()) }
    var folder by remember { mutableStateOf<String?>(null) }
    var pages by remember { mutableIntStateOf(1) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(emptySet<Uri>()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { accessRevision++ }
    val metadataPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { add(selected.toList()); selected = emptySet() }
    LaunchedEffect(revision, accessRevision, folder, pages) {
        granted = PhonePhotos.canRead(context)
        if (!granted) { photos = emptyList(); selected = emptySet(); return@LaunchedEffect }
        loading = true; error = null
        try {
            val result = withContext(Dispatchers.IO) { PhonePhotos.folders(context) to PhonePhotos.page(context, folder, 0, pages * 200 + 1) }
            folders = result.first; more = result.second.size > pages * 200; photos = result.second.take(pages * 200)
        } catch (_: SecurityException) { granted = PhonePhotos.canRead(context); photos = emptyList(); selected = emptySet(); error = "Photo access changed. Choose which photos PeerPhotos can see." }
        catch (failure: Exception) { error = failure.message ?: "Could not read phone photos" }
        finally { loading = false }
    }
    Column(Modifier.fillMaxSize()) {
        if (!granted) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { permission.launch(PhonePhotos.importPermissions()) }) { Text("Allow photo access") }
                OutlinedButton(onClick = systemPicker) { Text("Choose photos") }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Button(enabled = selected.isNotEmpty(), onClick = {
                    if (Build.VERSION.SDK_INT >= 29 && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) metadataPermission.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                    else { add(selected.toList()); selected = emptySet() }
                }) { Text("Add photos") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                if (PhonePhotos.limited(context)) TextButton(onClick = { permission.launch(PhonePhotos.permissions()) }) { Text("Manage selected-photo access") }
                TextButton(onClick = systemPicker) { Text("Browse more photos") }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(folder == null, { folder = null; pages = 1 }, label = { Text("All folders") }) }
                items(folders, key = { it.id }) { item -> FilterChip(folder == item.id, { folder = item.id; pages = 1 }, label = { Text(item.name) }) }
            }
            if (loading) Text("Loading photos…", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            if (photos.isEmpty() && !loading) Text("No accessible photos in this folder. Try the Android photo picker or allow more photos.", Modifier.padding(20.dp))
            val grid = rememberLazyGridState()
            val keys = remember(photos) { photos.map { it.uri } }
            LazyVerticalGrid(GridCells.Adaptive(105.dp), Modifier.weight(1f).dragSelect(grid, keys, selected) { selected = it }, state = grid, contentPadding = PaddingValues(bottom = 96.dp)) {
                items(photos, key = { it.uri }) { photo ->
                    Box(Modifier.padding(2.dp).aspectRatio(1f).clickable { selected = if (photo.uri in selected) selected - photo.uri else selected + photo.uri }) {
                        AsyncImage(photo.uri, photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        CircularCheckbox(photo.uri in selected, Modifier.align(Alignment.TopEnd).padding(4.dp))
                    }
                }
                if (more) item(span = { GridItemSpan(maxLineSpan) }) { TextButton(enabled = !loading, onClick = { pages++ }) { Text("Load more photos") } }
            }
        }
        error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
    }
}
