package app.peerphotos

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.peerphotos.core.GeoPoint
import app.peerphotos.core.limited
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import app.peerphotos.core.Photo
import android.location.Location
import androidx.activity.compose.BackHandler
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import java.text.DateFormat
import java.util.Date
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

internal fun placeKey(point: GeoPoint, names: Map<String, String>): String {
    var key = "%.6f,%.6f".format(Locale.ROOT, point.latitude, point.longitude)
    var nearest = 5000f
    val distance = FloatArray(1)
    for (candidate in names.keys.sorted()) {
        val parts = candidate.split(','); if (parts.size != 2) continue
        val latitude = parts[0].toDoubleOrNull() ?: continue
        val longitude = parts[1].toDoubleOrNull() ?: continue
        Location.distanceBetween(point.latitude, point.longitude, latitude, longitude, distance)
        if (distance[0] <= nearest) { nearest = distance[0]; key = candidate }
    }
    return key
}

internal val Photo.nearbyCity: String? get() = insights?.nearbyCity ?: semanticTags?.nearbyCity

internal fun Photo.placeName(names: Map<String, String>): String? {
    val custom = insights?.location?.takeIf { names.isNotEmpty() }?.let { names[placeKey(it, names)] }
    return custom ?: nearbyCity
}

@Composable fun PlaceGroups(photos: List<Photo>, library: Library, open: (String, List<String>) -> Unit, create: (Set<String>) -> Unit) {
    val catalog by library.state.collectAsState()
    val names = catalog.placeNames
    val scope = rememberCoroutineScope()
    val groups = remember(photos) {
        val groups = mutableListOf<MutableList<Photo>>()
        val distance = FloatArray(1)
        for (photo in photos.sortedWith(compareByDescending<Photo> { it.info.takenAt }.thenBy { it.info.id })) {
            val point = photo.insights?.location?.takeIf { it.valid() } ?: continue
            val group = groups.firstOrNull {
                val anchor = it.first().insights!!.location!!
                Location.distanceBetween(anchor.latitude, anchor.longitude, point.latitude, point.longitude, distance)
                distance[0] <= 5000
            }
            if (group == null) groups.add(mutableListOf(photo)) else group.add(photo)
        }
        groups
    }
    var selected by remember { mutableStateOf<String?>(null) }
    val group = groups.find { it.first().info.id == selected }
    if (group != null) {
        BackHandler { selected = null }
        val ids = group.map { it.info.id }
        val point = group.first().insights!!.location!!
        val key = placeKey(point, names)
        val name = names[key]
        var editing by remember(selected) { mutableStateOf(false) }
        var draft by remember(selected) { mutableStateOf("") }
        var failure by remember(selected) { mutableStateOf<String?>(null) }
        Row {
            Text(name ?: group.first().nearbyCity ?: key.replace(",", ", "), Modifier.weight(1f).padding(12.dp), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { draft = name.orEmpty(); failure = null; editing = true }) { Text(if (name == null) "Name place" else "Rename place") }
        }
        if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("Name place") }, text = {
            Column { OutlinedTextField(draft, { draft = it.limited(120) }, label = { Text("Place name") }, singleLine = true)
                Text("${key.replace(",", ", ")} · Leave blank to remove the local name.", style = MaterialTheme.typography.bodySmall)
                failure?.let { Text(it) }
            }
        }, confirmButton = { TextButton(onClick = {
            val value = draft.trim(); scope.launch {
                try { withContext(Dispatchers.IO) { library.edit { c -> c.copy(placeNames = if (value.isEmpty()) c.placeNames - key else c.placeNames + (key to value)) } }; editing = false }
                catch (e: Exception) { failure = e.localizedMessage ?: "Could not save place name" }
            }
        }) { Text("Save name") } }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
        var chooseDays by remember(selected) { mutableStateOf(false) }
        if (chooseDays) PhotoSelection(group, library, { chooseDays = false }, "Create album") { selectedIds ->
            chooseDays = false; create(selectedIds)
        }
        Row { TextButton(onClick = { selected = null }) { Text("All places") }; Button(onClick = { create(ids.toSet()) }) { Text("Create album") } }
        TextButton(onClick = { chooseDays = true }) { Text("Choose trip days or photos") }
        PhotoGrid(group, library, onOpen = { open(it, ids) })
    } else if (groups.isEmpty()) Text("No photos with a location yet", Modifier.padding(20.dp))
    else LazyColumn { items(groups, key = { it.first().info.id }) { place ->
        val cover = place.first(); val point = cover.insights!!.location!!
        ListItem(modifier = Modifier.clickable { selected = cover.info.id },
            leadingContent = { AsyncImage(library.thumbnail(cover.info.id), null, Modifier.size(64.dp), contentScale = ContentScale.Crop) },
            headlineContent = { Text(cover.placeName(names) ?: "%.3f, %.3f".format(point.latitude, point.longitude)) },
            supportingContent = { Text("${DateFormat.getDateInstance().format(Date(cover.info.takenAt))} · ${place.size} photos") })
    } }
}

