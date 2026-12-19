import Foundation

protocol SyncTransport: Sendable {
    func read(_ count: Int) async throws -> Data
    func write(_ data: Data) async throws
}

protocol SyncRepository: Sendable {
    var snapshot: Catalog { get }
    func album(_ id: String) -> Album?
    func inventory(_ albumID: String) throws -> Inventory
    func mergeInventory(_ inventory: Inventory) throws -> AlbumState
    func hasPhoto(_ id: String) -> Bool
    func hasSharedPhoto(_ albumID: String, id: String) -> Bool
    func readPhoto(_ id: String) throws -> Data
    func savePhoto(_ info: PhotoInfo, bytes: Data, peer: Device) throws
    func saveSharedPhoto(_ albumID: String, info: PhotoInfo, bytes: Data, peer: Device) throws
    func recordCopy(_ id: String, peer: Device) throws
    func recordCopies(_ ids: [String], peer: Device) throws
}
extension SyncRepository {
    func recordCopies(_ ids: [String], peer: Device) throws { for id in ids { try recordCopy(id, peer: peer) } }
    func hasSharedPhoto(_ albumID: String, id: String) -> Bool { hasPhoto(id) }
    func saveSharedPhoto(_ albumID: String, info: PhotoInfo, bytes: Data, peer: Device) throws {
        try check(album(albumID)?.state.entries[info.id]?.purged == false, "This item was removed from the shared album")
        try savePhoto(info, bytes: bytes, peer: peer)
    }
}
