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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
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
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (PhonePhotos.canRead(this@MainActivity)) withContext(Dispatchers.IO) { app.library.repairImportedDates() }
            }
        }
        setContent {
            val syncing by app.nearby.busy.collectAsStateWithLifecycle()
            LaunchedEffect(syncing) { if (syncing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            PeerPhotosTheme { PeerPhotosApp(app.library, app.nearby, app.updater, incoming, { incoming = null }, incomingPhotos, { incomingPhotos = emptyList() }, ::shareText, ::sharePhoto) }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receiveIntent(intent) }
    @Suppress("DEPRECATION") private fun receiveIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE) {
            incomingPhotos = (if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty() else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))).filter { it.scheme == "content" || it.scheme == "file" }.distinct()
        } else incoming = intent?.dataString
    }
    override fun onStart() { super.onStart(); app.acquireSync(); app.insights.start(); app.updater.onForeground() }
    override fun onStop() { app.releaseSync(); app.insights.stop(); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); super.onStop() }
    private fun shareText(text: String) { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }, "Invite to album")) }
    private fun sharePhoto(photo: Photo) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", app.library.export(photo))
        runOnUiThread { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = photo.info.mimeType; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }, "Share photo")) }
    }
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val manrope = FontFamily(
    Font(R.font.manrope, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.manrope, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.manrope, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.manrope, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700)))
)

private val appTypography = Typography().let { defaults ->
    defaults.copy(
        displayLarge = defaults.displayLarge.copy(fontFamily = manrope),
        displayMedium = defaults.displayMedium.copy(fontFamily = manrope),
        displaySmall = defaults.displaySmall.copy(fontFamily = manrope),
        headlineLarge = defaults.headlineLarge.copy(fontFamily = manrope),
        headlineMedium = defaults.headlineMedium.copy(fontFamily = manrope),
        headlineSmall = defaults.headlineSmall.copy(fontFamily = manrope),
        titleLarge = defaults.titleLarge.copy(fontFamily = manrope),
        titleMedium = defaults.titleMedium.copy(fontFamily = manrope),
        titleSmall = defaults.titleSmall.copy(fontFamily = manrope),
        bodyLarge = defaults.bodyLarge.copy(fontFamily = manrope),
        bodyMedium = defaults.bodyMedium.copy(fontFamily = manrope),
        bodySmall = defaults.bodySmall.copy(fontFamily = manrope),
        labelLarge = defaults.labelLarge.copy(fontFamily = manrope),
        labelMedium = defaults.labelMedium.copy(fontFamily = manrope),
        labelSmall = defaults.labelSmall.copy(fontFamily = manrope)
    )
}

