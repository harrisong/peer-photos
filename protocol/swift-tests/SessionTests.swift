import XCTest
@testable import PeerPhotosCore

final class SessionTests: XCTestCase {
    func testProductionSwiftSessionsTransferBothWaysAndDeduplicate() async throws {
        let a = MemoryRepository(id: "device-aaaaaaaa")
        let b = MemoryRepository(id: "device-bbbbbbbb")
        let first = try a.add(Data((0..<150001).map { UInt8($0 % 251) }))
        let second = try b.add(Data((0..<77002).map { UInt8($0 % 197) }))
        let hidden = try a.add(Data([4, 5, 6]), shared: false)
        try await exchange(a, b)
        XCTAssertTrue(a.hasPhoto(second)); XCTAssertTrue(b.hasPhoto(first)); XCTAssertFalse(b.hasPhoto(hidden))
        XCTAssertEqual(a.receives, 1); XCTAssertEqual(b.receives, 1)
        XCTAssertEqual(a.snapshot.albums["album-fixture-0001"]?.state, b.snapshot.albums["album-fixture-0001"]?.state)
        XCTAssertTrue(a.copies.contains(first)); XCTAssertTrue(b.copies.contains(second))
        try await exchange(a, b)
        XCTAssertEqual(a.receives, 1); XCTAssertEqual(b.receives, 1)
        XCTAssertEqual(try a.readPhoto(first), try b.readPhoto(first))
    }

    func testFailedDiskCommitNeverAcknowledgesAndRetryCompletes() async throws {
        let a = MemoryRepository(id: "device-aaaaaaaa"); let b = MemoryRepository(id: "device-bbbbbbbb")
        let id = try a.add(Data(repeating: 23, count: 200000))
        b.failWrites = true
        do { try await exchange(a, b); XCTFail("A failed write must stop the transfer") } catch {}
        XCTAssertFalse(a.copies.contains(id)); XCTAssertFalse(b.hasPhoto(id))
        b.failWrites = false
        try await exchange(a, b)
        XCTAssertTrue(b.hasPhoto(id)); XCTAssertTrue(a.copies.contains(id)); XCTAssertEqual(b.receives, 1)
    }

    func testWrongInvitationStopsBeforeInventory() async throws {
        let a = MemoryRepository(id: "device-aaaaaaaa"); let b = MemoryRepository(id: "device-bbbbbbbb")
        b.secret = String(repeating: "ab", count: 32)
        do { try await exchange(a, b); XCTFail("Authentication must fail") } catch {}
        XCTAssertEqual(a.merges, 0); XCTAssertEqual(b.merges, 0)
    }

    func testRelayPairingWaitAndRoleAssignment() async throws {
        let input = MemoryPipe(); let output = MemoryPipe()
        let transport = MemoryTransport(input: input, output: output)
        func control(_ json: String) -> Data { let data = Data(json.utf8); var size = UInt32(data.count).bigEndian; return withUnsafeBytes(of: &size) { Data($0) } + data }
        try await input.write(control("{\"type\":\"waiting\"}") + control("{\"type\":\"paired\",\"role\":\"server\"}"))
        let repo = MemoryRepository(id: "device-aaaaaaaa")
        var waited = false
        let client = try await Relay.join(transport: transport, album: repo.album("album-fixture-0001")!, device: repo.snapshot.device) { waited = true }
        XCTAssertFalse(client); XCTAssertTrue(waited)
        let sizeBytes = try await output.read(4); let size = sizeBytes.reduce(0) { ($0 << 8) | Int($1) }
        let joinBytes = try await output.read(size)
        let join = try XCTUnwrap(JSONSerialization.jsonObject(with: joinBytes) as? [String: Any])
        XCTAssertEqual(join["room"] as? String, "61d9f04dcf917993e8cc7c7f5b2bb7b0070195a1ff39779e0c2222bf97799a81")
        XCTAssertNil(join["secret"])
    }

    func testRelayCannotRerouteResponderToUnselectedAlbum() async throws {
        let a = MemoryRepository(id: "device-aaaaaaaa"); let b = MemoryRepository(id: "device-bbbbbbbb")
        do { try await exchange(a, b, expectedAlbumID: "album-not-selected"); XCTFail("Only the selected internet album may sync") } catch {}
        XCTAssertEqual(a.merges, 0); XCTAssertEqual(b.merges, 0)
    }

