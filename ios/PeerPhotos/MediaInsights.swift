import Foundation
import ImageIO
import Vision

final class InsightIndexer {
    private let library: Library
    private var task: Task<Void, Never>?
    init(library: Library) { self.library = library }
    func start() {
        guard task == nil else { return }
        task = Task.detached(priority: .utility) { [library] in
            var failed = Set<String>()
            while !Task.isCancelled {
                if let photo = library.snapshot.photos.values.first(where: { $0.insights == nil && !$0.info.isVideo && !failed.contains($0.id) }) {
                    let result = analyzeImage(library.original(photo.id))
                    if Task.isCancelled { return }
                    do { try library.changePhoto(photo.id) { if $0.insights == nil { $0.insights = result } } } catch { failed.insert(photo.id) }
                } else { try? await Task.sleep(nanoseconds: 1_000_000_000) }
            }
        }
    }
    func stop() { task?.cancel(); task = nil }
}

func analyzeImage(_ url: URL) -> MediaInsights {
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return MediaInsights(error: "Face detection is unavailable for this image format") }
    let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] ?? [:]
    var location: GeoPoint?
    if let gps = properties[kCGImagePropertyGPSDictionary] as? [CFString: Any],
       let latitude = gps[kCGImagePropertyGPSLatitude] as? Double, let longitude = gps[kCGImagePropertyGPSLongitude] as? Double,
       let latRef = gps[kCGImagePropertyGPSLatitudeRef] as? String, let lonRef = gps[kCGImagePropertyGPSLongitudeRef] as? String,
       ["N", "S"].contains(latRef.uppercased()), ["E", "W"].contains(lonRef.uppercased()) {
        let altitude = (gps[kCGImagePropertyGPSAltitude] as? Double).map { (gps[kCGImagePropertyGPSAltitudeRef] as? Int) == 1 ? -$0 : $0 }
        let point = GeoPoint(latitude: abs(latitude) * (latRef.uppercased() == "S" ? -1 : 1), longitude: abs(longitude) * (lonRef.uppercased() == "W" ? -1 : 1), altitude: altitude)
        if point.valid { location = point }
    }
    guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 1200, kCGImageSourceCreateThumbnailWithTransform: true] as CFDictionary) else { return MediaInsights(location: location, error: "Face detection could not decode this image") }
    do {
        let request = VNDetectFaceRectanglesRequest()
        try VNImageRequestHandler(cgImage: image, orientation: .up).perform([request])
        let faces = (request.results ?? []).prefix(32).map { observation in
            let box = observation.boundingBox
            return FaceBox(x: Double(box.minX), y: Double(1 - box.maxY), width: Double(box.width), height: Double(box.height))
        }.filter(\.valid)
        return MediaInsights(location: location, faces: faces)
    } catch { return MediaInsights(location: location, error: "Face detection could not analyze this image") }
}
