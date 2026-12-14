import Foundation

let rtcFinish = "peerphotos-finish-v1"
let rtcFinishAck = "peerphotos-finish-ack-v1"

final class PeerByteStream: @unchecked Sendable {
    private let lock = NSLock()
    private var chunks: [Data] = []
    private var offset = 0
    private var count = 0
    private var failure: Error?
    private var cancelled = false
    private var waiting: (Int, CheckedContinuation<Data, Error>, UUID)?
    func receive(_ bytes: Data) {
        lock.lock(); defer { lock.unlock() }
        guard !cancelled && failure == nil else { return }
        if bytes.isEmpty || bytes.count > 65536 || count + bytes.count > maxPhotoBytes + 8 * 1024 * 1024 + 65536 { failure = PeerPhotosError("Peer exceeded the receive buffer limit") }
        else { chunks.append(bytes); count += bytes.count }
        resolve()
    }
    func end(_ error: Error = PeerPhotosError("Peer disconnected")) { lock.lock(); defer { lock.unlock() }; failure = error; resolve() }
    func abort() { lock.lock(); defer { lock.unlock() }; cancelled = true; failure = PeerPhotosError("Sync cancelled"); chunks = []; count = 0; resolve() }
    func read(_ size: Int) async throws -> Data {
        try check(size > 0 && size <= 8 * 1024 * 1024)
        return try await withCheckedThrowingContinuation { continuation in register(size, continuation: continuation) }
    }
    private func register(_ size: Int, continuation: CheckedContinuation<Data, Error>) {
        lock.lock(); defer { lock.unlock() }
        guard waiting == nil else { continuation.resume(throwing: PeerPhotosError("Concurrent transport reads are not supported")); return }
        let id = UUID(); waiting = (size, continuation, id); resolve()
        if waiting != nil { DispatchQueue.global().asyncAfter(deadline: .now() + 60) { [weak self] in self?.timeout(id) } }
    }
    private func timeout(_ id: UUID) {
        lock.lock(); defer { lock.unlock() }
        guard waiting?.2 == id else { return }
        failure = PeerPhotosError("Peer stopped sending data. Reconnect to finish."); resolve()
    }
    private func resolve() {
        guard let (size, continuation, _) = waiting else { return }
        if !cancelled && count >= size {
            var result = Data(); result.reserveCapacity(size)
            while result.count < size {
                let current = chunks[0]; let length = min(size - result.count, current.count - offset)
                result.append(current.dropFirst(offset).prefix(length)); offset += length; count -= length
                if offset == current.count { chunks.removeFirst(); offset = 0 }
            }
            waiting = nil; continuation.resume(returning: result)
        } else if let failure { waiting = nil; continuation.resume(throwing: failure) }
    }
}
