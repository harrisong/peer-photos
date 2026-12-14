import XCTest
@testable import PeerPhotos

final class ManagedRtcTests: XCTestCase {
    @MainActor func testNativeManagedDataChannel() async throws {
        guard let url = ProcessInfo.processInfo.environment["PEERPHOTOS_SIGNAL_URL"] else {
            throw XCTSkip("Run node ios/run-tests.mjs with SIMULATOR_ID to test the managed WSS/RTC adapter")
        }
        let config = ManagedConfig(publishableKey: "pk_live_peerphotos_test_fixture", iceServers: [IceServer(urls: ["turn:127.0.0.1:9"], username: "test", credential: "test")], signalingUrl: url)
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
}
