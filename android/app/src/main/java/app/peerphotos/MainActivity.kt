package app.peerphotos

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.view.WindowManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.peerphotos.core.*
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val app get() = application as PeerPhotosApplication
    private var incoming by mutableStateOf<String?>(null)
    private var incomingPhotos by mutableStateOf<List<Uri>>(emptyList())
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        receiveIntent(intent)
        setContent {
            val syncing by app.nearby.busy.collectAsStateWithLifecycle()
            LaunchedEffect(syncing) { if (syncing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            PeerPhotosTheme { PeerPhotosApp(app.library, app.nearby, app.updater, incoming, { incoming = null }, incomingPhotos, { incomingPhotos = emptyList() }, ::shareText, ::sharePhoto) }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receiveIntent(intent) }
    @Suppress("DEPRECATION") private fun receiveIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE) {
            incomingPhotos = (if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty() else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))).filter { it.scheme == "content" }.distinct().take(50)
        } else incoming = intent?.dataString
    }
    override fun onStart() { super.onStart(); app.nearby.start(); app.insights.start(); app.updater.onForeground() }
    override fun onStop() { app.nearby.stop(); app.insights.stop(); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); super.onStop() }
    private fun shareText(text: String) { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }, "Invite to album")) }
    private fun sharePhoto(photo: Photo) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", app.library.export(photo))
        runOnUiThread { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = photo.info.mimeType; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }, "Share photo")) }
    }
}

