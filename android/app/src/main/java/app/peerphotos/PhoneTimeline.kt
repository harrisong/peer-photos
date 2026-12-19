package app.peerphotos

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.peerphotos.core.Catalog
import app.peerphotos.core.Photo
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date

private data class TimelineTile(val key: String, val date: Long, val name: String, val video: Boolean, val phone: PhonePhoto? = null, val favorite: Boolean = false)

@Composable fun PhoneTimeline(catalog: Catalog, saved: List<Photo>, library: Library, query: String, share: (Photo) -> Unit, work: (() -> Unit) -> Unit, choosePhotos: () -> Unit, add: (Uri, String) -> Unit, openPlaces: () -> Unit, addSelection: (Set<String>, List<Uri>, String?) -> Unit) {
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
    var devices by remember { mutableStateOf(emptyList<PhonePhoto>()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(allowed, revision, accessRevision) {
        loading = true; error = null
        try {
            val page = if (allowed) withContext(Dispatchers.IO) { PhonePhotos.page(context, null, 0, Int.MAX_VALUE) } else emptyList()
            devices = page
        } catch (_: SecurityException) { devices = emptyList(); error = "Photo access changed." }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { devices = emptyList(); error = "Could not load phone photos." }
        finally { loading = false }
    }
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.LONG) }
    val tiles = remember(saved, devices, allowed, query, catalog.photos) {
        val linked = catalog.photos.values.mapNotNull { it.deviceUri }.toSet()
        val originals = saved.map { TimelineTile(it.info.id, it.info.takenAt, it.info.caption.ifBlank { it.info.fileName }, it.info.isVideo, favorite = it.favorite) }
        val local = if (!allowed) emptyList() else devices.filter { it.uri.toString() !in linked && (query.isBlank() || it.name.contains(query, true) || dateFormat.format(Date(it.takenAt)).contains(query, true)) }
        (originals + local.map { TimelineTile(it.uri.toString(), it.takenAt, it.name, it.video, it) }).sortedByDescending { it.date }
    }
    var opened by remember { mutableStateOf<String?>(null) }
    if (!allowed) Row {
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) { Text("Allow photo access") }
        TextButton(onClick = choosePhotos) { Text("Choose photos") }
    }
    else if (PhonePhotos.limited(context)) TextButton(onClick = { permission.launch(PhonePhotos.permissions()) }) { Text("Manage photo access") }
    error?.let { Text(it) }
    if (tiles.isEmpty() && !loading) Text(if (query.isBlank()) "No photos yet" else "No matching photos", Modifier.padding(20.dp))
    val groups = remember(tiles) { tiles.groupBy { dateFormat.format(Date(it.date)) } }
    var selected by remember(query) { mutableStateOf(emptySet<String>()) }
    var choosingAlbum by remember { mutableStateOf(false) }
    fun toggle(key: String) { selected = if (key in selected) selected - key else selected + key }
    BackHandler(selected.isNotEmpty() && !choosingAlbum) { selected = emptySet() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (selected.isEmpty()) TextButton(onClick = openPlaces) { Text("Browse by place") }
        else {
            Text("${selected.size} selected", Modifier.weight(1f).padding(start = 12.dp))
            TextButton(onClick = { selected = emptySet() }) { Text("Clear") }
            Button(onClick = { choosingAlbum = true }) { Text("Add to album") }
        }
    }
    fun submit(target: String?) {
        val (phone, savedIds) = selected.partition { it.startsWith("content://") }
        addSelection(savedIds.toSet(), phone.map(Uri::parse), target)
        choosingAlbum = false; selected = emptySet()
    }
    var pendingTarget by remember { mutableStateOf<String?>(null) }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { submit(pendingTarget) }
    fun addTo(target: String?) {
        if (selected.any { it.startsWith("content://") } && android.os.Build.VERSION.SDK_INT >= 29 &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingTarget = target
            locationPermission.launch(android.Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else submit(target)
    }
    if (choosingAlbum) AlertDialog(onDismissRequest = { choosingAlbum = false }, title = { Text("Add ${selected.size} items to album") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            TextButton(onClick = { addTo(null) }) { Text("Create new album") }
            catalog.albums.values.sortedBy { it.state.title }.forEach { album ->
                TextButton(onClick = { addTo(album.state.id) }) { Text(album.state.title) }
            }
        } }, confirmButton = { TextButton(onClick = { choosingAlbum = false }) { Text("Cancel") } })
    val grid = rememberLazyGridState()
    val keys = remember(groups) { groups.values.flatten().map { it.key } }
    val gesture = Modifier.dragSelect(grid, keys, selected) { selected = it }
    val months = remember(groups) {
        val zone = ZoneId.systemDefault()
        buildList<TimelineMonth> {
            var index = 0
            for (items in groups.values) {
                val month = java.time.YearMonth.from(Instant.ofEpochMilli(items.first().date).atZone(zone))
                if (lastOrNull()?.month != month) add(TimelineMonth(month, index))
                index += 1 + items.size // Each day has a header in the lazy grid.
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Adaptive(110.dp), modifier = gesture, state = grid, contentPadding = PaddingValues(bottom = 100.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            groups.forEach { (date, items) ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(date, Modifier.weight(1f).padding(12.dp), style = MaterialTheme.typography.titleSmall)
                        val clear = items.all { it.key in selected }
                        DaySelectionButton(date, clear) {
                            val dayKeys = items.mapTo(mutableSetOf()) { it.key }
                            selected = if (clear) selected - dayKeys else selected + dayKeys
                        }
                    }
                }
                items(items, key = { it.key }) { tile ->
                    Box(Modifier.aspectRatio(1f).clickable { if (selected.isEmpty()) opened = tile.key else toggle(tile.key) }) {
                        AsyncImage(tile.phone?.uri ?: library.thumbnail(tile.key), tile.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (selected.isNotEmpty()) CircularCheckbox(tile.key in selected, Modifier.align(Alignment.TopEnd).padding(4.dp))
                        if (tile.video || tile.favorite) Text(if (tile.video) "▶" else "★", Modifier.align(Alignment.BottomEnd).padding(6.dp), color = androidx.compose.ui.graphics.Color.White)
                    }
                }
            }
        }
        TimelineScrollDial(grid, months, Modifier.align(Alignment.CenterEnd))
    }
    opened?.let { initial ->
        PhotoViewer(tiles.map { it.key }, initial, library, catalog, null, { opened = null }, share, work,
            devices.associateBy { it.uri.toString() }, add)
    }
}
