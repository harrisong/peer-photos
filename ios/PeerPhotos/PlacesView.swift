import SwiftUI
import MapKit

struct PlacesView: View {
    @EnvironmentObject var library: Library
    var photoIDs: [String]? = nil
    @State private var viewing: PhotoSelection?
    private var photos: [Photo] { library.catalog.photos.values.filter { $0.trashedAt == nil && $0.insights?.location?.valid == true && (photoIDs == nil || photoIDs!.contains($0.id)) }.sorted { $0.info.takenAt > $1.info.takenAt } }
    var body: some View {
        Group {
            if photos.isEmpty { ContentUnavailableView("No GPS-tagged photos yet", systemImage: "map", description: Text("Photos with embedded latitude and longitude appear here after local indexing. Some gallery apps remove GPS tags when sharing files.")) }
            else {
                VStack(spacing: 0) {
                    Map {
                        ForEach(photos) { photo in
                            if let point = photo.insights?.location {
                                Annotation(photo.info.fileName, coordinate: CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)) {
                                    Button { viewing = PhotoSelection(id: photo.id, ids: photos.map(\.id)) } label: { Image(systemName: "mappin.circle.fill").font(.largeTitle).foregroundStyle(.teal, .white) }.accessibilityLabel("Open \(photo.info.fileName)")
                                }
                            }
                        }
                    }.mapStyle(.standard).frame(minHeight: 280, maxHeight: .infinity)
                    Text("\(photos.count) GPS-tagged photos · map tiles load when online").font(.caption).foregroundStyle(.secondary).padding(8)
                    List(photos) { photo in
                        Button { viewing = PhotoSelection(id: photo.id, ids: photos.map(\.id)) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(photo.info.fileName).foregroundStyle(.primary)
                                if let point = photo.insights?.location { Text(String(format: "%.6f, %.6f", point.latitude, point.longitude) + (point.altitude.map { String(format: " · %.0f m", $0) } ?? "")).font(.caption).foregroundStyle(.secondary) }
                            }
                        }
                    }.listStyle(.plain).frame(maxHeight: 210)
                }
            }
        }
        .navigationTitle("Places")
        .fullScreenCover(item: $viewing) { PhotoViewer(selection: $0, albumID: nil) }
    }
}
