package app.peerphotos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.peerphotos.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FaceOccurrence(val photo: Photo, val face: IndexedFace)
data class PersonGroup(val person: Person, val faces: List<FaceOccurrence>) { val photos get() = faces.map { it.photo }.distinctBy { it.info.id }.sortedByDescending { it.info.takenAt } }
fun personGroups(catalog: Catalog) = catalog.photos.values.filter { it.trashedAt == null && !it.archived }.flatMap { photo -> photo.faceIndex?.faces.orEmpty().filter { photo.faceIndex?.status != "pending" || it.manual }.map { FaceOccurrence(photo, it) } }
    .groupBy { it.face.personId }.mapNotNull { (id, faces) -> catalog.people[id]?.let { PersonGroup(it, faces) } }.sortedWith(compareBy<PersonGroup> { it.person.name.isBlank() }.thenBy { it.person.name.lowercase() }.thenBy { it.person.createdAt })

@Composable fun FacePortrait(occurrence: FaceOccurrence, library: Library, modifier: Modifier = Modifier) {
    val bitmap by produceState<Bitmap?>(null, occurrence.face.id) {
        value = withContext(Dispatchers.IO) { runCatching {
            val file = library.thumbnail(occurrence.photo.info.id)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1; while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 600) sample *= 2
            val image = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatching null
            val face = occurrence.face.box
            val x = (face.x * image.width).toInt().coerceIn(0, image.width - 1); val y = (face.y * image.height).toInt().coerceIn(0, image.height - 1)
            val width = (face.width * image.width).toInt().coerceIn(1, image.width - x); val height = (face.height * image.height).toInt().coerceIn(1, image.height - y)
            Bitmap.createBitmap(image, x, y, width, height).also { if (it !== image) image.recycle() }
        }.getOrNull() }
    }
    Surface(modifier.clip(CircleShape), color = MaterialTheme.colorScheme.secondaryContainer) {
        bitmap?.let { Image(it.asImageBitmap(), "Detected face", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable fun PeopleScreen(catalog: Catalog, library: Library, open: (String, List<String>) -> Unit) {
    val groups = remember(catalog) { personGroups(catalog) }
    var selected by remember { mutableStateOf<String?>(null) }; var naming by remember { mutableStateOf<String?>(null) }
    var merging by remember { mutableStateOf(false) }; var target by remember { mutableStateOf<String?>(null) }; var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope(); val group = groups.firstOrNull { it.person.id == selected }
    val pending = catalog.photos.values.count { it.trashedAt == null && it.insights?.faces?.isNotEmpty() == true && (it.faceIndex == null || it.faceIndex?.status == "pending") }
    Column(Modifier.fillMaxSize()) {
        Text("Groups are matched on this device. Name a person once to index their photos; correct mistakes from a photo's face list.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        if (pending > 0) Text("Grouping faces · $pending photos remaining", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        if (group != null) {
            TextButton(onClick = { selected = null }) { Text("All people") }
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FacePortrait(group.faces.first(), library, Modifier.size(64.dp))
                Column { Text(group.person.name.ifBlank { "Unnamed person" }, style = MaterialTheme.typography.titleLarge); Text("${group.photos.size} photos") }
            }
            Row(Modifier.padding(horizontal = 16.dp).horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { naming = group.person.id }) { Text(if (group.person.name.isBlank()) "Name person" else "Rename person") }
                TextButton(enabled = groups.size > 1, onClick = { merging = true; target = null }) { Text("Merge people") }
            }
            PhotoGrid(group.photos, library, { id -> open(id, group.photos.map { it.info.id }) }, Modifier.weight(1f))
        } else {
            if (groups.isEmpty()) Text(if (pending > 0) "People will appear as face matching completes." else "No people indexed yet. Photos with detected faces appear here after local matching.", Modifier.padding(24.dp))
            LazyVerticalGrid(GridCells.Adaptive(130.dp), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items(groups, key = { it.person.id }) { item -> Column(Modifier.clickable { selected = item.person.id }, horizontalAlignment = Alignment.CenterHorizontally) {
                    FacePortrait(item.faces.first(), library, Modifier.size(100.dp)); Text(item.person.name.ifBlank { "Unnamed person" }, Modifier.padding(top = 8.dp)); Text("${item.photos.size} photos", style = MaterialTheme.typography.bodySmall)
                } }
            }
        }
    }
    naming?.let { PersonEditorDialog(it, catalog, library, dismiss = { naming = null }) }
    if (merging && group != null) AlertDialog(onDismissRequest = { merging = false }, title = { Text("Merge people") }, text = {
        Column { Text("Move this person's faces into the selected group. The selected name is kept."); LazyColumn(Modifier.heightIn(max = 260.dp)) { items(groups.filter { it.person.id != group.person.id }, key = { it.person.id }) { item ->
            FilterChip(target == item.person.id, { target = item.person.id }, label = { Text("${item.person.name.ifBlank { "Unnamed person" }} · ${item.photos.size} photos") })
        } }; error?.let { Text(it, color = MaterialTheme.colorScheme.error) } }
    }, confirmButton = { TextButton(enabled = target != null, onClick = { val destination = target ?: return@TextButton; scope.launch { try { withContext(Dispatchers.IO) { library.mergePeople(group.person.id, destination) }; selected = destination; merging = false } catch (failure: Exception) { error = failure.message } } }) { Text("Merge groups") } }, dismissButton = { TextButton(onClick = { merging = false }) { Text("Cancel") } })
}

@Composable fun PersonEditorDialog(personId: String, catalog: Catalog, library: Library, photoId: String? = null, faceId: String? = null, dismiss: () -> Unit) {
    var name by remember(personId) { mutableStateOf(catalog.people[personId]?.name ?: "") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun perform(action: () -> Unit) { busy = true; scope.launch { try { withContext(Dispatchers.IO) { action() }; dismiss() } catch (failure: Exception) { error = failure.message } finally { busy = false } } }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Name this person") }, text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("The name applies to this person's group and local photo search.")
        OutlinedTextField(name, { name = it.limited(80) }, label = { Text("Person name") }, singleLine = true)
        if (photoId != null && faceId != null) {
            Text("Wrong match?", style = MaterialTheme.typography.titleSmall)
            TextButton(enabled = !busy, onClick = { perform { library.assignFace(photoId, faceId, null) } }) { Text("This is someone else") }
            OutlinedTextField(query, { query = it }, label = { Text("Find a person") }, singleLine = true)
            LazyColumn(Modifier.heightIn(max = 200.dp)) { items(catalog.people.values.filter { it.id != personId && (query.isBlank() || it.name.contains(query, ignoreCase = true)) }.sortedBy { it.name.lowercase() }, key = { it.id }) { person ->
                TextButton(enabled = !busy, onClick = { perform { library.assignFace(photoId, faceId, person.id) } }) { Text(person.name.ifBlank { "Unnamed person" }) }
            } }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }, confirmButton = { TextButton(enabled = !busy && name.isNotBlank(), onClick = { perform { library.renamePerson(personId, name) } }) { Text("Save name") } }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable fun FacePeopleStrip(photo: Photo, catalog: Catalog, library: Library) {
    if (photo.insights?.faces.isNullOrEmpty()) return
    var editing by remember(photo.info.id) { mutableStateOf<String?>(null) }; var error by remember { mutableStateOf<String?>(null) }; val index = photo.faceIndex
    Column(Modifier.padding(horizontal = 12.dp)) {
        Text(if (index == null || index.status == "pending") "People · matching locally…" else "People · tap a face to name or correct it", style = MaterialTheme.typography.labelSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
            items(index?.faces.orEmpty(), key = { it.id }) { face ->
                OutlinedButton(onClick = { editing = face.id }, contentPadding = PaddingValues(5.dp)) {
                    FacePortrait(FaceOccurrence(photo, face), library, Modifier.size(32.dp)); Spacer(Modifier.width(6.dp)); Text(catalog.people[face.personId]?.name?.ifBlank { "Add name" } ?: "Add name")
                }
            }
        }
        if (index?.error != null) { val scope = rememberCoroutineScope(); TextButton(onClick = { scope.launch { try { withContext(Dispatchers.IO) { library.retryFaces(photo.info.id) } } catch (failure: Exception) { error = failure.message } } }) { Text("Retry face matching") } }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
    index?.faces?.firstOrNull { it.id == editing }?.let { face -> PersonEditorDialog(face.personId, catalog, library, photo.info.id, face.id) { editing = null } }
}
