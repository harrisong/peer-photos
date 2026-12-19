import Foundation
import ImageIO
import Vision

@MainActor final class InsightIndexer {
    private let library: Library
    private var task: Task<Void, Never>?
    private let recognizer = FaceRecognizer()
    init(library: Library) { self.library = library }
    func start() {
        guard task == nil else { return }
        recognizer.start()
        task = Task { [library, recognizer] in
            var failed = Set<String>()
            while !Task.isCancelled {
                if let photo = library.snapshot.photos.values.first(where: { !$0.info.isVideo && $0.trashedAt == nil && !failed.contains($0.id) && ($0.insights == nil || $0.semanticTags == nil || ($0.insights?.faces.isEmpty == false && ($0.faceIndex == nil || ($0.faceIndex?.model == faceEmbeddingModel && $0.faceIndex?.status == "pending")))) }) {
                    do {
                        if photo.insights == nil {
                            let result = await Task.detached(priority: .utility) { analyzeImage(library.original(photo.id)) }.value
                            try Task.checkCancellation(); try await Task.detached { try library.changePhoto(photo.id) { if $0.insights == nil { $0.insights = result } } }.value
                        }
                        if library.snapshot.photos[photo.id]?.insights?.faces.isEmpty == false { try await Task.detached { try library.prepareFaces(photo.id) }.value }
                        if let index = library.snapshot.photos[photo.id]?.faceIndex, index.model == faceEmbeddingModel, index.status == "pending" {
                            var descriptors: [String: String] = [:]; var failure: String?
                            for face in index.faces where face.embedding == nil {
                                try Task.checkCancellation()
                                if let crop = await Task.detached(priority: .utility, operation: { faceCrop(library.original(photo.id), box: face.box) }).value {
                                    do { descriptors[face.id] = try await recognizer.describe(crop) }
                                    catch { try Task.checkCancellation(); failure = error.localizedDescription; break }
                                }
                            }
                            try Task.checkCancellation()
                            let result = descriptors; let error = failure
                            try await Task.detached { try library.applyFaceEmbeddings(photo.id, generation: index.generation, descriptors: result, error: error) }.value
                        }
                        if let current = library.snapshot.photos[photo.id], current.semanticTags == nil, current.trashedAt == nil {
                            let tags = try await Task.detached(priority: .utility) { try classifyOriginal(library.original(photo.id), location: current.insights?.location) }.value
                            try Task.checkCancellation()
                            try await Task.detached { try library.changePhoto(photo.id) { if $0.trashedAt == nil && $0.semanticTags == nil { $0.semanticTags = tags } } }.value
                        }
                    } catch { if Task.isCancelled { return }; failed.insert(photo.id) }
                } else { try? await Task.sleep(nanoseconds: 1_000_000_000) }
            }
        }
    }
    func stop() { task?.cancel(); task = nil; recognizer.stop() }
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
