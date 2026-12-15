import SwiftUI
import PhotosUI
import Photos
import UniformTypeIdentifiers
import ImageIO
import AVKit

struct RootView: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var nearby: NearbySync
    @State private var selection = 0
    @State private var joining = false
    @State private var link = ""
    var body: some View {
        TabView(selection: $selection) {
            NavigationStack { GalleryView(collection: .all) }.tabItem { Label("Photos", systemImage: "photo.on.rectangle.angled") }.tag(0)
            NavigationStack { AlbumsView() }.tabItem { Label("Albums", systemImage: "rectangle.stack") }.tag(1)
            NavigationStack { NearbyView() }.tabItem { Label("Sync", systemImage: "arrow.triangle.2.circlepath") }.tag(2)
            NavigationStack { LibraryView() }.tabItem { Label("Library", systemImage: "square.grid.2x2") }.tag(3)
        }
        .onOpenURL { url in link = url.absoluteString; joining = true }
        .sheet(isPresented: $joining) { JoinAlbumView(initial: link) { selection = 1 } }
        .onChange(of: nearby.busy) { _, busy in UIApplication.shared.isIdleTimerDisabled = busy }
    }
}

enum PhotoCollection: String { case all = "All photos", favorites = "Favorites", faces = "Photos with faces", archive = "Archive", trash = "Trash" }