@Composable fun PeerPhotosTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFFB4B6FF),
        onPrimary = Color(0xFF222440),
        primaryContainer = Color(0xFF363857),
        onPrimaryContainer = Color(0xFFCBCCFF),
        secondary = Color(0xFF91F2CE),
        secondaryContainer = Color(0xFF224438),
        onSecondaryContainer = Color(0xFFB1F7DD),
        background = Color(0xFF191A2B),
        onBackground = Color(0xFFF1F1FB),
        surface = Color(0xFF222439),
        onSurface = Color(0xFFF1F1FB),
        surfaceVariant = Color(0xFF303249),
        surfaceContainer = Color(0xFF303249),
        surfaceContainerLow = Color(0xFF222439),
        surfaceContainerHigh = Color(0xFF303249),
        surfaceContainerHighest = Color(0xFF363857),
        onSurfaceVariant = Color(0xFFB9BBD1),
        outlineVariant = Color(0xFF40425C)
    ) else lightColorScheme(
        primary = Color(0xFF494CC8),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFEAEAFB),
        onPrimaryContainer = Color(0xFF393CA8),
        secondary = Color(0xFF24654E),
        secondaryContainer = Color(0xFF91F2CE),
        onSecondaryContainer = Color(0xFF183E32),
        background = Color(0xFFF7F7FC),
        onBackground = Color(0xFF252640),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF252640),
        surfaceVariant = Color(0xFFEEEEF8),
        surfaceContainer = Color(0xFFEEEEF8),
        surfaceContainerLow = Color(0xFFF7F7FC),
        surfaceContainerHigh = Color(0xFFEEEEF8),
        surfaceContainerHighest = Color(0xFFEAEAFB),
        onSurfaceVariant = Color(0xFF63667B),
        outlineVariant = Color(0xFFDDDDED)
    )
    MaterialTheme(colorScheme = colors, typography = appTypography, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun PeerPhotosApp(library: Library, nearby: NearbySync, updater: AppUpdater, incoming: String?, consumeLink: () -> Unit, incomingPhotos: List<Uri>, consumePhotos: () -> Unit, share: (String) -> Unit, sharePhoto: (Photo) -> Unit) {
    val context = LocalContext.current
    val transfer by nearby.automatic.transferProgress.collectAsStateWithLifecycle()
    val albumStates by nearby.automatic.states.collectAsStateWithLifecycle()
    val catalog by library.state.collectAsStateWithLifecycle()
    val busy by nearby.busy.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var albumId by rememberSaveable { mutableStateOf<String?>(null) }
    var collection by rememberSaveable { mutableStateOf("All photos") }
    var query by rememberSaveable(albumId, tab, collection) { mutableStateOf("") }
    var searchOpen by rememberSaveable(albumId, tab, collection) { mutableStateOf(false) }
    fun closeSearch() { searchOpen = false; query = "" }
    var newAlbum by remember { mutableStateOf(false) }
    var joinDialog by remember { mutableStateOf(false) }
    var linkText by remember { mutableStateOf("") }
    var pickerAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    var viewer by remember { mutableStateOf<String?>(null) }
    var viewerIds by remember { mutableStateOf<List<String>?>(null) }
    var choosePhotos by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var deletingAlbum by remember { mutableStateOf(false) }
    var importTotal by remember { mutableIntStateOf(0) }
    var importProcessed by remember { mutableIntStateOf(0) }
    val importing = importTotal > 0
    var selectedPhoneUris by remember { mutableStateOf(emptyList<Uri>()) }
    var placeIds by remember { mutableStateOf(emptySet<String>()) }
    var phonePicker by remember { mutableStateOf(false) }
    var people by remember { mutableStateOf(false) }
    var connectionSettings by remember { mutableStateOf(false) }
    var connectionAlbum by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun work(action: () -> Unit) { scope.launch { try { withContext(Dispatchers.IO) { action() } } catch (error: Exception) { snackbar.showSnackbar(error.message ?: "Please try again") } } }
    fun importUris(uris: List<Uri>, id: String?) { scope.launch {
        importTotal += uris.size; phonePicker = false; var saved = 0; var failed: String? = null
        for (uri in uris) {
            try { withContext(Dispatchers.IO) { library.importPhoto(uri, id) }; saved++ }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { failed = error.message }
            importProcessed++
        }
        if (importProcessed == importTotal) { importProcessed = 0; importTotal = 0 }
        snackbar.showSnackbar("$saved photos added" + (failed?.let { ". $it" } ?: ""))
    } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) importUris(uris, pickerAlbum)
    }
    val metadataPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    fun importInto(id: String?) {
        pickerAlbum = id
        if (Build.VERSION.SDK_INT >= 29 && context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) metadataPermission.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }
    LaunchedEffect(incoming) { if (incoming != null) { linkText = incoming; joinDialog = true; consumeLink() } }
    val album = albumId?.let { catalog.albums[it] }
    val activeAlbumIds = remember(album?.state?.entries) { album?.state?.activeIds() }
    val terms = remember(query) { searchTerms(query) }
    val searchIndex = remember(catalog.photos, catalog.albums, catalog.people, catalog.placeNames, terms.isNotEmpty(), Locale.getDefault()) {
        if (terms.isEmpty()) emptyMap() else {
            val dates = DateFormat.getDateInstance(DateFormat.LONG)
            val albumsByPhoto = mutableMapOf<String, MutableList<String>>()
            for (item in catalog.albums.values) for (id in item.state.activeIds()) albumsByPhoto.getOrPut(id) { mutableListOf() }.add(item.state.title)
            catalog.photos.mapValues { (id, photo) ->
                val place = photo.insights?.location?.takeIf { catalog.placeNames.isNotEmpty() }?.let { catalog.placeNames[placeKey(it, catalog.placeNames)] }
                val people = photo.faceIndex?.faces.orEmpty().mapNotNull { catalog.people[it.personId]?.name }
                searchText(listOfNotNull(photo.info.fileName, photo.info.caption, dates.format(Date(photo.info.takenAt)), searchDay(photo.info.takenAt),
                    if (photo.info.isVideo) "video" else "photo image", place, photo.nearbyCity, photo.semanticTags?.objects?.joinToString(" "), albumsByPhoto[id]?.joinToString(" "), people.joinToString(" ")).joinToString(" "))
            }
        }
    }
    val photos = remember(catalog.photos, activeAlbumIds, collection, terms, searchIndex) {
        catalog.photos.values.filter { photo ->
            val matchesCollection = if (activeAlbumIds != null) photo.trashedAt == null && photo.info.id in activeAlbumIds else when (collection) {
                "Favorites" -> photo.favorite && photo.trashedAt == null
                "Archive" -> photo.archived && photo.trashedAt == null
                "Trash" -> photo.trashedAt != null
                else -> photo.trashedAt == null && !photo.archived
            }
            matchesCollection && terms.all { searchIndex[photo.info.id]?.contains(it) == true }
        }.sortedByDescending { it.info.takenAt }
    }

    val searchable = album != null || (tab == 0 && collection != "People" && collection != "Places")
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text(album?.state?.title ?: if (tab == 0) collection else listOf("Photos", "Albums", "Your library").getOrElse(tab) { "Your library" }, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (album != null) IconButton(onClick = { albumId = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back to albums") } },
                actions = {
                    if (searchable) IconButton(onClick = { if (searchOpen) closeSearch() else searchOpen = true }) { Icon(Icons.Outlined.Search, if (album == null) "Search photos" else "Search album") }
                    if (album == null && tab == 0 && collection == "All photos") IconButton(onClick = { importInto(null) }) { Icon(Icons.Outlined.AddPhotoAlternate, "Choose more photos") }
                    if (album != null) {
                        IconButton(onClick = { people = true }) { Icon(Icons.Outlined.PersonAdd, "Add people") }
                        IconButton(onClick = { connectionAlbum = album.state.id; connectionSettings = true }) { Icon(Icons.Outlined.Settings, "Connection settings") }
                        Box {
                            var menu by remember(album.state.id) { mutableStateOf(false) }
                            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More album actions") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Rename album") }, onClick = { menu = false; rename = true })
                                DropdownMenuItem(text = { Text("Delete album") }, onClick = { menu = false; deletingAlbum = true })
                                if (busy && nearby.automatic.activeAlbum == album.state.id) DropdownMenuItem(text = { Text("Cancel sync") }, onClick = { menu = false; nearby.cancelSync() })
                            }
                        }
                    } else IconButton(onClick = { joinDialog = true; linkText = "" }) { Icon(Icons.Outlined.Link, "Join an album") }
                })
        },
        bottomBar = {
            NavigationBar {
                listOf("Photos" to Icons.Outlined.PhotoLibrary, "Albums" to Icons.Outlined.Collections, "Library" to Icons.Outlined.FolderOpen).forEachIndexed { index, item ->
                    NavigationBarItem(selected = tab == index, onClick = { tab = index; albumId = null; query = ""; collection = "All photos" }, icon = { Icon(item.second, item.first) }, label = { Text(item.first) })
                }
            }
        },
        floatingActionButton = {
            if (album != null) ExtendedFloatingActionButton(onClick = { if (!importing) { pickerAlbum = albumId; phonePicker = true } }, icon = { Icon(Icons.Outlined.AddPhotoAlternate, null) }, text = { Text("Add photos") })
            else if (tab == 1) ExtendedFloatingActionButton(onClick = { newAlbum = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("New album") })
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val searchBackdrop = if (searchable && searchOpen) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(2.dp) else Modifier.alpha(0.75f)
            } else Modifier
            Column(Modifier.fillMaxSize().then(searchBackdrop).padding(top = 16.dp)) {
                if (importing) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(progress = { importProcessed.toFloat() / importTotal.coerceAtLeast(1) },
                        modifier = Modifier.width(64.dp).height(4.dp))
                    Text("Import · $importProcessed of $importTotal processed", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall)
                }
                when {
                    album == null && tab == 0 && collection == "People" -> PeopleScreen(catalog, library) { id, ids -> viewer = id; viewerIds = ids }
                    album == null && tab == 0 && collection == "Places" -> PlaceGroups(photos, library, open = { id, ids -> viewer = id; viewerIds = ids }, create = { placeIds = it; newAlbum = true })
                    album != null || tab == 0 -> {
                        if (album != null) {
                            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!importing) AlbumTransferBar(transfer, album.state.id)
                                Text("${photos.size} here · ${activeAlbumIds.orEmpty().size} in album · ${albumSyncLabel(albumStates[album.state.id])}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (album == null && collection == "All photos") PhoneTimeline(catalog, photos, library, query, share = { photo -> work { sharePhoto(photo) } }, work = ::work, choosePhotos = { importInto(null) }, add = { uri, target -> importUris(listOf(uri), target) },
                            openPlaces = { collection = "Places"; query = "" },
                            addSelection = { ids, uris, target ->
                                if (target == null) { placeIds = ids; selectedPhoneUris = uris; newAlbum = true }
                                else {
                                    if (ids.isNotEmpty()) work { library.changeMembership(target, ids, true) }
                                    if (uris.isNotEmpty()) importUris(uris, target)
                                }
                            })
                        else if (photos.isEmpty()) EmptyState(Icons.Outlined.PhotoLibrary, if (query.isBlank()) "No photos yet" else "No matching photos", if (query.isBlank()) "Add photos to get started." else "Try another search.")
                        else PhotoGrid(photos, library, onOpen = { viewer = it; viewerIds = null }, modifier = Modifier.weight(1f), showMonthDial = album != null)
                    }
                    tab == 1 -> {
                        if (catalog.albums.isEmpty()) EmptyState(Icons.Outlined.Collections, "No albums yet", "Create an album or join with an invitation.")
                        else LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 100.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            items(catalog.albums.values.sortedByDescending { it.state.createdAt }, key = { it.state.id }) { item ->
                                val cover = item.state.activeIds().firstOrNull { catalog.photos[it]?.trashedAt == null && catalog.photos.containsKey(it) }
                                Column(Modifier.clickable { albumId = item.state.id; query = "" }) {
                                    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                                        if (cover != null) AsyncImage(library.thumbnail(cover), "Cover of ${item.state.title}", contentScale = ContentScale.Crop)
                                        else Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Collections, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer) }
                                    }
                                    Text(item.state.title, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
                                    if (!importing) AlbumTransferBar(transfer, item.state.id)
                                    Text(albumSyncLabel(albumStates[item.state.id]), style = MaterialTheme.typography.bodySmall)
                                    Text("${item.state.activeIds().size} photos", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    else -> LibraryScreen(catalog, updater, onCollection = { collection = it; tab = 0 }, onRename = { name -> work { library.edit { it.copy(device = it.device.copy(name = name.trim().limited(80).ifBlank { "My Android" })) } } }, internet = { connectionAlbum = null; connectionSettings = true })
                }
            }
            if (searchable && searchOpen) {
                BackHandler { closeSearch() }
                val focus = remember { FocusRequester() }
                Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(28.dp), shadowElevation = 6.dp) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus),
                        placeholder = { Text(if (album == null) "Search photos, captions, dates, albums" else "Search this album") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                        trailingIcon = { IconButton(onClick = ::closeSearch) { Icon(Icons.Outlined.Close, if (album == null) "Close photo search" else "Close album search") } },
                        singleLine = true, shape = RoundedCornerShape(28.dp))
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
    }
    if (newAlbum) TextDialog("New shared album", "Album name", "", "Create", { newAlbum = false; placeIds = emptySet(); selectedPhoneUris = emptyList() }) { title ->
        if (title.isNotBlank()) work { val id = library.createAlbum(title, placeIds); scope.launch { if (selectedPhoneUris.isNotEmpty()) importUris(selectedPhoneUris, id); selectedPhoneUris = emptyList(); newAlbum = false; placeIds = emptySet(); albumId = id; tab = 1 } }
    }
    if (rename && album != null) TextDialog("Rename album", "Album name", album.state.title, "Save", { rename = false }) { title -> work { library.renameAlbum(album.state.id, title) }; rename = false }
    if (deletingAlbum && album != null) AlertDialog(onDismissRequest = { deletingAlbum = false }, title = { Text("Delete ${album.state.title}?") }, text = { Text("Remove this album from this device and stop its sync. Originals stay in your library; other members keep their album.") }, confirmButton = { TextButton(onClick = { val id = album.state.id; work { library.deleteAlbum(id) }; deletingAlbum = false; albumId = null; tab = 1 }) { Text("Delete album") } }, dismissButton = { TextButton(onClick = { deletingAlbum = false }) { Text("Cancel") } })
    if (joinDialog) {
        var error by remember { mutableStateOf<String?>(null) }
        val invitation = remember(linkText) { runCatching { Invites.parse(linkText) }.getOrNull() }
        AlertDialog(onDismissRequest = { joinDialog = false }, title = { Text(invitation?.let { "Join ${it.album.title}?" } ?: "Join a shared album") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(linkText, { linkText = it; error = null }, label = { Text("Album link") }, maxLines = 3)
                Text("Anyone with the link can join and contribute. Share it with people you trust.", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(onClick = {
            scope.launch { try { val id = withContext(Dispatchers.IO) { library.join(Invites.parse(linkText)) }; albumId = id; tab = 1; joinDialog = false } catch (e: Exception) { error = e.message ?: "Invalid album link" } }
        }) { Text("Join album") } }, dismissButton = { TextButton(onClick = { joinDialog = false }) { Text("Cancel") } })
    }
    if (people && album != null) AddPeopleDialog(album, { people = false }, share, { connectionAlbum = album.state.id; people = false; connectionSettings = true })
    if (connectionSettings) InternetSettingsDialog(connectionAlbum?.let { catalog.albums[it] }, library, nearby) { connectionSettings = false }
    if (phonePicker) Dialog(onDismissRequest = { phonePicker = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { Column(Modifier.systemBarsPadding()) {
            Row { TextButton(onClick = { phonePicker = false }) { Text("Cancel") }; if (album != null && catalog.photos.isNotEmpty()) TextButton(onClick = { phonePicker = false; choosePhotos = true }) { Text("Choose saved photos") } }
            PhonePhotoBrowser(add = { importUris(it, pickerAlbum) }, systemPicker = { importInto(pickerAlbum) })
        } }
    }
    if (incomingPhotos.isNotEmpty()) AlertDialog(onDismissRequest = consumePhotos, title = { Text("Add ${incomingPhotos.size} photos to…") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            catalog.albums.values.forEach { target -> TextButton(onClick = { importUris(incomingPhotos, target.state.id); consumePhotos(); albumId = target.state.id; tab = 1 }) { Text(target.state.title) } }
            TextButton(onClick = { importUris(incomingPhotos, null); consumePhotos(); tab = 0 }) { Text("My PeerPhotos library") }
        }
    }, confirmButton = { TextButton(onClick = consumePhotos) { Text("Cancel") } })
    if (choosePhotos && album != null) PhotoSelection(catalog.photos.values.filter { it.trashedAt == null }.sortedByDescending { it.info.takenAt }, library, { choosePhotos = false }) { ids -> work { library.changeMembership(album.state.id, ids, true) }; choosePhotos = false }
    val viewing = viewerIds?.mapNotNull { catalog.photos[it] }?.filter { it.trashedAt == null } ?: photos
    if (viewer != null && viewing.any { it.info.id == viewer }) PhotoViewer(viewing.map { it.info.id }, viewer!!, library, catalog, albumId, { viewer = null }, { photo -> work { sharePhoto(photo) } }, ::work)
}

