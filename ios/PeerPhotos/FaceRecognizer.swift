import Foundation
import ImageIO
import UIKit

@MainActor final class FaceRecognizer {
    private let runtime = TrysteroRuntime()
    private var replies: [String: CheckedContinuation<String, Error>] = [:]
    private var deadlines: [String: Task<Void, Never>] = [:]
    func start() { runtime.resume() }
    func stop() { runtime.close(); for id in Array(replies.keys) { finish(id, result: .failure(PeerPhotosError("Face indexing paused"))) } }
    func describe(_ crop: Data) async throws -> String {
        try check(crop.count <= 65536); let id = newID()
        return try await withCheckedThrowingContinuation { continuation in
            replies[id] = continuation
            runtime.attach(id) { [weak self] value in
                if value["type"] as? String == "face-embedding" {
                    if value["model"] as? String == faceEmbeddingModel, let encoded = value["embedding"] as? String, People.embedding(encoded) != nil { self?.finish(id, result: .success(encoded)) }
                    else { self?.finish(id, result: .failure(PeerPhotosError("Invalid face matching result"))) }
                } else if value["type"] as? String == "error" { self?.finish(id, result: .failure(PeerPhotosError("Face matching unavailable. Retry when the app model is ready."))) }
            }
            deadlines[id] = Task { [weak self] in do { try await Task.sleep(nanoseconds: 90_000_000_000); self?.finish(id, result: .failure(PeerPhotosError("Face matching timed out"))) } catch {} }
            runtime.command(["type": "embed-face", "id": id, "data": crop.base64EncodedString()])
        }
    }
    private func finish(_ id: String, result: Result<String, Error>) { deadlines.removeValue(forKey: id)?.cancel(); runtime.detach(id); replies.removeValue(forKey: id)?.resume(with: result) }
}

func faceCrop(_ url: URL, box: FaceBox) -> Data? {
    guard box.valid, let source = CGImageSourceCreateWithURL(url as CFURL, nil),
          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 2000, kCGImageSourceCreateThumbnailWithTransform: true] as CFDictionary) else { return nil }
    let width = Double(image.width); let height = Double(image.height)
    let x = max(0, (box.x - box.width * 0.1) * width); let y = max(0, (box.y - box.height * 0.1) * height)
    let right = min(width, (box.x + box.width * 1.1) * width); let bottom = min(height, (box.y + box.height * 1.1) * height)
    guard right - x >= 24, bottom - y >= 24, let cropped = image.cropping(to: CGRect(x: x, y: y, width: right - x, height: bottom - y)) else { return nil }
    let ratio = min(1, 192.0 / max(Double(cropped.width), Double(cropped.height)))
    let scaledWidth = max(24, Int(Double(cropped.width) * ratio)); let scaledHeight = max(24, Int(Double(cropped.height) * ratio))
    guard let context = CGContext(data: nil, width: scaledWidth, height: scaledHeight, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
    context.draw(cropped, in: CGRect(x: 0, y: 0, width: scaledWidth, height: scaledHeight))
    guard let scaled = context.makeImage(), let data = UIImage(cgImage: scaled).jpegData(compressionQuality: 0.9), data.count <= 65536 else { return nil }
    return data
}
