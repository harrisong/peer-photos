import SwiftUI
import MapKit

func nearestPlaceKey(_ anchor: CLLocation, names: [String: String]) -> String {
    var nearest: CLLocationDistance = 5000
    var key = String(format: "%.6f,%.6f", locale: Locale(identifier: "en_US_POSIX"), anchor.coordinate.latitude, anchor.coordinate.longitude)
    for candidate in names.keys.sorted() {
        let parts = candidate.split(separator: ",")
        guard parts.count == 2, let lat = Double(parts[0]), let lon = Double(parts[1]) else { continue }
        let distance = anchor.distance(from: CLLocation(latitude: lat, longitude: lon))
        if distance <= nearest { nearest = distance; key = candidate }
    }
    return key
}

struct PlacesView: View {
    @EnvironmentObject var library: Library
    var photoIDs: [String]? = nil
    @State private var viewing: PhotoSelection?
    @State private var naming = false
    @State private var name = ""
    @State private var editingKey = ""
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
    private func placeKey(_ anchor: CLLocation) -> String { nearestPlaceKey(anchor, names: library.catalog.placeNames ?? [:]) }
    private var selectedKey: String? {
        photos.first?.insights?.location.map { placeKey(CLLocation(latitude: $0.latitude, longitude: $0.longitude)) }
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
                                Text(library.catalog.placeNames?[placeKey(place.anchor)] ?? place.photos.first?.semanticTags?.nearbyCity ?? String(format: "%.3f, %.3f", place.anchor.coordinate.latitude, place.anchor.coordinate.longitude))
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
                                Annotation(library.catalog.placeNames?[placeKey(CLLocation(latitude: point.latitude, longitude: point.longitude))] ?? photo.semanticTags?.nearbyCity ?? photo.info.fileName, coordinate: CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)) {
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
        .navigationTitle(photoIDs == nil ? "Places" : selectedKey.flatMap { library.catalog.placeNames?[$0] } ?? photos.first?.semanticTags?.nearbyCity ?? "Places")
        .toolbar {
            if photoIDs != nil, let key = selectedKey {
                Button(library.catalog.placeNames?[key] == nil ? "Name place" : "Rename place") {
                    editingKey = key; name = library.catalog.placeNames?[key] ?? ""; naming = true
                }
            }
            if canCreateAlbum { Button("Create album") { title = ""; creating = true } }
        }
        .alert("Name place", isPresented: $naming) {
            TextField("Place name", text: $name)
            Button("Save name") {
                let value = name.trimmingCharacters(in: .whitespacesAndNewlines).limited(120)
                do { try library.edit { state in
                    if state.placeNames == nil { state.placeNames = [:] }
                    state.placeNames?[editingKey] = value.isEmpty ? nil : value
                } } catch { self.error = error.localizedDescription }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("\(editingKey.replacingOccurrences(of: ",", with: ", ")) · Leave blank to remove the local name.") }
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