struct GalleryView: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var nearby: NearbySync
    var collection: PhotoCollection = .all
    var albumID: String? = nil
    @State private var query = ""
    @State private var viewing: PhotoSelection?
    @State private var choosing = false
    @State private var people = false
    @State private var rename = false
    @State private var deletingAlbum = false
    @Environment(\.dismiss) private var dismissAlbum
    @State private var albumName = ""
    @State private var error: String?
    private var album: Album? { albumID.flatMap { library.catalog.albums[$0] } }
    private var photos: [Photo] {
        library.catalog.photos.values.filter { photo in
            let visible: Bool
            if let album { visible = photo.trashedAt == nil && album.state.activeIDs.contains(photo.id) }
            else { switch collection {
            case .all: visible = photo.trashedAt == nil && !photo.archived
            case .favorites: visible = photo.trashedAt == nil && photo.favorite
            case .faces: visible = photo.trashedAt == nil && !photo.archived && photo.insights?.faces.isEmpty == false
            case .archive: visible = photo.trashedAt == nil && photo.archived
            case .trash: visible = photo.trashedAt != nil
            } }
            let albumNames = library.catalog.albums.values.filter { $0.state.activeIDs.contains(photo.id) }.map(\.state.title).joined(separator: " ")
            let people = (photo.faceIndex?.faces ?? []).compactMap { library.catalog.people?[$0.personId]?.name }.joined(separator: " ")
            let haystack = "\(photo.info.fileName) \(photo.info.caption) \(photoDate(photo.info.takenAt).formatted(date: .long, time: .omitted)) \(albumNames) \(people)"
            return visible && (query.isEmpty || haystack.localizedCaseInsensitiveContains(query))
        }.sorted { $0.info.takenAt > $1.info.takenAt }
    }
    private var groups: [(Date, [Photo])] {
        let grouped = Dictionary(grouping: photos) { Calendar.current.startOfDay(for: photoDate($0.info.takenAt)) }
        return grouped.keys.sorted(by: >).map { ($0, grouped[$0]!) }
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if let album {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("\(photos.count) on this device · \(album.state.activeIDs.count) in album").foregroundStyle(.secondary)
                        HStack {
                            Button { choosing = true } label: { Label("In PeerPhotos", systemImage: "plus") }.buttonStyle(.bordered)
                            NavigationLink { NearbyView(initialAlbumID: album.id) } label: { Label("Sync", systemImage: "arrow.triangle.2.circlepath") }.buttonStyle(.borderedProminent)
                        }
                        AlbumSyncStatus(automatic: nearby.automatic, album: album)
                    }.padding(.horizontal)
                } else if collection == .all {
                    Label("Your memories. On your devices.", systemImage: "lock.iphone").font(.subheadline.weight(.medium)).foregroundStyle(.teal).padding(.horizontal)
                }
                if photos.isEmpty {
                    ContentUnavailableView(query.isEmpty ? (album == nil ? "Make room for your memories" : "A shared story starts here") : "No matching memories", systemImage: "photo.on.rectangle.angled", description: Text(album == nil ? "Add your favorite photos. Organize them into albums and share directly with the people who were there." : "Add photos or sync with another member to collect everyone's memories."))
                        .padding(.top, 55)
                } else {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 105), spacing: 2)], spacing: 2) {
                        ForEach(groups, id: \.0) { date, items in
                            Section {
                                ForEach(items) { photo in
                                    Button { viewing = PhotoSelection(id: photo.id, ids: photos.map(\.id)) } label: { PhotoTile(photo: photo).aspectRatio(1, contentMode: .fit) }.buttonStyle(.plain)
                                        .contextMenu {
                                            Button(photo.favorite ? "Remove favorite" : "Favorite", systemImage: "star") { mutate { try library.changePhoto(photo.id) { $0.favorite.toggle() } } }
                                            Button(photo.archived ? "Unarchive" : "Archive", systemImage: "archivebox") { mutate { try library.changePhoto(photo.id) { $0.archived.toggle() } } }
                                        }
                                }
                            } header: { Text(date.formatted(.dateTime.weekday(.wide).month().day().year())).font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal).padding(.top, 20).padding(.bottom, 10) }
                        }
                    }
                }
            }.padding(.vertical)
        }
        .background(Color(.systemGroupedBackground))
        .navigationTitle(album?.state.title ?? collection.rawValue)
        .searchable(text: $query, prompt: "Photos, captions, dates, albums")
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                ImportPhotosButton(albumID: albumID)
                if let album {
                    Button { people = true } label: { Label("Add people", systemImage: "person.badge.plus") }
                    Button { albumName = album.state.title; rename = true } label: { Label("Rename", systemImage: "pencil") }
                    Button(role: .destructive) { deletingAlbum = true } label: { Label("Delete album", systemImage: "trash") }
                }
            }
        }
        .fullScreenCover(item: $viewing) { PhotoViewer(selection: $0, albumID: albumID) }
        .sheet(isPresented: $choosing) { if let album { ChoosePhotosView(albumID: album.id) } }
        .sheet(isPresented: $people) { if let album { AddPeopleView(albumID: album.id) } }
        .alert("Rename album", isPresented: $rename) {
            TextField("Album name", text: $albumName)
            Button("Save") { if let album { mutate { try library.renameAlbum(album.id, title: albumName) } } }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Delete this album?", isPresented: $deletingAlbum) {
            Button("Delete album", role: .destructive) { if let album { do { try library.deleteAlbum(album.id); dismissAlbum() } catch { self.error = error.localizedDescription } } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Remove this album from this device and stop its sync. Originals stay in your library; other members keep their album.") }
        .errorAlert($error)
    }
    private func mutate(_ action: @escaping () throws -> Void) { Task { do { try await Task.detached { try action() }.value } catch { self.error = error.localizedDescription } } }
}

private struct PickedPhoto: Transferable {
    var url: URL
    var name: String
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            let size = try received.file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            try check(size <= maxPhotoBytes, "This photo exceeds 50 MB")
            let target = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.copyItem(at: received.file, to: target)
            return PickedPhoto(url: target, name: received.file.lastPathComponent)
        }
        FileRepresentation(importedContentType: .movie) { received in
            let size = try received.file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            try check(size <= maxPhotoBytes, "This video exceeds 50 MB")
            let target = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension(received.file.pathExtension)
            try FileManager.default.copyItem(at: received.file, to: target)
            return PickedPhoto(url: target, name: received.file.lastPathComponent)
        }
    }
}