@Composable fun PeerPhotosTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFFBCC3FF), secondary = Color(0xFF7CD6BC)) else lightColorScheme(primary = Color(0xFF4D5EDB), secondary = Color(0xFF237C66), background = Color(0xFFF9FAFD), surface = Color(0xFFF9FAFD)), content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun PeerPhotosApp(library: Library, nearby: NearbySync, updater: AppUpdater, incoming: String?, consumeLink: () -> Unit, incomingPhotos: List<Uri>, consumePhotos: () -> Unit, share: (String) -> Unit, sharePhoto: (Photo) -> Unit) {
    val context = LocalContext.current
    val catalog by library.state.collectAsStateWithLifecycle()
    val busy by nearby.busy.collectAsStateWithLifecycle()
    val autoStates by nearby.automatic.states.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var syncAlbumId by rememberSaveable { mutableStateOf<String?>(null) }
    var albumId by rememberSaveable { mutableStateOf<String?>(null) }
    var collection by rememberSaveable { mutableStateOf("All photos") }
    var query by rememberSaveable { mutableStateOf("") }
    var newAlbum by remember { mutableStateOf(false) }
    var joinDialog by remember { mutableStateOf(false) }
    var linkText by remember { mutableStateOf("") }
    var pickerAlbum by remember { mutableStateOf<String?>(null) }
    var viewer by remember { mutableStateOf<String?>(null) }
    var viewerIds by remember { mutableStateOf<List<String>?>(null) }
    var choosePhotos by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var deletingAlbum by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var phoneSource by rememberSaveable { mutableStateOf(catalog.photos.isEmpty()) }
    var phonePicker by remember { mutableStateOf(false) }
    var addSources by remember { mutableStateOf(false) }
    var people by remember { mutableStateOf(false) }
    var connectionSettings by remember { mutableStateOf(false) }
    var connectionAlbum by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun work(action: () -> Unit) { scope.launch { try { withContext(Dispatchers.IO) { action() } } catch (error: Exception) { snackbar.showSnackbar(error.message ?: "Please try again") } } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        scope.launch {
            importing = true
            try { withContext(Dispatchers.IO) { uris.forEach { library.importPhoto(it, pickerAlbum) } }; if (uris.isNotEmpty()) { phoneSource = false; phonePicker = false; snackbar.showSnackbar("${uris.size} photos saved on this device") } }
            catch (error: Exception) { snackbar.showSnackbar(error.message ?: "Could not import photos") }
            finally { importing = false }
        }
    }
    val metadataPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    fun importInto(id: String?) {
        pickerAlbum = id
        if (Build.VERSION.SDK_INT >= 29 && context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) metadataPermission.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }
    fun importUris(uris: List<Uri>, id: String?) { scope.launch {
        importing = true; var saved = 0; var failed: String? = null
        withContext(Dispatchers.IO) { uris.take(50).forEach { uri -> try { library.importPhoto(uri, id); saved++ } catch (error: Exception) { failed = error.message } } }
        importing = false; phonePicker = false; if (id == null) phoneSource = false
        snackbar.showSnackbar("$saved photos added" + (failed?.let { ". $it" } ?: ""))
    } }
    LaunchedEffect(incoming) { if (incoming != null) { linkText = incoming; joinDialog = true; consumeLink() } }
    val album = albumId?.let { catalog.albums[it] }
    val photos = catalog.photos.values.filter { photo ->
        val matchesCollection = if (album != null) photo.trashedAt == null && photo.info.id in album.state.activeIds() else when (collection) {
            "Favorites" -> photo.favorite && photo.trashedAt == null
            "Faces" -> photo.insights?.faces?.isNotEmpty() == true && photo.trashedAt == null && !photo.archived
            "Archive" -> photo.archived && photo.trashedAt == null
            "Trash" -> photo.trashedAt != null
            else -> photo.trashedAt == null && !photo.archived
        }
        matchesCollection && (query.isBlank() || listOf(photo.info.fileName, photo.info.caption, DateFormat.getDateInstance().format(Date(photo.info.takenAt)), catalog.albums.values.filter { photo.info.id in it.state.activeIds() }.joinToString { it.state.title }, photo.faceIndex?.faces.orEmpty().mapNotNull { catalog.people[it.personId]?.name }.joinToString(" ")).any { it.contains(query, ignoreCase = true) })
    }.sortedByDescending { it.info.takenAt }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text(album?.state?.title ?: if (tab == 0) collection else listOf("Photos", "Albums", "Sync", "Your library")[tab], fontWeight = FontWeight.Bold) },
                navigationIcon = { if (album != null) IconButton(onClick = { albumId = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back to albums") } },
                actions = {
                    if (album != null) {
                        IconButton(onClick = { rename = true }) { Icon(Icons.Outlined.Edit, "Rename album") }
                        IconButton(onClick = { people = true }) { Icon(Icons.Outlined.PersonAdd, "Add people") }
                        IconButton(onClick = { deletingAlbum = true }) { Icon(Icons.Outlined.DeleteOutline, "Delete album") }
                    } else IconButton(onClick = { joinDialog = true; linkText = "" }) { Icon(Icons.Outlined.Link, "Join an album") }
                })
        },
        bottomBar = {
            NavigationBar {
                listOf("Photos" to Icons.Outlined.PhotoLibrary, "Albums" to Icons.Outlined.Collections, "Sync" to Icons.Outlined.Sync, "Library" to Icons.Outlined.FolderOpen).forEachIndexed { index, item ->
                    NavigationBarItem(selected = tab == index, onClick = { tab = index; albumId = null; query = ""; collection = "All photos" }, icon = { Icon(item.second, item.first) }, label = { Text(item.first) })
                }
            }
        },
        floatingActionButton = {
            if (album != null || (tab == 0 && !phoneSource)) ExtendedFloatingActionButton(onClick = { addSources = true }, icon = { Icon(Icons.Outlined.AddPhotoAlternate, null) }, text = { Text("Add photos") })
            else if (tab == 1) ExtendedFloatingActionButton(onClick = { newAlbum = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("New album") })
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val update by updater.state.collectAsStateWithLifecycle()
            if (updater.supported && update.phase == "ready" && tab != 3) Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("PeerPhotos update ready", Modifier.weight(1f))
                    TextButton(onClick = { tab = 3; albumId = null }) { Text("View update") }
                }
            }
            if (importing || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            when {
                album == null && tab == 0 && collection == "All photos" && phoneSource -> {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(true, {}, label = { Text("On this phone") }); FilterChip(false, { phoneSource = false }, label = { Text("In PeerPhotos") })
                    }
                    PhonePhotoBrowser(add = { importUris(it, null) }, systemPicker = { importInto(null) })
                }
                album == null && tab == 0 && collection == "People" -> PeopleScreen(catalog, library) { id, ids -> viewer = id; viewerIds = ids }
                album == null && tab == 0 && collection == "Places" -> PhotoPlaces(photos, open = { viewer = it; viewerIds = null })
                album != null || tab == 0 -> {
                    if (album != null) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${photos.size} on this device · ${album.state.activeIds().size} in album", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { people = true }) { Icon(Icons.Outlined.PersonAdd, null, Modifier.size(18.dp)); Text("Add people") }
                                OutlinedButton(onClick = { syncAlbumId = album.state.id; tab = 2; albumId = null }) { Icon(Icons.Outlined.Sync, null, Modifier.size(18.dp)); Text("Sync") }
                            }
                            Text(if (album.trystero == null && album.webrtc == null && album.relay == null) "Set up internet sharing to connect automatically" else autoStates[album.state.id] ?: "Waiting for another device", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (collection == "All photos") {
                        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(false, { phoneSource = true }, label = { Text("On this phone") }); FilterChip(true, {}, label = { Text("In PeerPhotos") })
                        }
                        Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.PhonelinkLock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary)
                            Spacer(Modifier.width(6.dp)); Text("Your memories. On your devices.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), placeholder = { Text("Search photos, captions, dates, albums") }, leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, shape = RoundedCornerShape(28.dp))
                    if (photos.isEmpty()) EmptyState(Icons.Outlined.PhotoLibrary, if (query.isNotBlank()) "No matching memories" else if (album != null) "A shared story starts here" else "Make room for your memories", if (album != null) "Add your photos or sync with an album member. Every photo stays on the devices you share with." else "Bring in your favorite photos. Organize them into albums and share directly with the people who were there.")
                    else PhotoGrid(photos, library, onOpen = { viewer = it; viewerIds = null }, modifier = Modifier.weight(1f))
                }
                tab == 1 -> {
                    if (catalog.albums.isEmpty()) EmptyState(Icons.Outlined.Collections, "Better, together", "Trips, little moments, and everything in between. Create an album, then invite your people with a link.")
                    else LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 100.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        items(catalog.albums.values.sortedByDescending { it.state.createdAt }, key = { it.state.id }) { item ->
                            val cover = item.state.activeIds().firstOrNull { catalog.photos[it]?.trashedAt == null && catalog.photos.containsKey(it) }
                            Column(Modifier.clickable { albumId = item.state.id; query = "" }) {
                                Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                                    if (cover != null) AsyncImage(library.thumbnail(cover), "Cover of ${item.state.title}", contentScale = ContentScale.Crop)
                                    else Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Collections, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer) }
                                }
                                Text(item.state.title, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
                                Text("${item.state.activeIds().size} photos · ${item.peers.size + 1} seen devices", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                tab == 2 -> NearbyScreen(catalog, library, nearby, share, syncAlbumId)
                else -> LibraryScreen(catalog, updater, onCollection = { collection = it; tab = 0; phoneSource = false }, onRename = { name -> work { library.edit { it.copy(device = it.device.copy(name = name.trim().limited(80).ifBlank { "My Android" })) } } }, internet = { connectionAlbum = null; connectionSettings = true })
            }
        }
    }
    if (newAlbum) TextDialog("New shared album", "Album name", "", "Create", { newAlbum = false }) { title ->
        if (title.isNotBlank()) work { val id = library.createAlbum(title); scope.launch { newAlbum = false; albumId = id; tab = 1 } }
    }
    if (rename && album != null) TextDialog("Rename album", "Album name", album.state.title, "Save", { rename = false }) { title -> work { library.renameAlbum(album.state.id, title) }; rename = false }
    if (deletingAlbum && album != null) AlertDialog(onDismissRequest = { deletingAlbum = false }, title = { Text("Delete ${album.state.title}?") }, text = { Text("Remove this album from this device and stop its sync. Originals stay in your library; other members keep their album.") }, confirmButton = { TextButton(onClick = { val id = album.state.id; work { library.deleteAlbum(id) }; deletingAlbum = false; albumId = null; tab = 1 }) { Text("Delete album") } }, dismissButton = { TextButton(onClick = { deletingAlbum = false }) { Text("Cancel") } })
    if (joinDialog) {
        var error by remember { mutableStateOf<String?>(null) }
        val invitation = remember(linkText) { runCatching { Invites.parse(linkText) }.getOrNull() }
        AlertDialog(onDismissRequest = { joinDialog = false }, title = { Text(invitation?.let { "Join ${it.album.title}?" } ?: "Join a shared album") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Open an invitation and join. Its internet settings are included; photos arrive while your apps are open.")
                OutlinedTextField(linkText, { linkText = it; error = null }, label = { Text("Album link") }, maxLines = 3)
                Text("Anyone with the link can join and contribute. Share it with people you trust.", style = MaterialTheme.typography.bodySmall)
                invitation?.relay?.let { Text("Internet relay: ${java.net.URI(it.url).host}", style = MaterialTheme.typography.bodySmall) }
                invitation?.webrtc?.let { Text("Managed WebRTC: ${java.net.URI(it.signalingUrl).host}", style = MaterialTheme.typography.bodySmall) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(onClick = {
            scope.launch { try { val id = withContext(Dispatchers.IO) { library.join(Invites.parse(linkText)) }; albumId = id; tab = 1; joinDialog = false } catch (e: Exception) { error = e.message ?: "Invalid album link" } }
        }) { Text("Join album") } }, dismissButton = { TextButton(onClick = { joinDialog = false }) { Text("Cancel") } })
    }
    if (people && album != null) AddPeopleDialog(album, { people = false }, share, { connectionAlbum = album.state.id; people = false; connectionSettings = true })
    if (connectionSettings) InternetSettingsDialog(connectionAlbum?.let { catalog.albums[it] }, library, nearby) { connectionSettings = false }
    if (addSources) AlertDialog(onDismissRequest = { addSources = false }, title = { Text("Add photos") }, text = {
        Column {
            Button(onClick = { pickerAlbum = albumId; addSources = false; phonePicker = true }) { Text("On this phone") }
            if (album != null) TextButton(onClick = { addSources = false; choosePhotos = true }) { Text("Already in PeerPhotos") }
            TextButton(onClick = { addSources = false; importInto(albumId) }) { Text("Android photo picker") }
        }
    }, confirmButton = { TextButton(onClick = { addSources = false }) { Text("Cancel") } })
    if (phonePicker) Dialog(onDismissRequest = { phonePicker = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { Column(Modifier.systemBarsPadding()) {
            TextButton(onClick = { phonePicker = false }) { Text("Done") }
            PhonePhotoBrowser(add = { importUris(it, pickerAlbum) }, systemPicker = { importInto(pickerAlbum) })
        } }
    }
    if (incomingPhotos.isNotEmpty()) AlertDialog(onDismissRequest = consumePhotos, title = { Text("Add ${incomingPhotos.size} photos to…") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            catalog.albums.values.forEach { target -> TextButton(onClick = { importUris(incomingPhotos, target.state.id); consumePhotos(); albumId = target.state.id; tab = 1 }) { Text(target.state.title) } }
            TextButton(onClick = { importUris(incomingPhotos, null); consumePhotos(); phoneSource = false; tab = 0 }) { Text("My PeerPhotos library") }
        }
    }, confirmButton = { TextButton(onClick = consumePhotos) { Text("Cancel") } })
    if (choosePhotos && album != null) PhotoSelection(catalog.photos.values.filter { it.trashedAt == null }.sortedByDescending { it.info.takenAt }, library, { choosePhotos = false }) { ids -> work { library.changeMembership(album.state.id, ids, true) }; choosePhotos = false }
    val viewing = viewerIds?.mapNotNull { catalog.photos[it] }?.filter { it.trashedAt == null } ?: photos
    if (viewer != null && viewing.any { it.info.id == viewer }) PhotoViewer(viewing, viewer!!, library, catalog, albumId, { viewer = null }, { photo -> work { sharePhoto(photo) } }, ::work)
}

