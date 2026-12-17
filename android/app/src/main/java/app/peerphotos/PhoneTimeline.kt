package app.peerphotos

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.peerphotos.core.Catalog
import app.peerphotos.core.Photo
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private data class TimelineTile(val key: String, val date: Long, val name: String, val video: Boolean, val phone: PhonePhoto? = null, val favorite: Boolean = false)

@Composable fun PhoneTimeline(catalog: Catalog, saved: List<Photo>, library: Library, query: String, openSaved: (String) -> Unit, choosePhotos: () -> Unit, add: (Uri, String) -> Unit) {
    val context = LocalContext.current
    val revision = mediaStoreRevision()
    var accessRevision by remember { mutableIntStateOf(0) }
    val allowed = remember(revision, accessRevision) { PhonePhotos.canRead(context) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { accessRevision++ }
    val preferences = remember { context.getSharedPreferences("photo-access", 0) }
    LaunchedEffect(Unit) {
        if (!allowed && !preferences.getBoolean("asked", false)) {
            preferences.edit().putBoolean("asked", true).apply()
            permission.launch(PhonePhotos.permissions())
        }
    }
    var limit by rememberSaveable { mutableIntStateOf(200) }
    var devices by remember { mutableStateOf(emptyList<PhonePhoto>()) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(allowed, revision, accessRevision, limit) {
        loading = true; error = null
        try {
            val page = if (allowed) withContext(Dispatchers.IO) { PhonePhotos.page(context, null, 0, limit + 1) } else emptyList()
            devices = page.take(limit); more = page.size > limit
        } catch (_: SecurityException) { devices = emptyList(); more = false; error = "Photo access changed." }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { devices = emptyList(); more = false; error = "Could not load phone photos." }
        finally { loading = false }
    }
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.LONG) }
    val tiles = remember(saved, devices, allowed, query, catalog.photos) {
        val linked = catalog.photos.values.mapNotNull { it.deviceUri }.toSet()
        val originals = saved.map { TimelineTile(it.info.id, it.info.takenAt, it.info.caption.ifBlank { it.info.fileName }, it.info.isVideo, favorite = it.favorite) }
        val local = if (!allowed) emptyList() else devices.filter { it.uri.toString() !in linked && (query.isBlank() || it.name.contains(query, true) || dateFormat.format(Date(it.addedAt)).contains(query, true)) }
        (originals + local.map { TimelineTile(it.uri.toString(), it.addedAt, it.name, it.video, it) }).sortedByDescending { it.date }
    }
    var opened by remember { mutableStateOf<Uri?>(null) }
    if (!allowed) Row {
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) { Text("Allow photo access") }
        TextButton(onClick = choosePhotos) { Text("Choose photos") }
    }
    else if (PhonePhotos.limited(context)) TextButton(onClick = { permission.launch(PhonePhotos.permissions()) }) { Text("Manage photo access") }
    error?.let { Text(it) }
    if (tiles.isEmpty() && !loading && !more) Text(if (query.isBlank()) "No photos yet" else "No matching photos", Modifier.padding(20.dp))
    val groups = remember(tiles) { tiles.groupBy { dateFormat.format(Date(it.date)) } }
    LazyVerticalGrid(GridCells.Adaptive(110.dp), contentPadding = PaddingValues(bottom = 100.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        groups.forEach { (date, items) ->
            item(span = { GridItemSpan(maxLineSpan) }) { Text(date, Modifier.padding(16.dp), style = MaterialTheme.typography.titleSmall) }
            items(items, key = { it.key }) { tile ->
                Box(Modifier.aspectRatio(1f).clickable { if (tile.phone != null) opened = tile.phone.uri else openSaved(tile.key) }) {
                    AsyncImage(tile.phone?.uri ?: library.thumbnail(tile.key), tile.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (tile.video || tile.favorite) Text(if (tile.video) "▶" else "★", Modifier.align(Alignment.BottomEnd).padding(6.dp), color = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
        if (more && allowed) item(span = { GridItemSpan(maxLineSpan) }) { TextButton(enabled = !loading, onClick = { limit += 200 }) { Text("Show more photos") } }
    }
    val phoneItems = remember(tiles) { tiles.mapNotNull { it.phone } }
    val index = phoneItems.indexOfFirst { it.uri == opened }
    if (index >= 0) Dialog(onDismissRequest = { opened = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialPage = index, pageCount = { phoneItems.size })
        var choosing by remember { mutableStateOf(false) }
        Surface(Modifier.fillMaxSize()) { Column(Modifier.systemBarsPadding()) {
            Row { TextButton(onClick = { opened = null }) { Text("Close") }; TextButton(onClick = { choosing = true }) { Text("Add to album") } }
            HorizontalPager(pager, Modifier.weight(1f), key = { phoneItems[it].uri.toString() }) { page ->
                val photo = phoneItems[page]
                if (photo.video) VideoOriginalView(photo.uri, page == pager.currentPage, Modifier.fillMaxSize())
                else ZoomImage(photo.uri, photo.name, Modifier.fillMaxSize())
            }
            if (choosing) DropdownMenu(expanded = true, onDismissRequest = { choosing = false }) {
                if (catalog.albums.isEmpty()) DropdownMenuItem(text = { Text("Create an album in Albums first") }, onClick = { choosing = false })
                catalog.albums.values.forEach { album -> DropdownMenuItem(text = { Text(album.state.title) }, onClick = {
                    phoneItems.getOrNull(pager.currentPage)?.let { add(it.uri, album.state.id) }; opened = null
                }) }
            }
        } }
    }
}