struct ImportPhotosButton: View {
    @EnvironmentObject var library: Library
    var albumID: String?
    @State private var items: [PhotosPickerItem] = []
    @State private var importing = false
    @State private var error: String?
    var body: some View {
        Group {
            if importing { ProgressView().accessibilityLabel("Saving photos") }
            else { PhotosPicker(selection: $items, maxSelectionCount: 50, matching: .any(of: [.images, .videos]), preferredItemEncoding: .current) { Label("Add photos and videos", systemImage: "plus") } }
        }
        .onChange(of: items) { _, selected in
            guard !selected.isEmpty else { return }
            Task {
                importing = true
                defer { importing = false; items = [] }
                do {
                    for item in selected {
                        guard let file = try await item.loadTransferable(type: PickedPhoto.self) else { throw PeerPhotosError("Couldn't read this photo") }
                        defer { try? FileManager.default.removeItem(at: file.url) }
                        let library = library
                        let mime = item.supportedContentTypes.first(where: { $0.conforms(to: .movie) || $0.conforms(to: .video) })?.preferredMIMEType
                        try await Task.detached { let bytes = try Data(contentsOf: file.url); try library.importPhoto(bytes: bytes, fileName: file.name, albumID: albumID, mimeTypeHint: mime) }.value
                    }
                } catch { self.error = error.localizedDescription }
            }
        }
        .errorAlert($error)
    }
}

struct PhotoTile: View {
    @EnvironmentObject var library: Library
    let photo: Photo
    @State private var image: UIImage?
    var body: some View {
        GeometryReader { geometry in
            ZStack(alignment: .bottomTrailing) {
                Color(.secondarySystemFill)
                if let image { Image(uiImage: image).resizable().scaledToFill().frame(width: geometry.size.width, height: geometry.size.height).clipped() }
                else { Image(systemName: "photo").foregroundStyle(.secondary).frame(maxWidth: .infinity, maxHeight: .infinity) }
                if photo.favorite { Image(systemName: "star.fill").foregroundStyle(.white).shadow(radius: 2).padding(8) }
                if photo.info.isVideo { Image(systemName: "play.circle.fill").foregroundStyle(.white).shadow(radius: 2).padding(8).frame(maxWidth: .infinity, alignment: .leading) }
            }
        }
        .accessibilityLabel(photo.info.caption.isEmpty ? photo.info.fileName : photo.info.caption)
        .task(id: photo.id) { let url = library.thumbnail(photo.id); image = await Task.detached { loadDisplayImage(url, maximumPixels: 500) }.value }
    }
}

struct AlbumsView: View {
    @EnvironmentObject var library: Library
    @State private var creating = false
    @State private var joining = false
    @State private var title = ""
    @State private var error: String?
    var body: some View {
        ScrollView {
            if library.catalog.albums.isEmpty { ContentUnavailableView("Better, together", systemImage: "rectangle.stack.badge.person.crop", description: Text("Trips, little moments, and everything in between. Create an album, then invite your people with a link.")).padding(.top, 80) }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 16)], spacing: 24) {
                ForEach(library.catalog.albums.values.sorted { $0.state.createdAt > $1.state.createdAt }) { album in
                    NavigationLink { GalleryView(albumID: album.id) } label: {
                        VStack(alignment: .leading, spacing: 8) {
                            Group {
                                if let cover = album.state.activeIDs.compactMap({ library.catalog.photos[$0] }).first(where: { $0.trashedAt == nil }) { PhotoTile(photo: cover) }
                                else { ZStack { Color.teal.opacity(0.12); Image(systemName: "rectangle.stack").font(.largeTitle).foregroundStyle(.teal) } }
                            }.aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: 22))
                            Text(album.state.title).font(.headline).foregroundStyle(.primary)
                            Text("\(album.state.activeIDs.count) photos · \(album.peers.count + 1) seen devices").font(.caption).foregroundStyle(.secondary)
                        }
                    }.buttonStyle(.plain)
                }
            }.padding()
        }
        .background(Color(.systemGroupedBackground))
        .navigationTitle("Albums")
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { joining = true } label: { Label("Join album", systemImage: "link") }
                Button { title = ""; creating = true } label: { Label("New album", systemImage: "plus") }
            }
        }
        .sheet(isPresented: $joining) { JoinAlbumView() {} }
        .alert("New shared album", isPresented: $creating) {
            TextField("Album name", text: $title)
            Button("Create") { Task { do { let name = title; _ = try await Task.detached { try library.createAlbum(name) }.value } catch { self.error = error.localizedDescription } } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Give your shared story a name.") }
        .errorAlert($error)
    }
}

