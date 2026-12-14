import XCTest
@testable import PeerPhotosCore

final class ManagedTests: XCTestCase {
    func testOfflineConfigurationAndLocalIce() throws {
        let config = ManagedConfig(publishableKey: "", signalingUrl: "ws://192.168.1.20:48488/v1", localOnly: true)
        try config.validate(); XCTAssertTrue(try config.resolvedIce([:]).isEmpty)
        var invalid = config; invalid.signalingUrl = "ws://8.8.8.8:80/v1"; XCTAssertThrowsError(try invalid.validate())
        invalid = config; invalid.forceRelay = true; XCTAssertThrowsError(try invalid.validate())
        XCTAssertTrue(isLocalIce("candidate:1 1 udp 1 192.168.1.5 12345 typ host"))
        XCTAssertTrue(isLocalIce("candidate:1 1 udp 1 peer-test.local 12345 typ host"))
        XCTAssertFalse(isLocalIce("candidate:1 1 udp 1 8.8.8.8 12345 typ host"))
        XCTAssertFalse(isLocalIce("candidate:1 1 udp 1 192.168.1.5 12345 typ relay"))
    }
    func testOldCatalogAndStableShareLinks() throws {
        let data = Data(#"{"version":1,"device":{"id":"device-aaaaaaaa","name":"Old phone"},"albums":{"album-aaaaaaaa":{"state":{"id":"album-aaaaaaaa","title":"Old album","description":"","createdAt":1700000000000,"revision":{"counter":1,"actor":"device-aaaaaaaa"},"entries":{}},"secret":"0000000000000000000000000000000000000000000000000000000000000001","peers":{},"autoSync":false}},"photos":{}}"#.utf8)
        let catalog = try JSONDecoder().decode(Catalog.self, from: data)
        XCTAssertNil(catalog.internet)
        let album = try XCTUnwrap(catalog.albums["album-aaaaaaaa"])
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(catalog), as: UTF8.self).contains("autoSync"))
        XCTAssertEqual(try Invites.webLink(album), try Invites.webLink(album))
        XCTAssertEqual(try Invites.parse(Invites.webLink(album).absoluteString).secret, album.secret)
    }
    func testProviderIceAndManagedInvitation() throws {
        let servers = try parseIceServers(#"[{"urls":"stun:host:3478"},{"urls":["turn:host:3478"],"username":"user","credential":"pass"}]"#)
        XCTAssertEqual(servers.count, 2); XCTAssertEqual(servers[1].credential, "pass")
        XCTAssertThrowsError(try parseIceServers(#"{"urls":"turn:host:3478"}"#))
        let config = ManagedConfig(publishableKey: "pk_live_peerphotos_test", iceServers: servers)
        try config.validate(); XCTAssertThrowsError(try ManagedConfig(publishableKey: "sk_secret_private").validate())
        let album = Album(state: AlbumState(id: "album-fixture-0001", title: "Managed", description: "", createdAt: 1700000000000, revision: Revision(counter: 1, actor: "device-aaaaaaaa"), entries: [:]), secret: String(repeating: "00", count: 31) + "01", webrtc: config)
        let invitation = try Invites.parse(Invites.create(album).absoluteString)
        XCTAssertEqual(invitation.version, 2); XCTAssertEqual(invitation.webrtc, config)
        let defaults = try JSONDecoder().decode(ManagedConfig.self, from: Data(#"{"publishableKey":"pk_live_peerphotos_test"}"#.utf8))
        XCTAssertEqual(defaults.signalingUrl, "wss://rms.metered.ca/v1")
    }
    func testSignalMacMatchesKotlinJavaScriptAndPython() throws {
        let secret = String(repeating: "00", count: 31) + "01"
        let album = Album(state: AlbumState(id: "album-fixture-0001", title: "Managed", description: "", createdAt: 1700000000000, revision: Revision(counter: 1, actor: "device-aaaaaaaa"), entries: [:]), secret: secret)
        let channel = try SignalCodec.channel(album, prefix: "peerphotos-")
        XCTAssertEqual(channel, "peerphotos-b35892b4adadec33879c668cc19595d7dc4f8f84fb2407e9229400e6c4825237")
        let signal = try SignalCodec.sign(SignalEnvelope(channel: channel, from: "peer-alpha", to: "*", session: "session-aaaaaaaa", kind: "hello", sequence: 1, payload: #"{"deviceId":"device-aaaaaaaa"}"#), secret: secret)
        XCTAssertEqual(signal.mac, "72564cda74b4ecb90102fc2f121481d4dfcbf83efd98ceea4e167753863ac101")
        XCTAssertTrue(SignalCodec.verify(signal, secret: secret, channel: channel, sender: "peer-alpha", recipient: "peer-beta"))
        var modified = signal; modified.payload = "{}"
        XCTAssertFalse(SignalCodec.verify(modified, secret: secret, channel: channel, sender: "peer-alpha", recipient: "peer-beta"))
    }
    func testFragmentQueueDrainsBeforeRemoteClosure() async throws {
        let stream = PeerByteStream(); let original = Data((0..<180003).map { UInt8($0 % 251) })
        for offset in stride(from: 0, to: original.count, by: 12000) { stream.receive(Data(original.dropFirst(offset).prefix(12000))) }
        stream.end()
        let received = try await stream.read(original.count); XCTAssertEqual(received, original)
        do { _ = try await stream.read(1); XCTFail("Closed stream must reject") } catch {}
    }
}
