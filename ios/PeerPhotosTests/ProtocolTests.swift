import XCTest
@testable import PeerPhotos

final class ProtocolTests: XCTestCase {
    func testCryptoKitMatchesAndroidVector() throws {
        let key = try PeerPhotosCrypto.sessionKey(secret: String(repeating: "00", count: 31) + "01", clientNonce: String(repeating: "11", count: 16), serverNonce: String(repeating: "22", count: 16), direction: "client-to-server")
        XCTAssertEqual(key.hex, "c02de53c7789f62c198191d469e3d54d6bae92ff630f4c26608b784e933b8ddb")
        XCTAssertEqual(try PeerPhotosCrypto.seal(key: key, sequence: 0, plain: Data(hex: "017b2274797065223a22646f6e65227d")).hex, "8c6df8b3e9d512b5a7d9ba9311f62bffe8371b6909e08784ae10f205514b8b74")
    }
    func testVaultExcludedFromBackupAndPersisted() throws {
        let library = try Library()
        XCTAssertEqual(try library.directory.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
        let id = try library.createAlbum("Persistence test")
        let reopened = try Library()
        XCTAssertEqual(reopened.snapshot.albums[id]?.state.title, "Persistence test")
        try library.edit { $0.albums.removeValue(forKey: id) }
    }
}