struct JoinAlbumView: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    var initial = ""
    var joined: () -> Void
    @State private var link = ""
    @State private var error: String?
    private var invitation: Invitation? { try? Invites.parse(link) }
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("Paste an album link to join. Sync with another member nearby, or use the album's managed WebRTC or relay settings.")
                    TextField("Album link", text: $link, axis: .vertical).lineLimit(2...5).textInputAutocapitalization(.never).autocorrectionDisabled()
                    PasteButton(payloadType: String.self) { strings in link = strings.first ?? "" }
                }
                if let invitation { Section("You're invited") {
                    Label(invitation.album.title, systemImage: "rectangle.stack.badge.person.crop").font(.headline)
                    if let relay = invitation.relay { Text("Internet relay: \(URL(string: relay.url)?.host ?? relay.url)").font(.footnote) }
                    if let managed = invitation.webrtc { Text("Managed WebRTC: \(URL(string: managed.signalingUrl)?.host ?? managed.signalingUrl)").font(.footnote) }
                } }
                Section { Text("Anyone with this link can join and contribute. Share it with people you trust.").font(.footnote).foregroundStyle(.secondary) }
                if let error { Text(error).foregroundStyle(.red) }
                Button("Join album") {
                    Task {
                        do { let invite = try Invites.parse(link); let repository = library; _ = try await Task.detached { try repository.join(invite) }.value; joined(); dismiss() }
                        catch { self.error = error.localizedDescription }
                    }
                }.disabled(invitation == nil)
            }
            .navigationTitle("Join an album").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .onAppear { link = initial }
        }
    }
}

struct NearbyView: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var nearby: NearbySync
    var initialAlbumID: String? = nil
    @State private var selection = ""
    @State private var configuring = false
    private var albums: [Album] { library.catalog.albums.values.sorted { $0.state.title < $1.state.title } }
    private var album: Album? { library.catalog.albums[selection] ?? albums.first }
    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 14) {
                    Image(systemName: "wifi").font(.largeTitle).foregroundStyle(.tint)
                    Text("Your people. Connected.").font(.title2.bold())
                    Text("Trystero discovers album members automatically. WebRTC transfers originals with configurable TURN fallback. Choose Offline Wi-Fi for a local network. Keep both apps open.")
                    Text("Photos are encrypted end to end. Stored only on your devices.").font(.footnote.weight(.semibold)).foregroundStyle(.teal)
                }.padding(.vertical, 12)
            }
            Section("Album to sync") {
                if albums.isEmpty { Text("Create or join an album first.").foregroundStyle(.secondary) }
                else {
                    Picker("Album", selection: $selection) { ForEach(albums) { Text($0.state.title).tag($0.id) } }
                    if let album, let link = try? Invites.webLink(album) { ShareLink(item: link) { Label("Share album invitation", systemImage: "link") } }
                }
            }
            if let album {
                Section {
                    if album.trystero != nil {
                        LabeledContent("Discovery", value: "Trystero")
                        Button("Internet sync", systemImage: "globe") { nearby.connectInternet(albumID: album.id) }.disabled(nearby.busy)
                    } else if let managed = album.webrtc {
                        LabeledContent(managed.localOnly ? "Offline Wi-Fi" : "Managed WebRTC", value: URL(string: managed.signalingUrl)?.host ?? "Metered")
                        Button("Internet sync", systemImage: "globe") { nearby.connectInternet(albumID: album.id) }.disabled(nearby.busy)
                    } else if let relay = album.relay {
                        LabeledContent("Relay", value: URL(string: relay.url)?.host ?? relay.url)
                        Button("Internet sync", systemImage: "globe") { nearby.connectInternet(albumID: album.id) }.disabled(nearby.busy)
                    } else { Text("Set up Metered signaling and TURN, or choose your own PeerPhotos relay.") }
                    Button(album.relay == nil && album.webrtc == nil ? "Set up" : "Edit settings") { configuring = true }.disabled(nearby.busy)
                    AlbumSyncStatus(automatic: nearby.automatic, album: album)
                } header: { Text("Internet sharing") } footer: { Text("Keep the apps open. Shared albums sync automatically. Provider connection and TURN usage limits apply.") }
            }
            Section("Nearby · direct Wi-Fi") {
                if nearby.peers.isEmpty { HStack { ProgressView(); Text("Looking for nearby devices…").foregroundStyle(.secondary) } }
                ForEach(nearby.peers) { peer in
                    HStack {
                        Label(peer.id, systemImage: "iphone.and.arrow.forward").font(.subheadline)
                        Spacer()
                        Button("Sync") { if let album { nearby.connect(peer, albumID: album.id) } }.buttonStyle(.borderedProminent).disabled(album == nil || nearby.busy)
                    }
                }
            }
            Section {
                if nearby.busy { HStack { ProgressView(); Spacer(); Button("Cancel sync") { nearby.cancelSync() } } }
                Text(nearby.status).foregroundStyle(.teal)
            } footer: { Text("Keep both apps open until syncing finishes. If interrupted, reconnect: completed photos are skipped. Guest Wi-Fi may block direct connections.") }
        }
        .navigationTitle("Sync")
        .onAppear { if selection.isEmpty { selection = initialAlbumID ?? albums.first?.id ?? "" } }
        .sheet(isPresented: $configuring) { if let album { InternetSettingsView(album: album) } }
    }
}

