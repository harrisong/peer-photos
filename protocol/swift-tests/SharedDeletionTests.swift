import XCTest
@testable import PeerPhotosCore

final class SharedDeletionTests: XCTestCase {
    func testPurgeDominatesOfflineReAddAndDecodesOlderEntries() throws {
        let id = String(repeating: "ab", count: 32)
        let a = Revision(counter: 2, actor: "device-aaaaaaaa")
        var purged = AlbumState(id: "album-fixture-0001", title: "Group", description: "", createdAt: 1700000000000, revision: a, entries: [id: AlbumEntry(present: false, revision: a, purged: true)])
        var stale = purged; stale.entries[id] = AlbumEntry(present: true, revision: Revision(counter: 999, actor: "device-bbbbbbbb"))
        XCTAssertEqual(try purged.merging(stale), try stale.merging(purged))
        XCTAssertTrue(try purged.merging(stale).activeIDs.isEmpty)
        XCTAssertEqual(try purged.merging(stale).merging(stale), purged)
        let decoded = try JSONDecoder().decode(AlbumEntry.self, from: Data("{\"present\":true,\"revision\":{\"counter\":1,\"actor\":\"device-aaaaaaaa\"}}".utf8))
        XCTAssertFalse(decoded.purged)
        purged.entries[id]?.present = true
        XCTAssertThrowsError(try purged.validate())
    }
}