@Composable fun PhotoGrid(photos: List<Photo>, library: Library, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val groups = photos.groupBy { SimpleDateFormat("EEEE, MMM d, yyyy", Locale.getDefault()).format(Date(it.info.takenAt)) }
    LazyVerticalGrid(GridCells.Adaptive(110.dp), modifier, contentPadding = PaddingValues(bottom = 100.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        groups.forEach { (date, items) ->
            item(span = { GridItemSpan(maxLineSpan) }, key = date) { Text(date, Modifier.padding(18.dp, 20.dp, 18.dp, 12.dp), style = MaterialTheme.typography.titleSmall) }
            items(items, key = { it.info.id }) { photo ->
                Box(Modifier.aspectRatio(1f).clickable { onOpen(photo.info.id) }) {
                    AsyncImage(library.thumbnail(photo.info.id), photo.info.caption.ifBlank { photo.info.fileName }, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (photo.favorite) Icon(Icons.Outlined.Star, "Favorite", Modifier.align(Alignment.BottomEnd).padding(6.dp).size(20.dp), tint = Color.White)
                    if (photo.info.isVideo) Text("▶ Video", Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.6f)).padding(4.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable private fun EmptyState(icon: ImageVector, title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(shape = RoundedCornerShape(32.dp), color = MaterialTheme.colorScheme.primaryContainer) { Icon(icon, null, Modifier.padding(28.dp).size(44.dp), tint = MaterialTheme.colorScheme.primary) }
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable private fun NearbyScreen(catalog: Catalog, library: Library, nearby: NearbySync, share: (String) -> Unit, initialAlbumId: String?) {
    val peers by nearby.peers.collectAsStateWithLifecycle()
    val status by nearby.status.collectAsStateWithLifecycle()
    val busy by nearby.busy.collectAsStateWithLifecycle()
    var selected by rememberSaveable(initialAlbumId) { mutableStateOf(initialAlbumId) }
    var configuring by remember { mutableStateOf(false) }
    val album = catalog.albums[selected] ?: catalog.albums.values.firstOrNull()
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.Wifi, null, Modifier.size(32.dp))
                    Text("Your people. Connected.", style = MaterialTheme.typography.headlineSmall)
                    Text("Trystero discovers album members automatically. WebRTC transfers originals with configurable TURN fallback. Choose Offline Wi-Fi for a local network. Keep both apps open.")
                    Text("Photos are encrypted end to end. Stored only on your devices.", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        item { Text("ALBUM TO SYNC", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (catalog.albums.isEmpty()) item { Text("Create or join an album first.") }
        items(catalog.albums.values.toList(), key = { it.state.id }) { candidate ->
            FilterChip(selected = candidate.state.id == album?.state?.id, onClick = { selected = candidate.state.id }, label = { Text(candidate.state.title) }, leadingIcon = { Icon(Icons.Outlined.Collections, null, Modifier.size(18.dp)) })
        }
        if (album != null) item { OutlinedButton(onClick = { share(Invites.webLink(album)) }) { Icon(Icons.Outlined.Link, null); Spacer(Modifier.width(8.dp)); Text("Share album invitation") } }
        if (album != null) item {
            Card {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Internet sharing", style = MaterialTheme.typography.titleMedium)
                    Text(album.trystero?.let { "Trystero · ${if (it.strategy == "nostr") "Nostr peer discovery" else "Custom discovery relay"}" } ?: album.webrtc?.let { "${if (it.localOnly) "Offline Wi-Fi" else "Legacy WebRTC"} · ${java.net.URI(it.signalingUrl).host}" } ?: album.relay?.let { "Relay: ${java.net.URI(it.url).host}" } ?: "Choose Trystero discovery or Offline Wi-Fi.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = (album.trystero != null || album.relay != null || album.webrtc != null) && !busy, onClick = { nearby.connectInternet(album.state.id) }) { Text("Internet sync") }
                        TextButton(enabled = !busy, onClick = { configuring = true }) { Text(if (album.relay == null && album.webrtc == null) "Set up" else "Edit settings") }
                    }
                    val autoStates by nearby.automatic.states.collectAsStateWithLifecycle()
                    Text(autoStates[album.state.id] ?: "Keep the apps open. Sync starts automatically.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { HorizontalDivider(); Text(status, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.secondary) }
        if (busy) item { OutlinedButton(onClick = { nearby.cancelSync() }) { Text("Cancel sync") } }
        item { Text("NEARBY · DIRECT WI-FI", style = MaterialTheme.typography.labelMedium) }
        if (peers.isEmpty()) item { Text("Looking for nearby devices…\nMake sure both devices have joined the album. Guest Wi-Fi may block peer connections.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(peers, key = { it.name }) { peer ->
            ListItem(headlineContent = { Text(peer.name) }, supportingContent = { Text("Nearby device · tap Sync to connect") }, leadingContent = { Icon(Icons.Outlined.Smartphone, null) }, trailingContent = { Button(enabled = album != null && !busy, onClick = { album?.let { nearby.connect(peer, it.state.id) } }) { Text("Sync") } })
        }
        item { Text("Keep both apps open until syncing finishes. If a transfer stops, reconnect: completed photos are skipped automatically.", style = MaterialTheme.typography.bodySmall) }
    }
    if (configuring && album != null) InternetSettingsDialog(album, library, nearby) { configuring = false }
}

@Composable private fun InternetSettingsDialog(album: Album?, library: Library, nearby: NearbySync, dismiss: () -> Unit) {
    val catalog by library.state.collectAsStateWithLifecycle()
    val profile = album?.takeIf { it.trystero != null || it.webrtc != null || it.relay != null }?.let { ConnectionProfile(it.relay, it.webrtc, it.trystero) } ?: catalog.internet
    val configured = profile?.webrtc
    var trystero by remember { mutableStateOf(profile?.trystero != null || (configured == null && profile?.relay == null)) }
    var strategy by remember { mutableStateOf(profile?.trystero?.strategy ?: "nostr") }
    var discoveryUrls by remember { mutableStateOf(profile?.trystero?.relayUrls?.joinToString("\n") ?: "") }
    var localOnly by remember { mutableStateOf(configured?.localOnly == true) }
    var hostHere by remember { mutableStateOf(configured?.localOnly != true || configured.localHostId == catalog.device.id) }
    var useDefault by remember { mutableStateOf(true) }
    var managed by remember { mutableStateOf(configured != null || profile?.relay == null) }
    var key by remember { mutableStateOf(configured?.publishableKey ?: "") }
    var iceMode by remember { mutableIntStateOf(if (configured?.iceServers.isNullOrEmpty()) 0 else if (configured!!.iceServers.size > 1) 2 else 1) }
    var urls by remember { mutableStateOf(configured?.iceServers?.flatMap { it.urls }?.joinToString("\n") ?: "") }
    var username by remember { mutableStateOf(configured?.iceServers?.firstOrNull { it.username != null }?.username ?: "") }
    var credential by remember { mutableStateOf(configured?.iceServers?.firstOrNull { it.credential != null }?.credential ?: "") }
    var iceJson by remember { mutableStateOf(json.encodeToString(profile?.trystero?.iceServers ?: configured?.iceServers ?: TrysteroConfig().iceServers)) }
    var prefix by remember { mutableStateOf(configured?.channelPrefix ?: "peerphotos-") }
    var signaling by remember { mutableStateOf(configured?.signalingUrl ?: "wss://rms.metered.ca/v1") }
    var force by remember { mutableStateOf(profile?.trystero?.forceRelay ?: configured?.forceRelay ?: false) }
    var advanced by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf(profile?.relay?.url ?: "") }
    var token by remember { mutableStateOf(profile?.relay?.accessToken ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun save(disable: Boolean = false) { scope.launch { try { withContext(Dispatchers.IO) {
        if (disable) library.setRelay(album?.state?.id, null)
        else if (localOnly) {
            if (hostHere || configured?.localOnly != true) nearby.useLocalWifi(album?.state?.id, useDefault)
            else library.setManaged(album?.state?.id, configured, useDefault)
        }
        else if (trystero) library.setTrystero(album?.state?.id, TrysteroConfig(strategy, discoveryUrls.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }, parseIceServers(iceJson), force, profile?.trystero?.localOnly ?: false), useDefault)
        else if (managed) {
            val servers = when (iceMode) { 0 -> emptyList(); 2 -> parseIceServers(iceJson); else -> listOf(IceServer(urls.trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }, username.ifEmpty { null }, credential.ifEmpty { null })) }
            library.setManaged(album?.state?.id, ManagedConfig(key.trim(), servers, signaling.trim(), prefix.trim(), force), useDefault)
        } else library.setRelay(album?.state?.id, RelayConfig(url.trim(), token.trim()), useDefault)
    }; dismiss() } catch (e: Exception) { error = e.message } } }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Internet connection") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Set up once. New albums reuse your saved connection; invited people receive the settings automatically.")
            if (album == null && catalog.internet == null) catalog.albums.values.filter { it.trystero != null || it.webrtc != null || it.relay != null }.forEach { existing ->
                TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { if (existing.trystero != null) library.setTrystero(null, requireNotNull(existing.trystero)) else if (existing.webrtc != null) library.setManaged(null, requireNotNull(existing.webrtc)) else library.setRelay(null, existing.relay) }; dismiss() } }) { Text("Use connection from ${existing.state.title}") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(localOnly, { localOnly = true }, label = { Text("Offline Wi-Fi") })
                FilterChip(!localOnly && trystero, { localOnly = false; trystero = true }, label = { Text("Trystero") })
                FilterChip(!localOnly && !trystero && managed, { localOnly = false; trystero = false; managed = true }, label = { Text("Legacy Metered") })
                FilterChip(!localOnly && !trystero && !managed, { localOnly = false; trystero = false; managed = false }, label = { Text("Self-hosted") })
            }
            if (localOnly) {
                Text("Direct WebRTC on the same Wi-Fi or hotspot. No internet, Metered key, STUN or TURN is used.")
                Text(if (hostHere) "This device will host local signaling. Keep PeerPhotos open, save, then share a fresh invitation." else "Local host: ${configured?.signalingUrl}")
                if (!hostHere) TextButton(onClick = { hostHere = true }) { Text("Host this group on this device") }
            } else if (trystero) {
                Text("Trystero introduces album members through encrypted signaling. Nostr discovery needs no account or API key. Originals travel peer to peer over WebRTC.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(strategy == "nostr", { strategy = "nostr" }, label = { Text("Nostr") })
                    FilterChip(strategy == "ws-relay", { strategy = "ws-relay" }, label = { Text("Custom relay") })
                }
                OutlinedTextField(discoveryUrls, { discoveryUrls = it }, label = { Text("Relay URLs (optional for Nostr)") }, maxLines = 4)
                TextButton(onClick = { advanced = !advanced }) { Text("STUN / TURN configuration") }
                if (advanced) {
                    OutlinedTextField(iceJson, { iceJson = it.take(24000) }, label = { Text("ICE server JSON") }, minLines = 3, maxLines = 6)
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(force, { force = it }); Text("Force TURN relay") }
                    Text("Restrictive networks may need TURN URLs, username and credential.", style = MaterialTheme.typography.bodySmall)
                }
            } else if (managed) {
                Text("Metered handles signaling and TURN fallback. No server of your own is needed.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(key, { key = it }, label = { Text("Signaling key: pk_live_…") }, singleLine = true)
                Text("Create a Realtime Messaging publishable key. Allow peerphotos-* channels and enable Publish, Subscribe, Presence and Send.", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Auto TURN", "TURN fields", "ICE JSON").forEachIndexed { index, name -> FilterChip(iceMode == index, { iceMode = index }, label = { Text(name) }) }
                }
                if (iceMode == 1) {
                    OutlinedTextField(urls, { urls = it }, label = { Text("TURN / STUN URLs (one per line)") }, minLines = 2, maxLines = 4)
                    OutlinedTextField(username, { username = it }, label = { Text("TURN username") }, singleLine = true)
                    OutlinedTextField(credential, { credential = it }, label = { Text("TURN credential (password)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                } else if (iceMode == 2) OutlinedTextField(iceJson, { iceJson = it.take(24000) }, label = { Text("Provider ICE server JSON") }, minLines = 3, maxLines = 6)
                Text("Auto uses ICE servers from Metered's welcome message. If none arrive, paste the provider's urls / username / credential values. These are separate from the signaling key.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { advanced = !advanced }) { Text("Advanced options") }
                if (advanced) {
                    OutlinedTextField(prefix, { prefix = it }, label = { Text("Channel prefix") }, singleLine = true)
                    OutlinedTextField(signaling, { signaling = it }, label = { Text("Signaling server") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(force, { force = it }); Text("Force TURN relay", style = MaterialTheme.typography.bodySmall) }
                }
            } else {
                Text("Use the address and access token from your PeerPhotos relay operator.")
                OutlinedTextField(url, { url = it }, label = { Text("wss://relay.example.com/ws") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text("Relay access token") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            }
            Text("New album links share these settings. Send a fresh invitation after changes. Provider usage limits apply.", style = MaterialTheme.typography.bodySmall)
            if (album != null) Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(useDefault, { useDefault = it }); Text("Use this connection for new albums") }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (profile != null) TextButton(onClick = { save(true) }) { Text(if (album == null) "Remove saved default" else "Disable internet sharing here") }
        }
    }, confirmButton = { TextButton(onClick = { save() }) { Text("Save") } }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable private fun LibraryScreen(catalog: Catalog, updater: AppUpdater, onCollection: (String) -> Unit, onRename: (String) -> Unit, internet: () -> Unit) {
    var rename by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Made for your memories.\nOwned by you.", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        item { Card { Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(formatBytes(catalog.photos.values.sumOf { it.info.size.toLong() }), style = MaterialTheme.typography.headlineLarge)
            Text("${catalog.photos.size} originals on this device", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Uses your device storage. No hosted storage bill.", style = MaterialTheme.typography.bodySmall)
        } } }
        listOf("Favorites" to Icons.Outlined.StarOutline, "Faces" to Icons.Outlined.Face, "People" to Icons.Outlined.People, "Places" to Icons.Outlined.Map, "Archive" to Icons.Outlined.Archive, "Trash" to Icons.Outlined.DeleteOutline).forEach { (title, icon) -> item {
            ListItem(modifier = Modifier.clickable { onCollection(title) }, headlineContent = { Text(title) }, leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.Outlined.ChevronRight, null) })
        } }
        item { HorizontalDivider(); ListItem(modifier = Modifier.clickable { rename = true }, headlineContent = { Text(catalog.device.name) }, supportingContent = { Text("Your name on nearby devices") }, leadingContent = { Icon(Icons.Outlined.Smartphone, null) }, trailingContent = { Icon(Icons.Outlined.Edit, null) }) }
        item { ListItem(modifier = Modifier.clickable(onClick = internet), headlineContent = { Text("Internet sharing") }, supportingContent = { Text(if (catalog.internet == null) "Set up once for new albums" else "Saved connection · Used for new albums") }, leadingContent = { Icon(Icons.Outlined.Public, null) }) }
        if (updater.supported) item { UpdateCard(updater) }
        item { Text("About your copies", style = MaterialTheme.typography.titleMedium); Text("A shared album is backed up only after another device saves its photos. Copy counts show the last successful sync, not whether a device still has the file. Deleting PeerPhotos removes this device's library.", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { Text("Search is local and uses filenames, captions, dates, and album names. Trash is kept until you delete it permanently. Private favorites and archive choices stay on this device.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (rename) TextDialog("Device name", "Name", catalog.device.name, "Save", { rename = false }) { onRename(it); rename = false }
}

@Composable private fun TextDialog(title: String, label: String, initial: String, action: String, dismiss: () -> Unit, confirm: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { OutlinedTextField(value, { value = it.limited(120) }, label = { Text(label) }, singleLine = true) }, confirmButton = { TextButton(enabled = value.isNotBlank(), onClick = { confirm(value) }) { Text(action) } }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable private fun PhotoSelection(photos: List<Photo>, library: Library, dismiss: () -> Unit, confirm: (Set<String>) -> Unit) {
    var selection by remember { mutableStateOf(emptySet<String>()) }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) { TextButton(onClick = dismiss) { Text("Cancel") }; Text("${selection.size} selected", Modifier.weight(1f)); Button(enabled = selection.isNotEmpty(), onClick = { confirm(selection) }) { Text("Add") } }
                LazyVerticalGrid(GridCells.Adaptive(100.dp)) { items(photos, key = { it.info.id }) { photo ->
                    Box(Modifier.padding(2.dp).aspectRatio(1f).clickable { selection = if (photo.info.id in selection) selection - photo.info.id else selection + photo.info.id }) {
                        AsyncImage(library.thumbnail(photo.info.id), photo.info.fileName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Checkbox(photo.info.id in selection, null, Modifier.align(Alignment.TopEnd))
                    }
                } }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun PhotoViewer(photos: List<Photo>, initial: String, library: Library, catalog: Catalog, albumId: String?, dismiss: () -> Unit, share: (Photo) -> Unit, work: (() -> Unit) -> Unit) {
    val pager = rememberPagerState(initialPage = photos.indexOfFirst { it.info.id == initial }.coerceAtLeast(0), pageCount = { photos.size })
    val photo = photos.getOrNull(pager.currentPage) ?: return
    var info by remember { mutableStateOf(false) }
    var addToAlbum by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deletingEveryone by remember { mutableStateOf(false) }
    var mapping by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF111318), contentColor = Color.White) {
            Column(Modifier.systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = dismiss) { Icon(Icons.Outlined.Close, "Close") }
                    Text(DateFormat.getDateInstance().format(Date(photo.info.takenAt)), Modifier.weight(1f))
                    IconButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(favorite = !it.favorite) } } }) { Icon(if (photo.favorite) Icons.Outlined.Star else Icons.Outlined.StarOutline, "Toggle favorite") }
                }
                HorizontalPager(pager, Modifier.weight(1f)) { page ->
                    if (photos[page].info.isVideo) VideoOriginalView(library.original(photos[page].info.id), page == pager.currentPage, Modifier.fillMaxSize())
                    else FaceOriginalView(photos[page], library, Modifier.fillMaxSize())
                }
                Text(if (photo.copies.isEmpty()) "Only on this device" else "${photo.copies.size + 1} copies seen at last sync", Modifier.align(Alignment.CenterHorizontally).padding(8.dp), style = MaterialTheme.typography.labelMedium)
                FacePeopleStrip(photo, catalog, library)
                if (!photo.info.isVideo) Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    Text(photo.insights?.let { if (it.error == null) "${it.faces.size} faces detected" else "Face analysis unavailable" } ?: "Analyzing locally…", style = MaterialTheme.typography.labelSmall)
                    if (photo.insights?.location != null) TextButton(onClick = { mapping = true }) { Text("View GPS map") }
                }
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton(onClick = { share(photo) }) { Icon(Icons.Outlined.Share, "Share or save photo") }
                    IconButton(onClick = { addToAlbum = true }) { Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, "Add to album") }
                    IconButton(onClick = { info = true }) { Icon(Icons.Outlined.Info, "Photo details") }
                    IconButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(archived = !it.archived) } }; dismiss() }) { Icon(Icons.Outlined.Archive, "Toggle archive") }
                    IconButton(onClick = { deleting = true }) { Icon(Icons.Outlined.DeleteOutline, "Move to trash") }
                }
                if (photo.trashedAt != null) TextButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(trashedAt = null) } }; dismiss() }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Restore photo") }
                if (albumId != null) TextButton(onClick = { work { library.changeMembership(albumId, setOf(photo.info.id), false) }; dismiss() }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Remove from this album") }
                if (albumId != null) TextButton(onClick = { deletingEveryone = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Delete for everyone", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (info) {
        var caption by remember(photo.info.id) { mutableStateOf(photo.info.caption) }
        AlertDialog(onDismissRequest = { info = false }, title = { Text("Photo details") }, text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(photo.info.fileName); Text("${photo.info.width} × ${photo.info.height} · ${formatBytes(photo.info.size.toLong())}")
            Text("Original stored locally. ${photo.copies.size} other copies last seen.")
            Text(photo.insights?.location?.let { "GPS: %.6f, %.6f".format(it.latitude, it.longitude) } ?: "No GPS metadata")
            if (photo.insights?.error != null) TextButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(insights = null) } }; info = false }) { Text("Retry face analysis") }
            photo.copies.values.forEach { Text("${it.name} · ${DateFormat.getDateInstance().format(Date(it.lastSeen))}", style = MaterialTheme.typography.bodySmall) }
            OutlinedTextField(caption, { caption = it.limited(1000) }, label = { Text("Caption (local)") })
        } }, confirmButton = { TextButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(info = it.info.copy(caption = caption)) } }; info = false }) { Text("Save") } })
    }
    if (mapping) Dialog(onDismissRequest = { mapping = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { Column(Modifier.systemBarsPadding()) {
            TextButton(onClick = { mapping = false }) { Text("Back to photo") }
            PhotoPlaces(listOf(photo), open = { mapping = false }, modifier = Modifier.weight(1f))
        } }
    }
    if (addToAlbum) AlertDialog(onDismissRequest = { addToAlbum = false }, title = { Text("Add to album") }, text = { Column { if (catalog.albums.isEmpty()) Text("Create an album in the Albums tab first."); catalog.albums.values.forEach { album -> TextButton(onClick = { work { library.changeMembership(album.state.id, setOf(photo.info.id), true) }; addToAlbum = false }) { Text(album.state.title) } } } }, confirmButton = { TextButton(onClick = { addToAlbum = false }) { Text("Done") } })
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text(if (photo.trashedAt == null) "Move to trash?" else "Delete permanently?") }, text = { Text(if (photo.trashedAt == null) "You can restore this photo from your library's Trash. Other members keep their copies." else "This removes this device's original. Other members keep their copies; syncing the album may download it again.") }, confirmButton = { TextButton(onClick = { work { if (photo.trashedAt == null) library.changePhoto(photo.info.id) { it.copy(trashedAt = System.currentTimeMillis()) } else library.deletePhoto(photo.info.id) }; deleting = false; dismiss() }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    if (deletingEveryone && albumId != null) AlertDialog(onDismissRequest = { deletingEveryone = false }, title = { Text("Delete for everyone?") }, text = { Text("Permanently remove this item from this shared album. Updated members remove it and unneeded PeerPhotos copies when they reconnect. Other albums, independently kept copies, gallery originals and exports stay. This original cannot be re-added to this album. All members need PeerPhotos 0.7.0 or newer.") }, confirmButton = { TextButton(onClick = { work { library.deleteForEveryone(albumId, setOf(photo.info.id)) }; deletingEveryone = false; dismiss() }) { Text("Delete for everyone") } }, dismissButton = { TextButton(onClick = { deletingEveryone = false }) { Text("Cancel") } })
}

@Composable private fun UpdateCard(updater: AppUpdater) {
    val state by updater.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf(false) }
    fun install() { scope.launch {
        installing = true; error = null
        try { context.startActivity(updater.installationIntent()) }
        catch (failure: Exception) { error = failure.message ?: "Could not open Android's installer" }
        finally { installing = false }
    } }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else error = "Allow updates from PeerPhotos in Android settings, then tap Install."
    }
    Card { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("App updates · ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
        Text(state.message)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Automatic checks · Wi-Fi downloads", Modifier.weight(1f))
            Switch(state.automatic, updater::setAutomatic)
        }
        Text("Updates come from GitHub Releases. Android asks you to confirm installation; your library is kept.", style = MaterialTheme.typography.bodySmall)
        if (state.phase == "downloading") LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = state.phase !in listOf("checking", "downloading") && !installing, onClick = updater::checkNow) { Text("Check now") }
            if (state.update != null && state.phase !in listOf("checking", "downloading", "ready")) Button(onClick = updater::downloadNow) { Text("Download") }
            if (state.phase == "ready") Button(enabled = !installing, onClick = {
                if (context.packageManager.canRequestPackageInstalls()) install()
                else try { permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) } catch (failure: Exception) { error = failure.message }
            }) { Text("Install update") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }
}

private fun formatBytes(bytes: Long): String = when { bytes >= 1024 * 1024 * 1024 -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024); bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024); else -> "${bytes / 1024} KB" }