struct LibraryView: View {
    @EnvironmentObject var library: Library
    @State private var renaming = false
    @State private var internet = false
    @State private var name = ""
    @State private var error: String?
    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Made for your memories.\nOwned by you.").font(.title2.bold())
                    Text(ByteCountFormatter.string(fromByteCount: Int64(library.catalog.photos.values.reduce(0) { $0 + $1.info.size }), countStyle: .file)).font(.largeTitle.bold())
                    Text("\(library.catalog.photos.count) originals on this device").foregroundStyle(.secondary)
                    Text("Uses your device storage. No hosted storage bill.").font(.footnote)
                }.padding(.vertical)
            }
            Section {
                NavigationLink { GalleryView(collection: .favorites) } label: { Label("Favorites", systemImage: "star") }
                NavigationLink { GalleryView(collection: .faces) } label: { Label("Faces", systemImage: "face.smiling") }
                NavigationLink { PeopleView() } label: { Label("People", systemImage: "person.2") }
                NavigationLink { PlacesView() } label: { Label("Places", systemImage: "map") }
                NavigationLink { GalleryView(collection: .archive) } label: { Label("Archive", systemImage: "archivebox") }
                NavigationLink { GalleryView(collection: .trash) } label: { Label("Trash", systemImage: "trash") }
            }
            Section("Your device") { Button { name = library.catalog.device.name; renaming = true } label: { LabeledContent("Device name", value: library.catalog.device.name) } }
            Section { Button { internet = true } label: { LabeledContent("Internet sharing", value: library.catalog.internet == nil ? "Set up once" : "Saved for new albums") } }
            Section("About your copies") {
                Text("A shared album is backed up only after another device saves its photos. Copy counts show the last successful sync, not whether a device still has the file. Deleting PeerPhotos removes this device's library.")
                Text("Search is local: filenames, captions, dates, and album names. Trash stays until you delete it permanently. Favorites and archive choices stay private to this device.")
            }.font(.subheadline).foregroundStyle(.secondary)
        }
        .navigationTitle("Your library")
        .sheet(isPresented: $internet) { InternetSettingsView() }
        .alert("Device name", isPresented: $renaming) {
            TextField("Name", text: $name)
            Button("Save") { let value = name.trimmingCharacters(in: .whitespacesAndNewlines).limited(80); Task { do { try await Task.detached { try library.edit { $0.device.name = value.isEmpty ? "My iPhone" : value } }.value } catch { self.error = error.localizedDescription } } }
            Button("Cancel", role: .cancel) {}
        }
        .errorAlert($error)
    }
}

struct ChoosePhotosView: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    let albumID: String
    @State private var selected = Set<String>()
    @State private var error: String?
    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 3)], spacing: 3) {
                    ForEach(library.catalog.photos.values.filter { $0.trashedAt == nil }.sorted { $0.info.takenAt > $1.info.takenAt }) { photo in
                        Button { if selected.contains(photo.id) { selected.remove(photo.id) } else { selected.insert(photo.id) } } label: {
                            PhotoTile(photo: photo).aspectRatio(1, contentMode: .fit).overlay(alignment: .topTrailing) { Image(systemName: selected.contains(photo.id) ? "checkmark.circle.fill" : "circle").font(.title2).foregroundStyle(selected.contains(photo.id) ? Color.accentColor : .white).padding(6) }
                        }.buttonStyle(.plain)
                    }
                }
            }
            .navigationTitle("\(selected.count) selected").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Add") { let ids = selected; Task { do { try await Task.detached { try library.changeMembership(albumID, ids: ids, present: true) }.value; dismiss() } catch { self.error = error.localizedDescription } } }.disabled(selected.isEmpty) }
            }
            .errorAlert($error)
        }
    }
}