@Composable fun PhotoGrid(photos: List<Photo>, library: Library, onOpen: (String) -> Unit, modifier: Modifier = Modifier, showMonthDial: Boolean = false) {
    val groups = remember(photos, Locale.getDefault()) {
        val format = SimpleDateFormat("EEEE, MMM d, yyyy", Locale.getDefault())
        photos.groupBy { format.format(Date(it.info.takenAt)) }
    }
    val grid = rememberLazyGridState()
    Box(modifier) {
        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize(), state = grid, contentPadding = PaddingValues(bottom = 100.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            groups.forEach { (date, items) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = date, contentType = "day") { Text(date, Modifier.padding(18.dp, 20.dp, 18.dp, 12.dp), style = MaterialTheme.typography.titleSmall) }
                items(items, key = { it.info.id }, contentType = { "photo" }) { photo ->
                    Box(Modifier.aspectRatio(1f).clickable { onOpen(photo.info.id) }) {
                        AsyncImage(remember(library, photo.info.id) { library.thumbnail(photo.info.id) }, photo.info.caption.ifBlank { photo.info.fileName }, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (photo.favorite) Icon(Icons.Outlined.Star, "Favorite", Modifier.align(Alignment.BottomEnd).padding(6.dp).size(20.dp), tint = Color.White)
                        if (photo.info.isVideo) Text("▶ Video", Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.6f)).padding(4.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        if (showMonthDial) {
            val stops = remember(groups) { timelineStops(groups.values) { it.info.takenAt } }
            TimelineScrollDial(grid, stops, Modifier.align(Alignment.CenterEnd))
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

@Composable private fun AlbumTransferBar(transfer: Pair<String, Int>?, albumId: String) {
    if (transfer == null || transfer.first != albumId) return
    if (transfer.second < 0) return // No measurable total until the devices compare inventories.
    Row(verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(progress = { transfer.second / 100f }, modifier = Modifier.width(64.dp).height(4.dp))
        Text("${transfer.second}%", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelSmall)
    }
}

private fun albumSyncLabel(status: String?): String {
    val counts = status?.substringAfterLast(" · ")?.takeIf { it.endsWith(" received") }
    if (counts != null) return if (status.contains("Up to date")) "Up to date · $counts" else "Syncing · $counts"
    return if (status == null || status == "Waiting for another device") "Waiting for peer" else status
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
            if (album == null && catalog.internet == null) catalog.albums.values.filter { it.trystero != null || it.webrtc != null || it.relay != null }.forEach { existing ->
                TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { if (existing.trystero != null) library.setTrystero(null, requireNotNull(existing.trystero)) else if (existing.webrtc != null) library.setManaged(null, requireNotNull(existing.webrtc)) else library.setRelay(null, existing.relay) }; dismiss() } }) { Text("Use connection from ${existing.state.title}") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(localOnly, { localOnly = true }, label = { Text("Offline Wi-Fi") })
                FilterChip(!localOnly && trystero, { localOnly = false; trystero = true }, label = { Text("Automatic") })
                FilterChip(!localOnly && !trystero && managed, { localOnly = false; trystero = false; managed = true }, label = { Text("Legacy Metered") })
                FilterChip(!localOnly && !trystero && !managed, { localOnly = false; trystero = false; managed = false }, label = { Text("Self-hosted") })
            }
            if (localOnly) {
                Text("Connect devices on the same Wi-Fi or hotspot.")
                Text(if (hostHere) "Save and share a new invitation from this device." else "Local host: ${configured?.signalingUrl}")
                if (!hostHere) TextButton(onClick = { hostHere = true }) { Text("Host this group on this device") }
            } else if (trystero) {
                TextButton(onClick = { advanced = !advanced }) { Text("Advanced settings") }
                if (advanced) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(strategy == "nostr", { strategy = "nostr" }, label = { Text("Nostr") })
                        FilterChip(strategy == "ws-relay", { strategy = "ws-relay" }, label = { Text("Custom relay") })
                    }
                    OutlinedTextField(discoveryUrls, { discoveryUrls = it }, label = { Text("Relay URLs (optional for Nostr)") }, maxLines = 4)
                    OutlinedTextField(iceJson, { iceJson = it.take(24000) }, label = { Text("ICE server JSON") }, minLines = 3, maxLines = 6)
                    Row(Modifier.toggleable(force, role = Role.Checkbox) { force = it }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularCheckbox(force); Text("Force TURN relay") }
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
                    Row(Modifier.toggleable(force, role = Role.Checkbox) { force = it }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularCheckbox(force); Text("Force TURN relay", style = MaterialTheme.typography.bodySmall) }
                }
            } else {
                Text("Use the address and access token from your PeerPhotos relay operator.")
                OutlinedTextField(url, { url = it }, label = { Text("wss://relay.example.com/ws") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text("Relay access token") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            }
            Text("Share a new invitation after changing settings.", style = MaterialTheme.typography.bodySmall)
            if (album != null) Row(Modifier.toggleable(useDefault, role = Role.Checkbox) { useDefault = it }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularCheckbox(useDefault); Text("Use this connection for new albums") }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (profile != null) TextButton(onClick = { save(true) }) { Text(if (album == null) "Remove saved default" else "Disable internet sharing here") }
        }
    }, confirmButton = { TextButton(onClick = { save() }) { Text("Save") } }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable private fun LibraryScreen(catalog: Catalog, updater: AppUpdater, onCollection: (String) -> Unit, onRename: (String) -> Unit, internet: () -> Unit) {
    var rename by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Card { Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(formatBytes(catalog.photos.values.sumOf { it.info.size.toLong() }), style = MaterialTheme.typography.headlineLarge)
            Text("${catalog.photos.size} originals on this device", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } } }
        listOf("Favorites" to Icons.Outlined.StarOutline, "People" to Icons.Outlined.Face, "Places" to Icons.Outlined.Map, "Archive" to Icons.Outlined.Archive, "Trash" to Icons.Outlined.DeleteOutline).forEach { (title, icon) -> item {
            ListItem(modifier = Modifier.clickable { onCollection(title) }, headlineContent = { Text(title) }, leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.Outlined.ChevronRight, null) })
        } }
        item { HorizontalDivider(); ListItem(modifier = Modifier.clickable { rename = true }, headlineContent = { Text(catalog.device.name) }, supportingContent = { Text("Your name on nearby devices") }, leadingContent = { Icon(Icons.Outlined.Smartphone, null) }, trailingContent = { Icon(Icons.Outlined.Edit, null) }) }
        item { ListItem(modifier = Modifier.clickable(onClick = internet), headlineContent = { Text("Internet sharing") }, supportingContent = { Text(if (catalog.internet == null) "Set up once for new albums" else "Saved connection · Used for new albums") }, leadingContent = { Icon(Icons.Outlined.Public, null) }) }
        if (updater.supported) item { UpdateCard(updater) }
    }
    if (rename) TextDialog("Device name", "Name", catalog.device.name, "Save", { rename = false }) { onRename(it); rename = false }
}

