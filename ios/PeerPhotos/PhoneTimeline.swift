import SwiftUI
import Photos
import AVKit
import UniformTypeIdentifiers

@MainActor private final class PhoneAssets: NSObject, ObservableObject, PHPhotoLibraryChangeObserver {
    @Published var assets: [PHAsset] = []
    @Published var filenames: [String: String] = [:]
    @Published var access = PHPhotoLibrary.authorizationStatus(for: .readWrite)
    @Published var revision = 0
    @Published var more = false
    @Published var loading = true
    private var observing = false

    func refresh(limit: Int, includeFilenames: Bool) async {
        var status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        if status == .notDetermined { status = await PHPhotoLibrary.requestAuthorization(for: .readWrite) }
        guard !Task.isCancelled else { return }
        access = status
        guard status == .authorized || status == .limited else { assets = []; filenames = [:]; more = false; loading = false; return }
        if !observing { PHPhotoLibrary.shared().register(self); observing = true }
        loading = true
        let page = await Task.detached(priority: .userInitiated) {
            let options = PHFetchOptions()
            options.predicate = NSPredicate(format: "mediaType == %d OR mediaType == %d", PHAssetMediaType.image.rawValue, PHAssetMediaType.video.rawValue)
            options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
            options.fetchLimit = limit + 1
            let result = PHAsset.fetchAssets(with: options)
            let assets = result.objects(at: IndexSet(integersIn: 0..<min(result.count, limit)))
            var names: [String: String] = [:]
            if includeFilenames { for asset in assets { names[asset.localIdentifier] = PHAssetResource.assetResources(for: asset).first?.originalFilename } }
            return (assets, result.count > limit, names)
        }.value
        guard !Task.isCancelled else { return }
        assets = page.0; more = page.1; filenames = page.2; loading = false
    }
    nonisolated func photoLibraryDidChange(_ change: PHChange) { Task { @MainActor in self.revision += 1 } }
    deinit { if observing { PHPhotoLibrary.shared().unregisterChangeObserver(self) } }
}

private enum TimelineItem: Identifiable {
    case device(PHAsset), saved(Photo)
    var id: String { switch self { case .device(let a): return a.localIdentifier; case .saved(let p): return p.id } }
    var date: Date { switch self { case .device(let a): return a.creationDate ?? .distantPast; case .saved(let p): return photoDate(p.info.takenAt) } }
}

struct PhoneTimeline<SavedTile: View>: View {
    @EnvironmentObject private var library: Library
    @Environment(\.scenePhase) private var phase
    @Environment(\.openURL) private var openURL
    @StateObject private var phone = PhoneAssets()
    @State private var limit = 200
    @State private var viewing: PhotoSelection?
    let saved: [Photo]
    let query: String
    let savedTile: (Photo) -> SavedTile

    private var items: [TimelineItem] {
        let linked = Set(library.catalog.photos.values.compactMap(\.deviceAssetID))
        let terms = photoSearchTerms(query)
        let devices = phone.assets.filter { asset in
            guard !linked.contains(asset.localIdentifier) else { return false }
            if terms.isEmpty { return true }
            let text = photoSearchText([phone.filenames[asset.localIdentifier] ?? "", asset.creationDate?.formatted(date: .long, time: .omitted) ?? "",
                asset.creationDate.map(photoSearchDay) ?? "", asset.mediaType == .video ? "video" : "photo image"].joined(separator: " "))
            return terms.allSatisfy { text.contains($0) }
        }
        return (devices.map(TimelineItem.device) + saved.map(TimelineItem.saved)).sorted { $0.date == $1.date ? $0.id < $1.id : $0.date > $1.date }
    }
    var body: some View {
        let timeline = items
        let groups = Dictionary(grouping: timeline) { Calendar.current.startOfDay(for: $0.date) }
        VStack {
            if phone.access == .denied || phone.access == .limited {
                Button(phone.access == .limited ? "Manage photo access" : "Allow access to phone photos") { openURL(URL(string: UIApplication.openSettingsURLString)!) }
            }
            if timeline.isEmpty && phone.loading { ProgressView() }
            else if timeline.isEmpty && !phone.more { ContentUnavailableView(query.isEmpty ? "No photos yet" : "No matching photos", systemImage: "photo") }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 105), spacing: 2)], spacing: 2) {
                ForEach(groups.keys.sorted(by: >), id: \.self) { date in
                    Section {
                        ForEach(groups[date] ?? []) { item in
                            switch item {
                            case .saved(let photo): savedTile(photo)
                            case .device(let asset):
                                Button { viewing = PhotoSelection(id: asset.localIdentifier, ids: timeline.compactMap { if case .device(let a) = $0 { return a.localIdentifier }; return nil }) } label: {
                                    AssetImage(asset: asset, thumbnail: true).aspectRatio(1, contentMode: .fit)
                                }.buttonStyle(.plain)
                            }
                        }
                    } header: { Text(date.formatted(.dateTime.weekday(.wide).month().day().year())).font(.custom("Manrope-SemiBold", size: 15, relativeTo: .subheadline)).frame(maxWidth: .infinity, alignment: .leading).padding() }
                }
            }
            if phone.more { Button("Show more photos") { limit += 200 }.disabled(phone.loading) }
        }
        .task(id: phone.access) {
            guard phone.access == .authorized || phone.access == .limited else { return }
            let repository = library
            await Task.detached(priority: .utility) { try? repository.repairGalleryDates() }.value
        }
        .task(id: "\(phase)-\(limit)-\(phone.revision)-\(query.isEmpty)") { if phase == .active { await phone.refresh(limit: limit, includeFilenames: !query.isEmpty) } }
        .fullScreenCover(item: $viewing) { selection in
            let available = Dictionary(uniqueKeysWithValues: phone.assets.map { ($0.localIdentifier, $0) })
            AssetViewer(assets: selection.ids.compactMap { available[$0] }, initial: selection.id)
        }
    }
}