    private func exchange(_ a: MemoryRepository, _ b: MemoryRepository, expectedAlbumID: String? = nil) async throws {
        let ab = MemoryPipe(); let ba = MemoryPipe()
        let client = MemoryTransport(input: ba, output: ab)
        let server = MemoryTransport(input: ab, output: ba)
        try await withThrowingTaskGroup(of: Void.self) { group in
            group.addTask { do { try await PeerSession(transport: client, library: a, progress: { _ in }).connect(albumID: "album-fixture-0001") } catch { await ab.close(); await ba.close(); throw error } }
            group.addTask { do { try await PeerSession(transport: server, library: b, progress: { _ in }).accept(expectedAlbumID: expectedAlbumID) } catch { await ab.close(); await ba.close(); throw error } }
            try await group.waitForAll()
        }
    }
}

private actor MemoryPipe {
    var buffer = Data()
    var waiting: (Int, CheckedContinuation<Data, Error>)?
    var closed = false
    func read(_ count: Int) async throws -> Data {
        if buffer.count >= count { let data = Data(buffer.prefix(count)); buffer = Data(buffer.dropFirst(count)); return data }
        if closed { throw PeerPhotosError("Closed") }
        return try await withCheckedThrowingContinuation { waiting = (count, $0) }
    }
    func write(_ bytes: Data) throws {
        if closed { throw PeerPhotosError("Closed") }
        buffer.append(bytes)
        if let (count, continuation) = waiting, buffer.count >= count {
            let data = Data(buffer.prefix(count)); buffer = Data(buffer.dropFirst(count)); waiting = nil; continuation.resume(returning: data)
        }
    }
    func close() { closed = true; waiting?.1.resume(throwing: PeerPhotosError("Closed")); waiting = nil }
}
private struct MemoryTransport: SyncTransport {
    let input: MemoryPipe; let output: MemoryPipe
    func read(_ count: Int) async throws -> Data { try await input.read(count) }
    func write(_ data: Data) async throws { try await output.write(data) }
}
private final class MemoryRepository: SyncRepository, @unchecked Sendable {
    private var state: Catalog
    private var files: [String: Data] = [:]
    private let lock = NSRecursiveLock()
    var copies = Set<String>(); var receives = 0; var merges = 0; var failWrites = false
    var secret: String {
        get { state.albums["album-fixture-0001"]!.secret }
        set { state.albums["album-fixture-0001"]!.secret = newValue }
    }
    init(id: String) {
        let album = AlbumState(id: "album-fixture-0001", title: "Summer", description: "", createdAt: 1700000000000, revision: Revision(counter: 1, actor: "device-aaaaaaaa"), entries: [:])
        state = Catalog(device: Device(id: id, name: id), albums: [album.id: Album(state: album, secret: String(repeating: "00", count: 31) + "01")])
    }
    var snapshot: Catalog { lock.lock(); defer { lock.unlock() }; return state }
    func add(_ bytes: Data, shared: Bool = true) throws -> String {
        lock.lock(); defer { lock.unlock() }
        let id = PeerPhotosCrypto.hash(bytes)
        files[id] = bytes; state.photos[id] = Photo(info: PhotoInfo(id: id, fileName: "photo.jpg", mimeType: "image/jpeg", width: 100, height: 100, size: bytes.count, takenAt: 1700000000000, caption: ""), importedAt: 1700000000000)
        if shared { let revision = state.albums["album-fixture-0001"]!.state.next(state.device.id); state.albums["album-fixture-0001"]!.state.entries[id] = AlbumEntry(present: true, revision: revision) }
        return id
    }
    func album(_ id: String) -> Album? { snapshot.albums[id] }
    func inventory(_ albumID: String) throws -> Inventory {
        let state = snapshot; let album = state.albums[albumID]!
        return Inventory(device: state.device, album: album.state, photos: state.photos.values.filter { album.state.activeIDs.contains($0.id) }.map(\.info))
    }
    func mergeInventory(_ inventory: Inventory) throws -> AlbumState {
        lock.lock(); defer { lock.unlock() }
        merges += 1; let merged = try state.albums[inventory.album.id]!.state.merging(inventory.album); state.albums[inventory.album.id]!.state = merged; return merged
    }
    func hasPhoto(_ id: String) -> Bool { lock.lock(); defer { lock.unlock() }; return files[id] != nil }
    func readPhoto(_ id: String) throws -> Data { lock.lock(); defer { lock.unlock() }; return files[id]! }
    func savePhoto(_ info: PhotoInfo, bytes: Data, peer: Device) throws {
        lock.lock(); defer { lock.unlock() }
        try check(!failWrites, "Disk full"); try check(PeerPhotosCrypto.hash(bytes) == info.id)
        files[info.id] = bytes; state.photos[info.id] = Photo(info: info, importedAt: 1700000000000); receives += 1
    }
    func recordCopy(_ id: String, peer: Device) throws { lock.lock(); defer { lock.unlock() }; copies.insert(id) }
}