struct PhotoSelection: Identifiable { var id: String; var ids: [String] }
struct PhotoViewer: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    let selection: PhotoSelection
    let albumID: String?
    @State private var selected = ""
    @State private var details = false
    @State private var addToAlbum = false
    @State private var deleting = false
    @State private var deletingEveryone = false
    @State private var mapping = false
    @State private var error: String?
    @State private var shareURL: URL?
    private var photo: Photo? { library.catalog.photos[selected.isEmpty ? selection.id : selected] }
    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                TabView(selection: $selected) {
                    ForEach(selection.ids, id: \.self) { id in
                        if let item = library.catalog.photos[id] { Group { if item.info.isVideo { VideoOriginal(url: library.original(id), active: selected == id) } else { ZoomPhoto(url: library.original(id), faces: item.insights?.faces ?? []) } }.tag(id).accessibilityLabel(item.info.fileName) }
                    }
                }.tabViewStyle(.page(indexDisplayMode: .never))
            }
            .navigationTitle(photo.map { photoDate($0.info.takenAt).formatted(date: .abbreviated, time: .omitted) } ?? "Photo").navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.black, for: .navigationBar, .bottomBar).toolbarBackground(.visible, for: .navigationBar, .bottomBar)
            .toolbarColorScheme(.dark, for: .navigationBar, .bottomBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button { dismiss() } label: { Label("Close", systemImage: "xmark") } }
                if let photo {
                    ToolbarItem(placement: .topBarTrailing) { Button { mutate { try library.changePhoto(photo.id) { $0.favorite.toggle() } } } label: { Label("Favorite", systemImage: photo.favorite ? "star.fill" : "star") } }
                    ToolbarItemGroup(placement: .bottomBar) {
                        Button { mutate { let url = try library.export(photo); awaitMain { shareURL = url } } } label: { Label("Share or save", systemImage: "square.and.arrow.up") }
                        Spacer()
                        Button { addToAlbum = true } label: { Label("Add to album", systemImage: "rectangle.stack.badge.plus") }
                        Spacer()
                        Button { details = true } label: { Label("Details", systemImage: "info.circle") }
                        Spacer()
                        Menu {
                            if photo.insights?.location != nil { Button("View GPS map", systemImage: "map") { mapping = true } }
                            Button(photo.archived ? "Unarchive" : "Archive", systemImage: "archivebox") { mutate { try library.changePhoto(photo.id) { $0.archived.toggle() } } }
                            if photo.trashedAt != nil { Button("Restore photo", systemImage: "arrow.uturn.backward") { mutate { try library.changePhoto(photo.id) { $0.trashedAt = nil } }; dismiss() } }
                            if let albumID { Button("Remove from album", systemImage: "rectangle.stack.badge.minus") { mutate { try library.changeMembership(albumID, ids: [photo.id], present: false) }; dismiss() } }
                            if albumID != nil { Button("Delete for everyone", systemImage: "trash.slash", role: .destructive) { deletingEveryone = true } }
                            Button(photo.trashedAt == nil ? "Move to trash" : "Delete permanently", systemImage: "trash", role: .destructive) { deleting = true }
                        } label: { Label("More", systemImage: "ellipsis.circle") }
                    }
                }
            }
            .safeAreaInset(edge: .bottom) { if let photo { VStack(spacing: 0) { FacePeopleStrip(photo: photo); Text(photo.copies.isEmpty ? "Only on this device" : "\(photo.copies.count + 1) copies seen at last sync").font(.caption).padding(8) }.foregroundStyle(.white.opacity(0.8)).frame(maxWidth: .infinity).background(.black) } }
            .onAppear { selected = selection.id }
            .onChange(of: photo?.id) { _, id in if id == nil { dismiss() } }
            .onChange(of: albumID.flatMap { library.catalog.albums[$0]?.state.entries[selected]?.purged }) { _, purged in if purged == true { dismiss() } }
            .sheet(isPresented: $details) { if let photo { PhotoDetails(photoID: photo.id) } }
            .sheet(isPresented: $mapping) { if let photo { NavigationStack { PlacesView(photoIDs: [photo.id]).toolbar { Button("Done") { mapping = false } } } } }
            .sheet(isPresented: $addToAlbum) {
                NavigationStack { List(library.catalog.albums.values.sorted { $0.state.title < $1.state.title }) { album in Button(album.state.title) { if let photo { mutate { try library.changeMembership(album.id, ids: [photo.id], present: true) } }; addToAlbum = false } }.overlay { if library.catalog.albums.isEmpty { ContentUnavailableView("No albums yet", systemImage: "rectangle.stack", description: Text("Create an album in the Albums tab first.")) } }.navigationTitle("Add to album").toolbar { Button("Done") { addToAlbum = false } } }
            }
            .sheet(isPresented: Binding(get: { shareURL != nil }, set: { if !$0 { shareURL = nil } })) { if let shareURL { ActivitySheet(items: [shareURL]) } }
            .confirmationDialog(photo?.trashedAt == nil ? "Move this photo to trash?" : "Delete this device's original permanently?", isPresented: $deleting, titleVisibility: .visible) {
                Button("Delete", role: .destructive) { if let photo { mutate { if photo.trashedAt == nil { try library.changePhoto(photo.id) { $0.trashedAt = nowMillis() } } else { try library.deletePhoto(photo.id) } } }; dismiss() }
            } message: { Text("Other members keep their copies. Permanently deleted album photos may download again when syncing.") }
            .confirmationDialog("Delete for everyone?", isPresented: $deletingEveryone, titleVisibility: .visible) {
                Button("Delete for everyone", role: .destructive) {
                    if let photo, let albumID { mutate { try library.deleteForEveryone(albumID, ids: [photo.id]); awaitMain { dismiss() } } }
                }
            } message: { Text("Permanently remove this item from this shared album. Updated members remove it and unneeded PeerPhotos copies when they reconnect. Other albums, independently kept copies, gallery originals and exports stay. This original cannot be re-added to this album. All members need PeerPhotos 0.7.0 or newer.") }
            .errorAlert($error)
        }
    }
    private func mutate(_ action: @escaping () throws -> Void) { Task { do { try await Task.detached { try action() }.value } catch { self.error = error.localizedDescription } } }
}