private struct AssetImage: View {
    let asset: PHAsset
    let thumbnail: Bool
    @State private var image: UIImage?
    @State private var failed = false
    @State private var request = PHInvalidImageRequestID
    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color(.secondarySystemFill)
                if let image {
                    if thumbnail { Image(uiImage: image).resizable().scaledToFill().frame(width: geo.size.width, height: geo.size.height).clipped() }
                    else { ZoomPhoto(image: image) }
                }
                else if failed { Image(systemName: "photo") }
                if thumbnail && asset.mediaType == .video { Image(systemName: "play.circle.fill").foregroundStyle(.white).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading).padding(6) }
            }
            .accessibilityLabel(asset.mediaType == .video ? "Video" : "Photo")
            .onAppear {
                let options = PHImageRequestOptions(); options.isNetworkAccessAllowed = true; options.resizeMode = .fast
                let scale = UIScreen.main.scale
                request = PHImageManager.default().requestImage(for: asset, targetSize: CGSize(width: max(1, geo.size.width * scale), height: max(1, geo.size.height * scale)), contentMode: thumbnail ? .aspectFill : .aspectFit, options: options) { result, info in
                    guard info?[PHImageCancelledKey] as? Bool != true else { return }
                    DispatchQueue.main.async { if let result { image = result }; failed = info?[PHImageErrorKey] != nil }
                }
            }
            .onDisappear { PHImageManager.default().cancelImageRequest(request) }
        }
    }
}

private struct AssetVideo: View {
    let asset: PHAsset
    @State private var player: AVPlayer?
    @State private var request = PHInvalidImageRequestID
    var body: some View {
        VideoPlayer(player: player).onAppear {
            let options = PHVideoRequestOptions(); options.isNetworkAccessAllowed = true
            request = PHImageManager.default().requestPlayerItem(forVideo: asset, options: options) { item, _ in
                if let item { DispatchQueue.main.async { player = AVPlayer(playerItem: item) } }
            }
        }.onDisappear { player?.pause(); PHImageManager.default().cancelImageRequest(request); player = nil }
    }
}

private struct AssetViewer: View {
    @EnvironmentObject private var library: Library
    @Environment(\.dismiss) private var dismiss
    let assets: [PHAsset]
    @State private var selected: String
    @State private var saving = false
    @State private var error: String?
    init(assets: [PHAsset], initial: String) { self.assets = assets; _selected = State(initialValue: initial) }
    var body: some View {
        NavigationStack {
            TabView(selection: $selected) {
                ForEach(assets, id: \.localIdentifier) { asset in
                    Group {
                        if asset.mediaType == .video && selected == asset.localIdentifier { AssetVideo(asset: asset) }
                        else { AssetImage(asset: asset, thumbnail: false) }
                    }.tag(asset.localIdentifier)
                }
            }.tabViewStyle(.page(indexDisplayMode: .never)).background(.black)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    if saving { ProgressView() } else { Menu("Add to album") {
                        if library.catalog.albums.isEmpty { Text("Create an album in Albums first") }
                        ForEach(library.catalog.albums.values.sorted { $0.state.title < $1.state.title }) { album in
                            Button(album.state.title) { if let asset = assets.first(where: { $0.localIdentifier == selected }) { add(asset, album.id) } }
                        }
                    } }
                }
            }
            .onChange(of: assets.map(\.localIdentifier)) { _, ids in if !ids.contains(selected) { dismiss() } }
            .errorAlert($error)
        }
    }
    private func add(_ asset: PHAsset, _ albumID: String) {
        saving = true
        let repository = library
        Task {
            defer { saving = false }
            do {
                try await Task.detached {
                    let type: PHAssetResourceType = asset.mediaType == .video ? .video : .photo
                    guard let resource = PHAssetResource.assetResources(for: asset).first(where: { $0.type == type }) else { throw PeerPhotosError("Original unavailable") }
                    let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                    defer { try? FileManager.default.removeItem(at: url) }
                    let options = PHAssetResourceRequestOptions(); options.isNetworkAccessAllowed = true
                    try await PHAssetResourceManager.default().writeData(for: resource, toFile: url, options: options)
                    let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                    try check(size <= maxPhotoBytes, "This file exceeds 50 MB")
                    try repository.importPhoto(bytes: Data(contentsOf: url), fileName: resource.originalFilename, albumID: albumID, mimeTypeHint: UTType(resource.uniformTypeIdentifier)?.preferredMIMEType, deviceAssetID: asset.localIdentifier, galleryDate: asset.creationDate)
                }.value
                dismiss()
            } catch { self.error = error.localizedDescription }
        }
    }
}
