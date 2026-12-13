import XCTest
@testable import PeerPhotos

final class ProtocolTests: XCTestCase {
    func testCryptoKitMatchesAndroidVector() throws {
        let key = try GatherCrypto.sessionKey(secret: String(repeating: "00", count: 31) + "01", clientNonce: String(repeating: "11", count: 16), serverNonce: String(repeating: "22", count: 16), direction: "client-to-server")
        XCTAssertEqual(key.hex, "4c8dd32c03807c540286dd8543dc0f540dd1a513519d103d9aa7bf3f3f368633")
        XCTAssertEqual(try GatherCrypto.seal(key: key, sequence: 0, plain: Data(hex: "017b2274797065223a22646f6e65227d")).hex, "cdaac190d843eeee51255e3287733ef69def0442090d76fc1f972b13bcaff0df")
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
