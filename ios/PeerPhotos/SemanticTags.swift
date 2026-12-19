import Foundation
import CoreLocation
import ImageIO
import Vision

private struct NearbyCity {
    let lat: Double, lon: Double
    let name: String, country: String
    static let bands: [Int: [NearbyCity]] = {
        guard let file = Bundle.main.url(forResource: "cities", withExtension: "tsv"), let text = try? String(contentsOf: file, encoding: .utf8) else { return [:] }
        var result: [Int: [NearbyCity]] = [:]
        for line in text.split(separator: "\n") {
            let parts = line.split(separator: "\t")
            guard parts.count == 4, let lat = Double(parts[0]), let lon = Double(parts[1]) else { continue }
            result[Int(floor(lat)), default: []].append(NearbyCity(lat: lat, lon: lon, name: String(parts[2]), country: String(parts[3])))
        }
        return result
    }()
    static func name(near point: GeoPoint) -> String? {
        let location = CLLocation(latitude: point.latitude, longitude: point.longitude), band = Int(floor(point.latitude))
        var match: NearbyCity?, nearest: Double = 25000
        for key in (band - 1)...(band + 1) {
            for city in bands[key] ?? [] {
                let distance = location.distance(from: CLLocation(latitude: city.lat, longitude: city.lon))
                if distance < nearest { nearest = distance; match = city }
            }
        }
        return match.map { "\($0.name), \(Locale.current.localizedString(forRegionCode: $0.country) ?? $0.country)" }
    }
}

func classifyOriginal(_ url: URL, location: GeoPoint?) throws -> SemanticTags {
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 768, kCGImageSourceCreateThumbnailWithTransform: true] as CFDictionary) else { throw PeerPhotosError("Could not read image for tagging") }
    let request = VNClassifyImageRequest()
    #if targetEnvironment(simulator)
    request.usesCPUOnly = true
    #endif
    try VNImageRequestHandler(cgImage: image, orientation: .up).perform([request])
    let labels = (request.results ?? []).filter { $0.confidence >= 0.5 }.prefix(12).map { $0.identifier.replacingOccurrences(of: "_", with: " ") }
    return SemanticTags(objects: labels, nearbyCity: location.flatMap { NearbyCity.name(near: $0) })
}