@Composable fun PhotoPlaces(photos: List<Photo>, names: Map<String, String>, open: (String) -> Unit, modifier: Modifier = Modifier) {
    val located = photos.filter { it.insights?.location?.valid() == true }
    if (located.isEmpty()) { Column(modifier.padding(24.dp)) { Text("No GPS-tagged photos yet", style = MaterialTheme.typography.titleLarge); Text("Photos with embedded latitude and longitude appear here after local indexing. Some gallery apps remove GPS tags when sharing files.", Modifier.padding(top = 12.dp)) }; return }
    val context = LocalContext.current; val owner = LocalLifecycleOwner.current
    val view = remember { MapLibre.getInstance(context); MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }; var ready by remember { mutableStateOf(false) }
    val currentOpen by rememberUpdatedState(open)
    val markerPhotos = remember { mutableMapOf<Long, String>() }
    DisposableEffect(view, owner) {
        var active = true; var fallback = false
        view.getMapAsync { value -> if (active) {
            map = value
            value.setOnMarkerClickListener { marker -> markerPhotos[marker.id]?.let(currentOpen); true }
            view.addOnDidFailLoadingMapListener { if (active && !fallback) { fallback = true; value.setStyle(Style.Builder().fromJson("""{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#dce4e8"}}]}""")) { if (active) ready = true } } }
            value.setStyle(Style.Builder().fromUri("https://tiles.openfreemap.org/styles/liberty")) { if (active) ready = true }
        } }
        val observer = LifecycleEventObserver { _, event -> when (event) { Lifecycle.Event.ON_START -> view.onStart(); Lifecycle.Event.ON_RESUME -> view.onResume(); Lifecycle.Event.ON_PAUSE -> view.onPause(); Lifecycle.Event.ON_STOP -> view.onStop(); else -> Unit } }
        owner.lifecycle.addObserver(observer)
        onDispose { active = false; owner.lifecycle.removeObserver(observer); view.onPause(); view.onStop(); view.onDestroy() }
    }
    val signature = located.joinToString { "${it.info.id}:${it.insights?.location}:${it.nearbyCity}" }
    LaunchedEffect(map, ready, signature, names) {
        val value = map ?: return@LaunchedEffect; if (!ready) return@LaunchedEffect
        value.clear(); markerPhotos.clear()
        val points = located.map { photo ->
            val location = photo.insights!!.location!!; val point = LatLng(location.latitude, location.longitude)
            val marker = value.addMarker(MarkerOptions().position(point).title(photo.placeName(names) ?: photo.info.fileName).snippet("%.6f, %.6f".format(location.latitude, location.longitude)))
            markerPhotos[marker.id] = photo.info.id; point
        }
        if (points.size == 1) value.moveCamera(CameraUpdateFactory.newLatLngZoom(points.first(), 13.0))
        else value.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points).build(), 48))
    }
    Column(modifier.fillMaxSize()) {
        Text("${located.size} GPS-tagged photos · map tiles load when online", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().weight(1f))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) { items(located, key = { it.info.id }) { photo ->
            val location = photo.insights!!.location!!
            ListItem(modifier = Modifier.clickable { open(photo.info.id) }, headlineContent = { Text(photo.info.fileName) }, supportingContent = {
                Column {
                    photo.placeName(names)?.let { Text(it) }
                    Text("%.6f, %.6f".format(location.latitude, location.longitude) + (location.altitude?.let { " · %.0f m".format(it) } ?: ""))
                }
            })
        } }
    }
}
