import XCTest
@testable import PeerPhotos

final class SharedDeletionTests: XCTestCase {
    func testOfflineDeletionPreservesOtherAlbumsAndRejectsLateReceipts() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: root) }
        let a = try Library(storageDirectory: root.appendingPathComponent("a"))
        let b = try Library(storageDirectory: root.appendingPathComponent("b"))
        let c = try Library(storageDirectory: root.appendingPathComponent("c"))
        let albumID = try a.createAlbum("Shared group")
        let invite = try Invites.parse(Invites.create(a.album(albumID)!).absoluteString)
        _ = try b.join(invite); _ = try c.join(invite)
        let bytes = Data([1, 3, 7, 9]); let id = PeerPhotosCrypto.hash(bytes)
        let info = PhotoInfo(id: id, fileName: "memory.png", mimeType: "image/png", width: 1, height: 1, size: bytes.count, takenAt: 1700000000000, caption: "")
        try a.changeMembership(albumID, ids: [id], present: true)
        try a.saveSharedPhoto(albumID, info: info, bytes: bytes, peer: a.snapshot.device)
        for library in [b, c] {
            _ = try library.mergeInventory(a.inventory(albumID))
            try library.saveSharedPhoto(albumID, info: info, bytes: bytes, peer: a.snapshot.device)
        }
        let other = try b.createAlbum("Other album"); try b.changeMembership(other, ids: [id], present: true)
        for _ in 0..<5 { try c.changeMembership(albumID, ids: [id], present: true) }
        try a.deleteForEveryone(albumID, ids: [id]); _ = try b.mergeInventory(a.inventory(albumID))
        XCTAssertFalse(a.hasPhoto(id)); XCTAssertTrue(b.hasPhoto(id)); XCTAssertTrue(c.hasPhoto(id))
        _ = try c.mergeInventory(b.inventory(albumID))
        XCTAssertFalse(c.hasPhoto(id)); XCTAssertFalse(FileManager.default.fileExists(atPath: c.original(id).path))
        XCTAssertThrowsError(try c.saveSharedPhoto(albumID, info: info, bytes: bytes, peer: a.snapshot.device))
        XCTAssertThrowsError(try c.changeMembership(albumID, ids: [id], present: true))
        let reopened = try Library(storageDirectory: root.appendingPathComponent("c"))
        XCTAssertTrue(reopened.album(albumID)!.state.purgedIDs.contains(id))
        try b.deleteForEveryone(other, ids: [id]); XCTAssertFalse(b.hasPhoto(id))
    }
    func testIndependentCopyAndPendingDeletionRecovery() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: root) }
        let library = try Library(storageDirectory: root)
        let albumID = try library.createAlbum("Group")
        let bytes = Data([2, 4, 6]); let id = PeerPhotosCrypto.hash(bytes)
        let info = PhotoInfo(id: id, fileName: "memory.png", mimeType: "image/png", width: 1, height: 1, size: bytes.count, takenAt: 1700000000000, caption: "")
        try library.savePhoto(info, bytes: bytes, peer: library.snapshot.device)
        try library.changeMembership(albumID, ids: [id], present: true)
        var remote = try library.inventory(albumID); remote.photos = []; remote.device = Device(id: newID(), name: "Other member")
        remote.album.entries[id] = AlbumEntry(present: false, revision: remote.album.next(remote.device.id), purged: true)
        _ = try library.mergeInventory(remote)
        XCTAssertTrue(library.hasPhoto(id)); XCTAssertTrue(try library.inventory(albumID).photos.isEmpty)
        try library.edit { $0.photos.removeValue(forKey: id); $0.pendingPurges = [id] }
        let reopened = try Library(storageDirectory: root)
        XCTAssertFalse(FileManager.default.fileExists(atPath: reopened.original(id).path))
        XCTAssertTrue(reopened.snapshot.pendingPurges?.isEmpty == true)
    }
}
