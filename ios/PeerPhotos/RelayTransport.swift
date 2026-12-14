import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// URLSession performs normal system TLS certificate/hostname validation.
// The peer protocol's separate AES-GCM layer stays encrypted through the relay.
final class RelayTransport: SyncTransport, @unchecked Sendable {
    private let session: URLSession
    private let socket: URLSessionWebSocketTask
    private var pending = Data()
    private var heartbeat: Task<Void, Never>?
    var readTimeoutSeconds: UInt64 = 330
    init(config: RelayConfig) throws {
        try config.validate()
        session = URLSession(configuration: .ephemeral)
        var request = URLRequest(url: URL(string: config.url)!)
        request.setValue("Bearer \(config.accessToken)", forHTTPHeaderField: "Authorization")
        request.timeoutInterval = 20
        socket = session.webSocketTask(with: request)
        socket.maximumMessageSize = 8 * 1024 * 1024 + 4
        socket.resume()
        let socket = socket
        heartbeat = Task {
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds: 25_000_000_000) } catch { return }
                guard !Task.isCancelled else { return }
                socket.sendPing { error in if error != nil { socket.cancel(with: .goingAway, reason: nil) } }
            }
        }
    }
    func close() { heartbeat?.cancel(); socket.cancel(with: .normalClosure, reason: nil); session.finishTasksAndInvalidate() }
    func write(_ data: Data) async throws {
        try check(!data.isEmpty && data.count <= 8 * 1024 * 1024 + 4, "Oversized relay frame")
        let socket = socket
        let timeout = Task { try await Task.sleep(nanoseconds: 60_000_000_000); socket.cancel(with: .goingAway, reason: nil) }
        defer { timeout.cancel() }
        try await socket.send(.data(data))
    }
    func read(_ count: Int) async throws -> Data {
        try check(count > 0 && count <= 8 * 1024 * 1024 + 4)
        while pending.count < count {
            let socket = socket; let seconds = readTimeoutSeconds
            let timeout = Task { try await Task.sleep(nanoseconds: seconds * 1_000_000_000); socket.cancel(with: .goingAway, reason: nil) }
            let message: URLSessionWebSocketTask.Message
            do { message = try await socket.receive(); timeout.cancel() } catch { timeout.cancel(); throw error }
            guard case .data(let data) = message, !data.isEmpty, pending.count + data.count <= 10 * 1024 * 1024 else { throw PeerPhotosError("Invalid relay message") }
            pending.append(data)
        }
        let result = Data(pending.prefix(count)); pending = Data(pending.dropFirst(count)); return result
    }
}