struct PhotoDetails: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    let photoID: String
    @State private var caption = ""
    @State private var error: String?
    var body: some View {
        NavigationStack {
            Form {
                if let photo = library.catalog.photos[photoID] {
                    Section("Original") {
                        Text(photo.info.fileName)
                        Text("\(photo.info.width) × \(photo.info.height) · \(ByteCountFormatter.string(fromByteCount: Int64(photo.info.size), countStyle: .file))")
                        Text(photoDate(photo.info.takenAt).formatted(date: .long, time: .shortened))
                    }
                    Section("Caption (local)") { TextField("Add a caption", text: $caption, axis: .vertical).lineLimit(3...6) }
                    Section("Local image analysis") {
                        if let insights = photo.insights {
                            Text(insights.error == nil ? "\(insights.faces.count) faces detected" : "Face analysis unavailable")
                            if let point = insights.location { NavigationLink { PlacesView(photoIDs: [photo.id]) } label: { Label(String(format: "%.6f, %.6f", point.latitude, point.longitude), systemImage: "map") } }
                            else { Text("No GPS metadata").foregroundStyle(.secondary) }
                            if insights.error != nil { Button("Retry face analysis") { do { try library.changePhoto(photo.id) { $0.insights = nil } } catch { self.error = error.localizedDescription } } }
                        } else { Text(photo.info.isVideo ? "Image analysis applies to photos" : "Analyzing on this device…") }
                    }
                    Section("Copies last seen") {
                        Label("This device · original stored locally", systemImage: "checkmark.shield")
                        ForEach(photo.copies.keys.sorted(), id: \.self) { id in if let copy = photo.copies[id] { LabeledContent(copy.name, value: photoDate(copy.lastSeen).formatted(date: .abbreviated, time: .omitted)) } }
                    }
                }
            }
            .navigationTitle("Photo details").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Save") { let value = caption.limited(1000); Task { do { try await Task.detached { try library.changePhoto(photoID) { $0.info.caption = value } }.value; dismiss() } catch { self.error = error.localizedDescription } } } }
            .onAppear { caption = library.catalog.photos[photoID]?.info.caption ?? "" }
            .errorAlert($error)
        }
    }
}

