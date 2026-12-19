import Foundation

private struct Hello: Codable { var version = 1; var albumId: String; var nonce: String }
private struct Challenge: Codable { var nonce: String; var proof: String }
private struct Proof: Codable { var proof: String }
private let photoChunkBytes = 65536 - 4 - 16 - 1 // frame length, GCM tag, record type

final class PeerSession {
    let transport: any SyncTransport
    let library: any SyncRepository
    let progress: (String) -> Void
    private var sendKey = Data(); private var receiveKey = Data()
    private var sendSequence: UInt64 = 0; private var receiveSequence: UInt64 = 0
    private var sent = 0; private var received = 0
    init(transport: any SyncTransport, library: any SyncRepository, progress: @escaping (String) -> Void) { self.transport = transport; self.library = library; self.progress = progress }
    var onTransferPercent: (Int) async -> Void = { _ in }
    private var plannedBytes: Int64 = 0
    private var transferredBytes: Int64 = 0
    private var lastPercent = -1
    private func plan(_ local: Inventory, _ remote: Inventory, _ merged: AlbumState) async {
        let active = merged.activeIDs
        func missing(_ from: Inventory, _ at: Inventory) -> Int64 {
            let existing = Set(at.photos.map(\.id))
            return from.photos.reduce(0) { sum, photo in
                sum + (active.contains(photo.id) && !existing.contains(photo.id) ? Int64(photo.size) : 0)
            }
        }
        plannedBytes = missing(local, remote) + missing(remote, local)
        await advance(0)
    }
    private func advance(_ bytes: Int) async {
        transferredBytes += Int64(bytes)
        guard plannedBytes > 0 else { return }
        let percent = min(100, Int(100 * transferredBytes / plannedBytes))
        if percent != lastPercent { lastPercent = percent; await onTransferPercent(percent) }
    }
    func connect(albumID: String) async throws {
        guard let album = library.album(albumID) else { throw PeerPhotosError("Join this album first") }
        let clientNonce = try PeerPhotosCrypto.randomHex(bytes: 16)
        try await writeJSON(Hello(albumId: albumID, nonce: clientNonce))
        let challenge: Challenge = try await readJSON()
        try validateNonce(challenge.nonce)
        try check(PeerPhotosCrypto.equalHex(challenge.proof, try PeerPhotosCrypto.proof(secret: album.secret, role: "server", albumID: albumID, clientNonce: clientNonce, serverNonce: challenge.nonce)), "This device has a different album invitation")
        try await writeJSON(Proof(proof: PeerPhotosCrypto.proof(secret: album.secret, role: "client", albumID: albumID, clientNonce: clientNonce, serverNonce: challenge.nonce)))
        try keys(secret: album.secret, clientNonce: clientNonce, serverNonce: challenge.nonce, client: true)
        let local = try library.inventory(albumID)
        try await send(Message(type: "inventory", inventory: local))
        let remote = try await expectInventory(albumID)
        let merged = try library.mergeInventory(remote)
        await plan(local, remote, merged)
        try await pull(remote, merged: merged)
        try await send(Message(type: "turn"))
        try await serve(local, peer: remote.device, terminal: "done")
        try await send(Message(type: "done"))
        progress("Up to date with \(remote.device.name) · \(sent) sent, \(received) received")
    }
    func accept(expectedAlbumID: String? = nil, authenticated: (String) -> Void = { _ in }) async throws {
        let hello: Hello = try await readJSON()
        try check(hello.version == 1 && validID(hello.albumId)); try validateNonce(hello.nonce)
        try check(expectedAlbumID == nil || hello.albumId == expectedAlbumID, "Relay connected a different album")
        guard let album = library.album(hello.albumId) else { throw PeerPhotosError("This device has not joined that album") }
        let serverNonce = try PeerPhotosCrypto.randomHex(bytes: 16)
        try await writeJSON(Challenge(nonce: serverNonce, proof: PeerPhotosCrypto.proof(secret: album.secret, role: "server", albumID: hello.albumId, clientNonce: hello.nonce, serverNonce: serverNonce)))
        let proof: Proof = try await readJSON()
        try check(PeerPhotosCrypto.equalHex(proof.proof, try PeerPhotosCrypto.proof(secret: album.secret, role: "client", albumID: hello.albumId, clientNonce: hello.nonce, serverNonce: serverNonce)), "Album authentication failed")
        authenticated(hello.albumId)
        try keys(secret: album.secret, clientNonce: hello.nonce, serverNonce: serverNonce, client: false)
        let remote = try await expectInventory(hello.albumId)
        let merged = try library.mergeInventory(remote)
        let local = try library.inventory(hello.albumId)
        await plan(local, remote, merged)
        try await send(Message(type: "inventory", inventory: local))
        try await serve(local, peer: remote.device, terminal: "turn")
        try await pull(remote, merged: merged)
        try await send(Message(type: "done"))
        let done = try await readMessage(); try check(done.type == "done")
        progress("Up to date with \(remote.device.name) · \(sent) sent, \(received) received")
    }
    private func keys(secret: String, clientNonce: String, serverNonce: String, client: Bool) throws {
        sendKey = try PeerPhotosCrypto.sessionKey(secret: secret, clientNonce: clientNonce, serverNonce: serverNonce, direction: client ? "client-to-server" : "server-to-client")
        receiveKey = try PeerPhotosCrypto.sessionKey(secret: secret, clientNonce: clientNonce, serverNonce: serverNonce, direction: client ? "server-to-client" : "client-to-server")
    }
    private func expectInventory(_ albumID: String) async throws -> Inventory {
        let message = try await readMessage()
        guard message.type == "inventory", let inventory = message.inventory else { throw PeerPhotosError("Expected an album inventory") }
        try inventory.validate(); try check(inventory.album.id == albumID && inventory.device.id != library.snapshot.device.id)
        try check(inventory.capabilities?.contains(sharedDeleteCapability) == true || (inventory.album.purgedIDs.isEmpty && (library.album(albumID)?.state.purgedIDs.isEmpty ?? true)), "Update the other device to support shared deletions")
        return inventory
    }
    private func pull(_ remote: Inventory, merged: AlbumState) async throws {
        let active = merged.activeIDs
        var observed: [String] = []
        for info in remote.photos where active.contains(info.id) {
            if library.album(remote.album.id)?.state.entries[info.id]?.purged == true { continue }
            if library.hasSharedPhoto(remote.album.id, id: info.id) { observed.append(info.id); continue }
            progress("Receiving \(info.fileName) · \(sent) sent, \(received) received")
            try await send(Message(type: "get", id: info.id))
            let start = try await readMessage(); try check(start.type == "start" && start.id == info.id)
            var bytes = Data(); bytes.reserveCapacity(info.size)
            while bytes.count < info.size {
                let chunk = try await readEncrypted(max: 65536 + 17)
                try check(chunk.first == 2 && chunk.count > 1 && bytes.count + chunk.count - 1 <= info.size, "Invalid photo chunk")
                bytes.append(chunk.dropFirst())
                await advance(chunk.count - 1)
            }
            let end = try await readMessage(); try check(end.type == "end" && end.id == info.id)
            try check(PeerPhotosCrypto.hash(bytes) == info.id, "Photo integrity check failed")
            try library.saveSharedPhoto(remote.album.id, info: info, bytes: bytes, peer: remote.device)
            received += 1; try await send(Message(type: "ack", id: info.id))
        }
        if !observed.isEmpty { try library.recordCopies(observed, peer: remote.device) }
    }
    private func serve(_ local: Inventory, peer: Device, terminal: String) async throws {
        let available = Dictionary(uniqueKeysWithValues: local.photos.map { ($0.id, $0) })
        var served = Set<String>()
        while true {
            let request = try await readMessage()
            if request.type == terminal { return }
            guard request.type == "get", let id = request.id, let info = available[id], !served.contains(id), library.album(local.album.id)?.state.entries[id]?.present == true else { throw PeerPhotosError("Photo outside shared album") }
            served.insert(id)
            let bytes = try library.readPhoto(id)
            try check(bytes.count == info.size && PeerPhotosCrypto.hash(bytes) == id, "A local original is damaged")
            progress("Sending \(info.fileName) · \(sent) sent, \(received) received")
            try await send(Message(type: "start", id: id))
            var offset = 0
            while offset < bytes.count {
                try check(library.album(local.album.id)?.state.entries[id]?.purged == false, "This item was deleted from the shared album")
                let end = min(offset + photoChunkBytes, bytes.count)
                try await writeEncrypted(Data([2]) + bytes.subdata(in: offset..<end))
                await advance(end - offset); offset = end
            }
            try await send(Message(type: "end", id: id))
            let ack = try await readMessage(); try check(ack.type == "ack" && ack.id == id)
            try library.recordCopy(id, peer: peer); sent += 1
        }
    }
    private func send(_ message: Message) async throws { try await writeEncrypted(Data([1]) + JSONEncoder().encode(message)) }
    private func readMessage() async throws -> Message {
        let data = try await readEncrypted(max: 8 * 1024 * 1024)
        try check(data.first == 1, "Expected a control message")
        return try JSONDecoder().decode(Message.self, from: data.dropFirst())
    }
    private func writeEncrypted(_ plain: Data) async throws { try check(sendSequence < UInt64.max); let sealed = try PeerPhotosCrypto.seal(key: sendKey, sequence: sendSequence, plain: plain); sendSequence += 1; try await writeRaw(sealed) }
    private func readEncrypted(max: Int) async throws -> Data { try check(receiveSequence < UInt64.max); let data = try await readRaw(max: max); let plain = try PeerPhotosCrypto.open(key: receiveKey, sequence: receiveSequence, sealed: data); receiveSequence += 1; return plain }
    private func writeJSON<T: Encodable>(_ value: T) async throws { try await writeRaw(JSONEncoder().encode(value)) }
    private func readJSON<T: Decodable>() async throws -> T { let data = try await readRaw(max: 4096); return try JSONDecoder().decode(T.self, from: data) }
    private func writeRaw(_ data: Data) async throws {
        try check(data.count > 0 && data.count <= 8 * 1024 * 1024)
        var size = UInt32(data.count).bigEndian
        try await transport.write(withUnsafeBytes(of: &size) { Data($0) } + data)
    }
    private func readRaw(max: Int) async throws -> Data {
        let prefix = try await transport.read(4); let size = prefix.reduce(0) { ($0 << 8) | Int($1) }
        try check(size > 0 && size <= max, "Invalid frame length")
        return try await transport.read(size)
    }
    private func validateNonce(_ value: String) throws { try check(value.range(of: "^[a-f0-9]{32}$", options: .regularExpression) != nil) }
}
