import SwiftUI
import MapKit

struct PlacesView: View {
    @EnvironmentObject var library: Library
    var photoIDs: [String]? = nil
    @State private var viewing: PhotoSelection?
    @State private var creating = false
    @State private var createdAlbumID: String?
    @State private var title = ""
    @State private var error: String?
    var canCreateAlbum = false
    private var photos: [Photo] {
        let candidates = photoIDs?.compactMap { library.catalog.photos[$0] } ?? Array(library.catalog.photos.values)
        return candidates.filter { $0.trashedAt == nil && (photoIDs != nil || !$0.archived) && $0.insights?.location?.valid == true }
            .sorted { $0.info.takenAt == $1.info.takenAt ? $0.id < $1.id : $0.info.takenAt > $1.info.takenAt }
    }
    private struct Place: Identifiable {
        let anchor: CLLocation
        var photos: [Photo]
        var id: String { photos[0].id }
    }
    private var places: [Place] {
        var groups: [Place] = []
        for photo in photos {
            guard let point = photo.insights?.location else { continue }
            let location = CLLocation(latitude: point.latitude, longitude: point.longitude)
            if let i = groups.firstIndex(where: { $0.anchor.distance(from: location) <= 5000 }) { groups[i].photos.append(photo) }
            else { groups.append(Place(anchor: location, photos: [photo])) }
        }
        return groups
    }
    var body: some View {
        Group {
            if photos.isEmpty { ContentUnavailableView("No photos with a location yet", systemImage: "map") }
            else if photoIDs == nil {
                List(places) { place in
                    NavigationLink { PlacesView(photoIDs: place.photos.map(\.id), canCreateAlbum: true) } label: {
                        HStack {
                            PhotoTile(photo: place.photos[0]).frame(width: 64, height: 64)
                            VStack(alignment: .leading) {
                                Text(String(format: "%.3f, %.3f", place.anchor.coordinate.latitude, place.anchor.coordinate.longitude))
                                Text("\(photoDate(place.photos[0].info.takenAt).formatted(date: .abbreviated, time: .omitted)) · \(place.photos.count) photos").font(.custom("Manrope-Regular", size: 12, relativeTo: .caption))
                            }
                        }
                    }
                }
            }
            else {
                VStack(spacing: 0) {
                    Map {
                        ForEach(photos) { photo in
                            if let point = photo.insights?.location {
                                Annotation(photo.info.fileName, coordinate: CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)) {
                                    Button { viewing = PhotoSelection(id: photo.id, ids: photos.map(\.id)) } label: { Image(systemName: "mappin.circle.fill").font(.custom("Manrope-Regular", size: 34, relativeTo: .largeTitle)).foregroundStyle(.teal, .white) }.accessibilityLabel("Open \(photo.info.fileName)")
                                }
                            }
                        }
                    }.mapStyle(.standard).frame(minHeight: 280, maxHeight: .infinity)
                    List(photos) { photo in
                        Button { viewing = PhotoSelection(id: photo.id, ids: photos.map(\.id)) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(photo.info.fileName).foregroundStyle(.primary)
                                if let point = photo.insights?.location { Text(String(format: "%.6f, %.6f", point.latitude, point.longitude) + (point.altitude.map { String(format: " · %.0f m", $0) } ?? "")).font(.custom("Manrope-Regular", size: 12, relativeTo: .caption)).foregroundStyle(.secondary) }
                            }
                        }
                    }.listStyle(.plain).frame(maxHeight: 210)
                }
            }
        }
        .navigationTitle("Places")
        .toolbar { if canCreateAlbum { Button("Create album") { title = ""; creating = true } } }
        .alert("New shared album", isPresented: $creating) {
            TextField("Album name", text: $title)
            Button("Create") {
                let name = title, ids = Set(photos.map(\.id)), repository = library
                Task {
                    do { createdAlbumID = try await Task.detached { try repository.createAlbum(name, ids: ids) }.value }
                    catch { self.error = error.localizedDescription }
                }
            }.disabled(title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("Cancel", role: .cancel) {}
        }
        .errorAlert($error)
        .navigationDestination(item: $createdAlbumID) { GalleryView(albumID: $0) }
        .fullScreenCover(item: $viewing) { PhotoViewer(selection: $0, albumID: nil) }
    }
}