struct ActivitySheet: UIViewControllerRepresentable {
    var items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: items, applicationActivities: nil) }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

private struct VideoOriginal: View {
    @State private var player: AVPlayer
    let active: Bool
    init(url: URL, active: Bool) { _player = State(initialValue: AVPlayer(url: url)); self.active = active }
    var body: some View { VideoPlayer(player: player).onChange(of: active) { _, value in if !value { player.pause() } }.onDisappear { player.pause() } }
}

struct ZoomPhoto: UIViewRepresentable {
    var url: URL
    var faces: [FaceBox] = []
    func makeCoordinator() -> Coordinator { Coordinator() }
    func makeUIView(context: Context) -> UIScrollView {
        let view = UIScrollView(); view.minimumZoomScale = 1; view.maximumZoomScale = 5; view.delegate = context.coordinator; view.showsVerticalScrollIndicator = false; view.showsHorizontalScrollIndicator = false
        let image = context.coordinator.image; image.contentMode = .scaleAspectFit; image.autoresizingMask = [.flexibleWidth, .flexibleHeight]; view.addSubview(image)
        let doubleTap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.doubleTap(_:))); doubleTap.numberOfTapsRequired = 2; view.addGestureRecognizer(doubleTap)
        return view
    }
    func updateUIView(_ view: UIScrollView, context: Context) {
        context.coordinator.image.faces = faces
        if context.coordinator.url != url {
            context.coordinator.url = url; view.setZoomScale(1, animated: false)
            let coordinator = context.coordinator
            Task { let image = await Task.detached { loadDisplayImage(url, maximumPixels: 4096) }.value; if coordinator.url == url { coordinator.image.image = image } }
        }
        if view.zoomScale == 1 { context.coordinator.image.frame = view.bounds }
    }
    final class Coordinator: NSObject, UIScrollViewDelegate {
        final class FaceImage: UIImageView {
            var faces: [FaceBox] = [] { didSet { setNeedsLayout() } }
            private let marks = CAShapeLayer()
            override init(frame: CGRect) { super.init(frame: frame); marks.fillColor = UIColor.clear.cgColor; marks.strokeColor = UIColor.systemMint.cgColor; marks.lineWidth = 2; layer.addSublayer(marks) }
            required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }
            override func layoutSubviews() {
                super.layoutSubviews(); guard let image else { marks.path = nil; return }
                let rect = AVMakeRect(aspectRatio: image.size, insideRect: bounds); let path = CGMutablePath()
                for face in faces { path.addRect(CGRect(x: rect.minX + CGFloat(face.x) * rect.width, y: rect.minY + CGFloat(face.y) * rect.height, width: CGFloat(face.width) * rect.width, height: CGFloat(face.height) * rect.height)) }
                marks.path = path
            }
        }
        let image = FaceImage(frame: .zero); var url: URL?
        func viewForZooming(in scrollView: UIScrollView) -> UIView? { image }
        @objc func doubleTap(_ gesture: UITapGestureRecognizer) { guard let scroll = gesture.view as? UIScrollView else { return }; scroll.setZoomScale(scroll.zoomScale > 1 ? 1 : 2.5, animated: true) }
    }
}

func photoDate(_ millis: Int64) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }
private func loadDisplayImage(_ url: URL, maximumPixels: Int) -> UIImage? {
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: maximumPixels, kCGImageSourceCreateThumbnailWithTransform: true] as CFDictionary) else { return nil }
    return UIImage(cgImage: image)
}
private func awaitMain(_ action: @escaping () -> Void) { DispatchQueue.main.async(execute: action) }
extension View {
    func errorAlert(_ error: Binding<String?>) -> some View {
        alert("Something needs attention", isPresented: Binding(get: { error.wrappedValue != nil }, set: { if !$0 { error.wrappedValue = nil } })) { Button("OK") { error.wrappedValue = nil } } message: { Text(error.wrappedValue ?? "") }
    }
}
