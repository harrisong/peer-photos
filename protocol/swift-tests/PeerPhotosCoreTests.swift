import XCTest
@testable import PeerPhotosCore

final class PeerPhotosCoreTests: XCTestCase {
    private let secret = String(repeating: "00", count: 31) + "01"
    private let album = AlbumState(id: "album-fixture-0001", title: "Summer ☀️", description: "A shared story", createdAt: 1700000000000, revision: Revision(counter: 1, actor: "device-aaaaaaaa"), entries: [:])

    func testCryptoMatchesPythonAndAndroid() throws {
        let client = String(repeating: "11", count: 16); let server = String(repeating: "22", count: 16)
        let key = try PeerPhotosCrypto.sessionKey(secret: secret, clientNonce: client, serverNonce: server, direction: "client-to-server")
        XCTAssertEqual(key.hex, "c02de53c7789f62c198191d469e3d54d6bae92ff630f4c26608b784e933b8ddb")
        XCTAssertEqual(try PeerPhotosCrypto.proof(secret: secret, role: "server", albumID: album.id, clientNonce: client, serverNonce: server), "426dab36ded0c6bdaab93d0ee987431df895f5cfcc2ed920b52b8f8142fd9eb1")
        let plain = try Data(hex: "017b2274797065223a22646f6e65227d")
        let sealed = try PeerPhotosCrypto.seal(key: key, sequence: 0, plain: plain)
        XCTAssertEqual(sealed.hex, "8c6df8b3e9d512b5a7d9ba9311f62bffe8371b6909e08784ae10f205514b8b74")
        XCTAssertEqual(try PeerPhotosCrypto.open(key: key, sequence: 0, sealed: sealed), plain)
        XCTAssertThrowsError(try PeerPhotosCrypto.open(key: key, sequence: 1, sealed: sealed))
        var corrupted = sealed; corrupted[3] ^= 1
        XCTAssertThrowsError(try PeerPhotosCrypto.open(key: key, sequence: 0, sealed: corrupted))
    }
    func testInvitationRoundtripAndValidation() throws {
        let url = try Invites.create(Album(state: album, secret: secret))
        XCTAssertEqual(url.scheme, "peerphotos")
        let decoded = try Invites.parse(url.absoluteString)
        XCTAssertEqual(decoded.album, album); XCTAssertEqual(decoded.secret, secret)
        XCTAssertThrowsError(try Invites.parse(url.absoluteString.replacingOccurrences(of: "peerphotos://", with: "unknownphotos://")))
        XCTAssertThrowsError(try Invites.parse("peerphotos://join?invite=invalid"))
        XCTAssertThrowsError(try Invites.parse("peerphotos://join?invite=" + String(repeating: "A", count: 10000)))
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
