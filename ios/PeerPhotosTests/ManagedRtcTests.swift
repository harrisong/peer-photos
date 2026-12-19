import XCTest
@testable import PeerPhotos

final class ManagedRtcTests: XCTestCase {
    @MainActor func testAutomaticAlbumsTransferWithoutManualSync() async throws {
        guard let url = ProcessInfo.processInfo.environment["PEERPHOTOS_SIGNAL_URL"] else { throw XCTSkip("Run the managed signaling fixture") }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        let a = try Library(storageDirectory: directory.appendingPathComponent("a")); let b = try Library(storageDirectory: directory.appendingPathComponent("b"))
        defer { try? FileManager.default.removeItem(at: directory) }
        let config = ManagedConfig(publishableKey: "pk_live_peerphotos_test_fixture", iceServers: [IceServer(urls: ["turn:127.0.0.1:9"], username: "test", credential: "test")], signalingUrl: url)
        try a.setManaged(nil, config: config)
        let id = try a.createAlbum("Automatic native album")
        XCTAssertEqual(a.album(id)?.webrtc, config)
        _ = try b.join(Invites.parse(Invites.webLink(a.album(id)!).absoluteString))
        XCTAssertNil(b.snapshot.internet)
        let bytes = Data((0..<190001).map { UInt8($0 % 251) }); let hash = PeerPhotosCrypto.hash(bytes)
        try a.savePhoto(PhotoInfo(id: hash, fileName: "test.jpg", mimeType: "image/jpeg", width: 100, height: 100, size: bytes.count, takenAt: 1700000000000, caption: ""), bytes: bytes, peer: a.snapshot.device)
        try a.changeMembership(id, ids: [hash], present: true)
        let doneA = expectation(description: "Owner synchronized"); let doneB = expectation(description: "Invited device synchronized")
        var busyA = false; var busyB = false; var finishedA = false; var finishedB = false
        let first = AutomaticSync(library: a, reserve: { if busyA { return false }; busyA = true; return true }, release: { busyA = false }, progress: { if $0.contains("Up to date") && !finishedA { finishedA = true; doneA.fulfill() } })
        let second = AutomaticSync(library: b, reserve: { if busyB { return false }; busyB = true; return true }, release: { busyB = false }, progress: { if $0.contains("Up to date") && !finishedB { finishedB = true; doneB.fulfill() } })
        defer { first.stop(); second.stop() }
        first.start(); second.start()
        await fulfillment(of: [doneA, doneB], timeout: 45)
        XCTAssertEqual(try b.readPhoto(hash), bytes)
        XCTAssertEqual(try Library(storageDirectory: directory.appendingPathComponent("b")).album(id)?.webrtc, config)
    }
    @MainActor func testNativeManagedDataChannel() async throws {
        let local = LocalSignalingServer(); let url = try await local.start(host: "127.0.0.1", port: 0); defer { local.stop() }
        let config = ManagedConfig(publishableKey: "", signalingUrl: url, localOnly: true)
        let album = Album(state: AlbumState(id: "album-native-rtc", title: "Native RTC", description: "", createdAt: 1700000000000, revision: Revision(counter: 1, actor: "device-aaaaaaaa"), entries: [:]), secret: String(repeating: "00", count: 31) + "01", webrtc: config)
        let a = try ManagedWebRtc(album: album, device: Device(id: "device-aaaaaaaa", name: "Native A")) { _ in }
        let b = try ManagedWebRtc(album: album, device: Device(id: "device-bbbbbbbb", name: "Native B")) { _ in }
        defer { a.close(); b.close() }
        async let readyA = a.connect(); async let readyB = b.connect()
        let roles = try await (readyA, readyB); XCTAssertNotEqual(roles.0, roles.1)
        // Multi-fragment records exercise buffering, ordering, backpressure and
        // the iOS SDK's binary callbacks in both directions.
        let first = Data((0..<190001).map { UInt8($0 % 251) })
        let second = Data((0..<160033).map { UInt8($0 % 197) })
        async let writeA: Void = a.write(first); async let writeB: Void = b.write(second)
        async let receivedA = a.read(second.count); async let receivedB = b.read(first.count)
        let received = try await (receivedA, receivedB)
        _ = try await (writeA, writeB)
        XCTAssertEqual(received.0, second); XCTAssertEqual(received.1, first)
        async let finishA: Void = a.finish(); async let finishB: Void = b.finish()
        _ = await (finishA, finishB)
        XCTAssertEqual(a.path, "Direct WebRTC")
    }
    func testVideoImportAndLocalAlbumDeletion() throws {
        let fixture = try XCTUnwrap(Bundle(for: ManagedRtcTests.self).url(forResource: "clip.mp4", withExtension: "base64"))
        let bytes = try XCTUnwrap(Data(base64Encoded: String(contentsOf: fixture).trimmingCharacters(in: .whitespacesAndNewlines)))
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: directory) }
        let library = try Library(storageDirectory: directory); let id = try library.createAlbum("Video album")
        let tripDate = Date(timeIntervalSince1970: 1_600_000_000)
        try library.importPhoto(bytes: bytes, fileName: "Clip.mp4", albumID: id, deviceAssetID: "fixture-video", galleryDate: tripDate)
        let hash = PeerPhotosCrypto.hash(bytes)
        XCTAssertEqual(library.snapshot.photos[hash]?.info.takenAt, 1_600_000_000_000)
        XCTAssertEqual(library.snapshot.photos[hash]?.deviceAssetID, "fixture-video")
        XCTAssertEqual(library.snapshot.photos[hash]?.info.mimeType, "video/mp4")
        XCTAssertEqual(library.snapshot.photos[hash]?.info.width, 32)
        try library.deleteAlbum(id)
        XCTAssertNil(library.album(id)); XCTAssertEqual(try library.readPhoto(hash), bytes)
    }
}