@Composable private fun TextDialog(title: String, label: String, initial: String, action: String, dismiss: () -> Unit, confirm: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { OutlinedTextField(value, { value = it.limited(120) }, label = { Text(label) }, singleLine = true) }, confirmButton = { TextButton(enabled = value.isNotBlank(), onClick = { confirm(value) }) { Text(action) } }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable internal fun PhotoSelection(photos: List<Photo>, library: Library, dismiss: () -> Unit, action: String = "Add", confirm: (Set<String>) -> Unit) {
    var selection by remember { mutableStateOf(emptySet<String>()) }
    val days = remember(photos) {
        val dates = DateFormat.getDateInstance(DateFormat.LONG)
        photos.groupBy { dates.format(Date(it.info.takenAt)) }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) { TextButton(onClick = dismiss) { Text("Cancel") }; Text("${selection.size} selected", Modifier.weight(1f)); Button(enabled = selection.isNotEmpty(), onClick = { confirm(selection) }) { Text(action) } }
                val grid = rememberLazyGridState()
                val keys = remember(days) { days.values.flatten().map { it.info.id } }
                LazyVerticalGrid(GridCells.Adaptive(100.dp), Modifier.dragSelect(grid, keys, selection) { selection = it }, state = grid) {
                    days.forEach { (date, group) ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            val ids = group.map { it.info.id }
                            val all = selection.containsAll(ids)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(date, Modifier.weight(1f).padding(12.dp))
                                DaySelectionButton(date, all) {
                                    selection = if (all) selection - ids.toSet() else selection + ids
                                }
                            }
                        }
                        items(group, key = { it.info.id }) { photo ->
                            Box(Modifier.padding(2.dp).aspectRatio(1f).clickable { selection = if (photo.info.id in selection) selection - photo.info.id else selection + photo.info.id }) {
                                AsyncImage(library.thumbnail(photo.info.id), photo.info.fileName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                CircularCheckbox(photo.info.id in selection, Modifier.align(Alignment.TopEnd).padding(4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PhotoViewer(ids: List<String>, initial: String, library: Library, catalog: Catalog, albumId: String?, dismiss: () -> Unit, share: (Photo) -> Unit, work: (() -> Unit) -> Unit, phoneItems: Map<String, PhonePhoto> = emptyMap(), addPhone: ((Uri, String) -> Unit)? = null) {
    val pager = rememberPagerState(initialPage = ids.indexOf(initial).coerceAtLeast(0), pageCount = { ids.size })
    val current = ids.getOrNull(pager.currentPage) ?: return
    val photo = catalog.photos[current]
    val phone = phoneItems[current]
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
                    Text(DateFormat.getDateInstance().format(Date(photo?.info?.takenAt ?: phone?.takenAt ?: 0L)), Modifier.weight(1f))
                    if (photo != null) IconButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(favorite = !it.favorite) } } }) { Icon(if (photo.favorite) Icons.Outlined.Star else Icons.Outlined.StarOutline, "Toggle favorite") }
                }
                HorizontalPager(pager, Modifier.weight(1f), key = { ids[it] }) { page ->
                    val saved = catalog.photos[ids[page]]
                    val local = phoneItems[ids[page]]
                    when {
                        saved?.info?.isVideo == true -> VideoOriginalView(Uri.fromFile(library.original(saved.info.id)), page == pager.currentPage, Modifier.fillMaxSize())
                        saved != null -> FaceOriginalView(saved, library, Modifier.fillMaxSize())
                        local?.video == true -> VideoOriginalView(local.uri, page == pager.currentPage, Modifier.fillMaxSize())
                        local != null -> ZoomImage(local.uri, local.name, Modifier.fillMaxSize())
                    }
                }
                if (photo == null) {
                    TextButton(onClick = { addToAlbum = true }) { Text("Add to album") }
                    return@Column
                }
                Text(if (photo.copies.isEmpty()) "Only on this device" else "${photo.copies.size + 1} copies seen at last sync", Modifier.align(Alignment.CenterHorizontally).padding(8.dp), style = MaterialTheme.typography.labelMedium)
                FacePeopleStrip(photo, catalog, library)
                if (!photo.info.isVideo) Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    if (photo.insights?.location != null) TextButton(onClick = { mapping = true }) { Text(photo.placeName(catalog.placeNames) ?: "View location") }
                }
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton(onClick = { share(photo) }) { Icon(Icons.Outlined.Share, "Share or save photo") }
                    IconButton(onClick = { addToAlbum = true }) { Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, "Add to album") }
                    IconButton(onClick = { info = true }) { Icon(Icons.Outlined.Info, "Photo details") }
                    IconButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(archived = !it.archived) } }; dismiss() }) { Icon(Icons.Outlined.Archive, "Toggle archive") }
                    Box {
                        var removalMenu by remember(photo.info.id) { mutableStateOf(false) }
                        val localAction = if (photo.trashedAt == null) "Move to trash" else "Delete permanently"
                        IconButton(onClick = { if (albumId == null) deleting = true else removalMenu = true }) {
                            Icon(Icons.Outlined.DeleteOutline, if (albumId == null) localAction else "Removal options")
                        }
                        if (albumId != null) DropdownMenu(expanded = removalMenu, onDismissRequest = { removalMenu = false }) {
                            DropdownMenuItem(text = { Text("Remove from this album") }, onClick = {
                                removalMenu = false; work { library.changeMembership(albumId, setOf(photo.info.id), false) }; dismiss()
                            })
                            DropdownMenuItem(text = { Text(localAction) }, onClick = { removalMenu = false; deleting = true })
                            DropdownMenuItem(text = { Text("Delete for everyone", color = MaterialTheme.colorScheme.error) }, onClick = { removalMenu = false; deletingEveryone = true })
                        }
                    }
                }
                if (photo.trashedAt != null) TextButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(trashedAt = null) } }; dismiss() }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Restore photo") }
            }
        }
    }
    if (photo != null && info) {
        var caption by remember(photo.info.id) { mutableStateOf(photo.info.caption) }
        AlertDialog(onDismissRequest = { info = false }, title = { Text("Photo details") }, text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(photo.info.fileName); Text("${photo.info.width} × ${photo.info.height} · ${formatBytes(photo.info.size.toLong())}")
            photo.semanticTags?.let { tags ->
                if (tags.objects.isNotEmpty()) Text("Objects: ${tags.objects.joinToString()}")
            }
            photo.placeName(catalog.placeNames)?.let { Text("Location: $it") }
            Text("Original stored locally. ${photo.copies.size} other copies last seen.")
            Text(photo.insights?.location?.let { "GPS: %.6f, %.6f".format(it.latitude, it.longitude) } ?: "No GPS metadata")
            if (photo.insights?.error != null) TextButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(insights = null) } }; info = false }) { Text("Retry face analysis") }
            photo.copies.values.forEach { Text("${it.name} · ${DateFormat.getDateInstance().format(Date(it.lastSeen))}", style = MaterialTheme.typography.bodySmall) }
            OutlinedTextField(caption, { caption = it.limited(1000) }, label = { Text("Caption (local)") })
        } }, confirmButton = { TextButton(onClick = { work { library.changePhoto(photo.info.id) { it.copy(info = it.info.copy(caption = caption)) } }; info = false }) { Text("Save") } })
    }
    if (photo != null && mapping) Dialog(onDismissRequest = { mapping = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { Column(Modifier.systemBarsPadding()) {
            TextButton(onClick = { mapping = false }) { Text("Back to photo") }
            PhotoPlaces(listOf(photo), catalog.placeNames, open = { mapping = false }, modifier = Modifier.weight(1f))
        } }
    }
    if (addToAlbum) AlertDialog(onDismissRequest = { addToAlbum = false }, title = { Text("Add to album") }, text = { Column { if (catalog.albums.isEmpty()) Text("Create an album in the Albums tab first."); catalog.albums.values.forEach { album -> TextButton(onClick = { if (photo != null) work { library.changeMembership(album.state.id, setOf(photo.info.id), true) } else if (phone != null) { addPhone?.invoke(phone.uri, album.state.id); dismiss() }; addToAlbum = false }) { Text(album.state.title) } } } }, confirmButton = { TextButton(onClick = { addToAlbum = false }) { Text("Done") } })
    if (photo != null && deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text(if (photo.trashedAt == null) "Move to trash?" else "Delete permanently?") }, text = { Text(if (photo.trashedAt == null) "You can restore this photo from your library's Trash. Other members keep their copies." else "This removes this device's original. Other members keep their copies; syncing the album may download it again.") }, confirmButton = { TextButton(onClick = { work { if (photo.trashedAt == null) library.changePhoto(photo.info.id) { it.copy(trashedAt = System.currentTimeMillis()) } else library.deletePhoto(photo.info.id) }; deleting = false; dismiss() }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    if (photo != null && deletingEveryone && albumId != null) AlertDialog(onDismissRequest = { deletingEveryone = false }, title = { Text("Delete for everyone?") }, text = { Text("Permanently remove this item from this shared album. Updated members remove it and unneeded PeerPhotos copies when they reconnect. Other albums, independently kept copies, gallery originals and exports stay. This original cannot be re-added to this album. All members need PeerPhotos 0.7.0 or newer.") }, confirmButton = { TextButton(onClick = { work { library.deleteForEveryone(albumId, setOf(photo.info.id)) }; deletingEveryone = false; dismiss() }) { Text("Delete for everyone") } }, dismissButton = { TextButton(onClick = { deletingEveryone = false }) { Text("Cancel") } })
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
