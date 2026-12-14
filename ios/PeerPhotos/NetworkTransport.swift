import Foundation
import Network

final class PeerTransport: SyncTransport, @unchecked Sendable {
    let connection: NWConnection
    private let queue = DispatchQueue(label: "peerphotos.connection.\(UUID())")
    init(_ connection: NWConnection) { self.connection = connection }
    func start() async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            var completed = false
            let timeout = DispatchWorkItem { self.connection.cancel() }
            connection.stateUpdateHandler = { state in
                guard !completed else { return }
                switch state {
                case .ready: completed = true; timeout.cancel(); continuation.resume()
                case .failed(let error): completed = true; timeout.cancel(); continuation.resume(throwing: error)
                case .cancelled: completed = true; timeout.cancel(); continuation.resume(throwing: PeerPhotosError("Connection cancelled or timed out"))
                default: break
                }
            }
            connection.start(queue: queue); queue.asyncAfter(deadline: .now() + 15, execute: timeout)
        }
    }
    func close() { connection.cancel() }
    func write(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            let timeout = DispatchWorkItem { self.connection.cancel() }
            queue.asyncAfter(deadline: .now() + 60, execute: timeout)
            connection.send(content: data, completion: .contentProcessed { error in timeout.cancel(); if let error { continuation.resume(throwing: error) } else { continuation.resume() } })
        }
    }
    func read(_ count: Int) async throws -> Data {
        var buffer = Data()
        while buffer.count < count {
            let part: Data = try await withCheckedThrowingContinuation { continuation in
                let timeout = DispatchWorkItem { self.connection.cancel() }
                queue.asyncAfter(deadline: .now() + 60, execute: timeout)
                connection.receive(minimumIncompleteLength: 1, maximumLength: count - buffer.count) { data, _, complete, error in
                    timeout.cancel()
                    if let error { continuation.resume(throwing: error) }
                    else if let data, !data.isEmpty { continuation.resume(returning: data) }
                    else { continuation.resume(throwing: PeerPhotosError(complete ? "Peer disconnected" : "No data received")) }
                }
            }
            buffer.append(part)
        }
        return buffer
    }
}
