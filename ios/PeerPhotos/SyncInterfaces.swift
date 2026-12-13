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
    func readPhoto(_ id: String) throws -> Data
    func savePhoto(_ info: PhotoInfo, bytes: Data, peer: Device) throws
    func recordCopy(_ id: String, peer: Device) throws
}
