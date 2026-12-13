import XCTest
@testable import PeerPhotosCore

final class PeerPhotosCoreTests: XCTestCase {
    private let secret = String(repeating: "00", count: 31) + "01"
    private let album = AlbumState(id: "album-fixture-0001", title: "Summer ☀️", description: "A shared story", createdAt: 1700000000000, revision: Revision(counter: 1, actor: "device-aaaaaaaa"), entries: [:])

    func testCryptoMatchesPythonAndAndroid() throws {
        let client = String(repeating: "11", count: 16); let server = String(repeating: "22", count: 16)
        let key = try GatherCrypto.sessionKey(secret: secret, clientNonce: client, serverNonce: server, direction: "client-to-server")
        XCTAssertEqual(key.hex, "4c8dd32c03807c540286dd8543dc0f540dd1a513519d103d9aa7bf3f3f368633")
        XCTAssertEqual(try GatherCrypto.proof(secret: secret, role: "server", albumID: album.id, clientNonce: client, serverNonce: server), "aa0d157c54d6d3bb2cd99daf8decaeb1100483e68fefad2b79719c3f0d384792")
        let plain = try Data(hex: "017b2274797065223a22646f6e65227d")
        let sealed = try GatherCrypto.seal(key: key, sequence: 0, plain: plain)
        XCTAssertEqual(sealed.hex, "cdaac190d843eeee51255e3287733ef69def0442090d76fc1f972b13bcaff0df")
        XCTAssertEqual(try GatherCrypto.open(key: key, sequence: 0, sealed: sealed), plain)
        XCTAssertThrowsError(try GatherCrypto.open(key: key, sequence: 1, sealed: sealed))
        var corrupted = sealed; corrupted[3] ^= 1
        XCTAssertThrowsError(try GatherCrypto.open(key: key, sequence: 0, sealed: corrupted))
    }
    func testInvitationRoundtripAndValidation() throws {
        let url = try Invites.create(Album(state: album, secret: secret))
        XCTAssertEqual(url.scheme, "peerphotos")
        let decoded = try Invites.parse(url.absoluteString)
        XCTAssertEqual(decoded.album, album); XCTAssertEqual(decoded.secret, secret)
        XCTAssertEqual(try Invites.parse(url.absoluteString.replacingOccurrences(of: "peerphotos://", with: "gatherphotos://")).album, album)
        XCTAssertThrowsError(try Invites.parse("gatherphotos://join?invite=invalid"))
        XCTAssertThrowsError(try Invites.parse("gatherphotos://join?invite=" + String(repeating: "A", count: 10000)))
        let web = "https://photos.example/#" + url.absoluteString.components(separatedBy: "?")[1]
        XCTAssertEqual(try Invites.parse(web).album, album)
    }
    func testOfflineRemovalAndConcurrentRenameConverge() throws {
        let hash = String(repeating: "a", count: 64)
        var added = album; added.entries[hash] = AlbumEntry(present: true, revision: Revision(counter: 2, actor: "device-aaaaaaaa"))
        var removed = added; removed.entries[hash] = AlbumEntry(present: false, revision: Revision(counter: 3, actor: "device-bbbbbbbb"))
        var renamed = added; renamed.title = "New title"; renamed.revision = Revision(counter: 3, actor: "device-aaaaaaaa")
        XCTAssertEqual(try removed.merging(renamed), try renamed.merging(removed))
        XCTAssertEqual(try removed.merging(renamed).merging(added), try added.merging(removed.merging(renamed)))
        XCTAssertFalse(try added.merging(removed).merging(added).entries[hash]!.present)
        XCTAssertEqual(try removed.merging(renamed).title, "New title")
    }
    func testRelaySettingsAndRoomMatchAndroid() throws {
        let config = RelayConfig(url: "wss://relay.example.com/ws", accessToken: "test-relay-access-token")
        try config.validate()
        let value = Album(state: album, secret: secret, relay: config)
        XCTAssertEqual(try Invites.parse(Invites.create(value).absoluteString).relay, config)
        XCTAssertEqual(try Relay.room(value), "61d9f04dcf917993e8cc7c7f5b2bb7b0070195a1ff39779e0c2222bf97799a81")
        XCTAssertThrowsError(try RelayConfig(url: "ws://relay.example.com/ws", accessToken: config.accessToken).validate())
        XCTAssertThrowsError(try RelayConfig(url: "wss://user:password@relay.example.com/ws", accessToken: config.accessToken).validate())
        XCTAssertThrowsError(try RelayConfig(url: "wss://relay.example.com/ws?token=secret", accessToken: config.accessToken).validate())
    }
    func testInventoryRejectsPrivatePhotoAndOversize() throws {
        var info = PhotoInfo(id: String(repeating: "a", count: 64), fileName: "test.jpg", mimeType: "image/jpeg", width: 1, height: 1, size: 3, takenAt: 1700000000000, caption: "")
        XCTAssertThrowsError(try Inventory(device: Device(), album: album, photos: [info]).validate())
        info.size = maxPhotoBytes + 1
        XCTAssertThrowsError(try info.validate())
    }
}
