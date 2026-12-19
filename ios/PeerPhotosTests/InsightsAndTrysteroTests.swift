import XCTest
@testable import PeerPhotos

final class InsightsAndTrysteroTests: XCTestCase {
    func testImportUsesGalleryDayForAnAlreadySavedPhoto() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "face-gps", withExtension: "jpg"))
        let bytes = try Data(contentsOf: url), hash = PeerPhotosCrypto.hash(bytes)
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: folder) }
        let library = try Library(storageDirectory: folder), album = try library.createAlbum("Trip")
        try library.importPhoto(bytes: bytes, fileName: "trip.jpg", albumID: nil)
        try library.changePhoto(hash) { $0.info.takenAt = $0.importedAt; $0.favorite = true }
        try library.importPhoto(bytes: bytes, fileName: "trip.jpg", albumID: album, deviceAssetID: "trip-asset", galleryDate: Date(timeIntervalSince1970: 1_600_000_000))
        let saved = try XCTUnwrap(library.snapshot.photos[hash])
        XCTAssertEqual(saved.info.takenAt, 1_600_000_000_000)
        XCTAssertTrue(saved.favorite)
        XCTAssertTrue(library.album(album)?.state.activeIDs.contains(hash) == true)
    }
    func testOriginalGpsAndOrientedFaceDetection() throws {
        for name in ["face-gps", "face-gps-rotated", "zero-gps"] {
            let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "jpg"))
            let result = analyzeImage(url); XCTAssertNil(result.error)
            let location = try XCTUnwrap(result.location)
            if name == "zero-gps" { XCTAssertEqual(location.latitude, 0); XCTAssertEqual(location.longitude, 0); XCTAssertTrue(result.faces.isEmpty) }
            else { XCTAssertEqual(location.latitude, 37.7749, accuracy: 0.000001); XCTAssertEqual(location.longitude, -122.4194, accuracy: 0.000001); XCTAssertFalse(result.faces.isEmpty); XCTAssertTrue(result.faces.allSatisfy(\.valid)) }
        }
    }
    func testSemanticTagsUseTheBundledCityIndex() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "face-gps", withExtension: "jpg"))
        let tags = try classifyOriginal(url, location: analyzeImage(url).location)
        XCTAssertTrue(tags.nearbyCity?.hasPrefix("San Francisco,") == true)
        XCTAssertNil(try classifyOriginal(url, location: nil).nearbyCity)
    }
    @MainActor func testBundledTrysteroNetworkingRunsTheNativePeerProtocol() async throws {
        guard let endpoint = ProcessInfo.processInfo.environment["PEERPHOTOS_TRYSTERO_URL"] else { throw XCTSkip("Run the Trystero signaling fixture") }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        let a = try Library(storageDirectory: directory.appendingPathComponent("a")); let b = try Library(storageDirectory: directory.appendingPathComponent("b"))
        defer { try? FileManager.default.removeItem(at: directory) }
        let id = try a.createAlbum("Trystero native test")
        try a.setTrystero(id, config: TrysteroConfig(strategy: "ws-relay", relayUrls: [endpoint], iceServers: [], localOnly: true))
        _ = try b.join(Invites.parse(Invites.create(a.album(id)!).absoluteString))
        let bytes = Data((0..<190001).map { UInt8($0 % 251) }); let hash = PeerPhotosCrypto.hash(bytes)
        try a.savePhoto(PhotoInfo(id: hash, fileName: "original.jpg", mimeType: "image/jpeg", width: 100, height: 100, size: bytes.count, takenAt: 1700000000000, caption: ""), bytes: bytes, peer: a.snapshot.device)
        try a.changeMembership(id, ids: [hash], present: true)
        let runtimeA = TrysteroRuntime(); let runtimeB = TrysteroRuntime()
        let first = try TrysteroTransport(runtime: runtimeA, album: a.album(id)!, device: a.snapshot.device, reserve: { true }, progress: { print("Trystero A: \($0)") })
        let second = try TrysteroTransport(runtime: runtimeB, album: b.album(id)!, device: b.snapshot.device, reserve: { true }, progress: { print("Trystero B: \($0)") })
        defer { first.close(); second.close(); runtimeA.close(); runtimeB.close() }
        async let readyA = first.connect(); async let readyB = second.connect(); let roles = try await (readyA, readyB)
        XCTAssertNotEqual(roles.0, roles.1)
        async let syncA: Void = transfer(first, a, id, roles.0); async let syncB: Void = transfer(second, b, id, roles.1)
        _ = try await (syncA, syncB)
        async let finishA: Void = first.finish(); async let finishB: Void = second.finish(); _ = try await (finishA, finishB)
        XCTAssertEqual(try b.readPhoto(hash), bytes); XCTAssertFalse(a.snapshot.photos[hash]!.copies.isEmpty)
    }
    private func transfer(_ transport: any SyncTransport, _ library: Library, _ id: String, _ caller: Bool) async throws {
        let session = PeerSession(transport: transport, library: library, progress: { _ in })
        if caller { try await session.connect(albumID: id) } else { try await session.accept(expectedAlbumID: id) }
    }
}
