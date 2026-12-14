import Foundation
import Network
import Darwin

/// Local JSON rendezvous. All SDP/ICE is still authenticated by the receiving album member.
final class LocalSignalingServer: @unchecked Sendable {
    private final class Peer {
        let id = "lan-" + newID(); let connection: NWConnection
        var channel: String?; var queued = 0; var messages = 0; var window = Date()
        init(_ connection: NWConnection) { self.connection = connection }
    }
    private let queue = DispatchQueue(label: "peerphotos.local-signaling")
    private var listener: NWListener?; private var peers: [String: Peer] = [:]
    private var waiters: [CheckedContinuation<String, Error>] = []; private var url: String?
    private var stopped = false
    func start(host: String? = nil, port: UInt16 = 48488) async throws -> String {
        try await withCheckedThrowingContinuation { continuation in queue.async {
            if self.stopped { continuation.resume(throwing: PeerPhotosError("Local sharing stopped")); return }
            if let url = self.url { continuation.resume(returning: url); return }
            self.waiters.append(continuation)
            if self.listener != nil { return }
            do {
                guard let ip = host ?? Self.localAddress(), isLocalIPv4(ip) else { throw PeerPhotosError("Connect to local Wi-Fi or a phone hotspot first") }
                let options = NWProtocolWebSocket.Options(); options.autoReplyPing = true; options.maximumMessageSize = 65536
                options.setClientRequestHandler(self.queue) { _, _ in .init(status: .accept, subprotocol: nil, additionalHeaders: nil) }
                let parameters = NWParameters.tcp; parameters.allowLocalEndpointReuse = true
                parameters.requiredLocalEndpoint = .hostPort(host: NWEndpoint.Host(ip), port: port == 0 ? .any : NWEndpoint.Port(rawValue: port)!)
                parameters.defaultProtocolStack.applicationProtocols.insert(options, at: 0)
                let listener = try NWListener(using: parameters); self.listener = listener
                listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) }
                listener.stateUpdateHandler = { [weak self] state in
                    guard let self, !self.stopped else { return }
                    if case .ready = state, let port = listener.port { self.url = "ws://\(ip):\(port.rawValue)/v1"; self.complete(.success(self.url!)) }
                    if case .failed(let error) = state { self.complete(.failure(error)); self.stop() }
                }
                listener.start(queue: self.queue)
                self.queue.asyncAfter(deadline: .now() + 10) { if self.url == nil { self.complete(.failure(PeerPhotosError("Local signaling could not start"))); self.stop() } }
            } catch { self.complete(.failure(error)) }
        } }
    }
    private func complete(_ result: Result<String, Error>) { let pending = waiters; waiters = []; for waiter in pending { waiter.resume(with: result) } }
    func stop() { queue.async {
        self.stopped = true; self.listener?.stateUpdateHandler = nil; self.listener?.newConnectionHandler = nil; self.listener?.cancel(); self.listener = nil; self.url = nil
        self.complete(.failure(PeerPhotosError("Local sharing stopped")))
        for peer in self.peers.values { peer.connection.stateUpdateHandler = nil; peer.connection.cancel() }; self.peers = [:]
    } }
    private func accept(_ connection: NWConnection) {
        guard !stopped, peers.count < 32, case let .hostPort(host, _) = connection.endpoint, isLocalIPv4(String(describing: host)) else { connection.cancel(); return }
        let peer = Peer(connection); peers[peer.id] = peer
        connection.stateUpdateHandler = { [weak self] state in
            if case .ready = state { self?.send(peer, ["type": "welcome", "peerId": peer.id, "maxMessageSize": 65536]); self?.receive(peer) }
            if case .failed = state { self?.depart(peer) }
            if case .cancelled = state { self?.depart(peer) }
        }
        connection.start(queue: queue)
        queue.asyncAfter(deadline: .now() + 15) { [weak self] in if peer.channel == nil { self?.depart(peer) } }
    }
    private func send(_ peer: Peer, _ message: [String: Any]) {
        guard peers[peer.id] != nil, let bytes = try? JSONSerialization.data(withJSONObject: message) else { return }
        guard peer.queued + bytes.count <= 1024 * 1024 else { depart(peer); return }
        peer.queued += bytes.count
        let context = NWConnection.ContentContext(identifier: "signal", metadata: [NWProtocolWebSocket.Metadata(opcode: .text)])
        peer.connection.send(content: bytes, contentContext: context, isComplete: true, completion: .contentProcessed { [weak self] error in
            peer.queued -= bytes.count; if error != nil { self?.depart(peer) }
        })
    }
    private func receive(_ peer: Peer) {
        peer.connection.receiveMessage { [weak self] bytes, context, _, error in
            guard let self, self.peers[peer.id] != nil else { return }
            guard error == nil, let bytes, bytes.count <= 65536, let metadata = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata, metadata.opcode == .text else { self.depart(peer); return }
            do {
                if Date().timeIntervalSince(peer.window) > 1 { peer.window = Date(); peer.messages = 0 }; peer.messages += 1; try check(peer.messages <= 100)
                guard let message = try JSONSerialization.jsonObject(with: bytes) as? [String: Any] else { throw PeerPhotosError("Invalid signal") }
                try self.handle(peer, message); self.receive(peer)
            } catch { self.depart(peer) }
        }
    }
    private func handle(_ peer: Peer, _ message: [String: Any]) throws {
        let request = message["requestId"] as? String ?? ""; try check(request.utf8.count <= 128)
        switch message["type"] as? String {
        case "subscribe":
            guard peer.channel == nil, let channel = message["channel"] as? String, channel.range(of: "^[A-Za-z0-9_./-]{1,80}[a-f0-9]{64}$", options: .regularExpression) != nil else { throw PeerPhotosError("Invalid channel") }
            let others = peers.values.filter { $0.channel == channel }; peer.channel = channel
            send(peer, ["type": "ack", "requestId": request, "ok": true]); send(peer, presence(channel, joined: others.map(\.id), left: []))
            for other in others { send(other, presence(channel, joined: [peer.id], left: [])) }; return
        case "publish", "send":
            guard let channel = peer.channel, let envelope = message["data"] as? [String: Any], envelope["channel"] as? String == channel, envelope["from"] as? String == peer.id, let kind = envelope["kind"] as? String, ["hello", "offer", "answer", "ice", "busy"].contains(kind) else { throw PeerPhotosError("Invalid signal") }
            if message["type"] as? String == "publish" {
                try check(message["channel"] as? String == channel && kind == "hello")
                for other in Array(peers.values) where other.id != peer.id && other.channel == channel { send(other, ["type": "message", "channel": channel, "from": peer.id, "data": envelope]) }
            } else {
                guard let id = message["to"] as? String, let other = peers[id], other.channel == channel else { send(peer, ["type": "error", "code": "peer_not_found", "requestId": request]); return }
                send(other, ["type": "direct", "from": peer.id, "data": envelope])
            }
        default: throw PeerPhotosError("Invalid signaling operation")
        }
        send(peer, ["type": "ack", "requestId": request, "ok": true])
    }
    private func depart(_ peer: Peer) {
        guard peers.removeValue(forKey: peer.id) != nil else { return }; peer.connection.stateUpdateHandler = nil; peer.connection.cancel()
        if let channel = peer.channel { for other in Array(peers.values) where other.channel == channel { send(other, presence(channel, joined: [], left: [peer.id])) } }
    }
    private func presence(_ channel: String, joined: [String], left: [String]) -> [String: Any] { ["type": "presence", "channel": channel, "joined": joined.map { ["peerId": $0] }, "left": left.map { ["peerId": $0] }] }
    private static func localAddress() -> String? {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0 else { return nil }; defer { freeifaddrs(head) }
        var cursor = head
        while let current = cursor {
            defer { cursor = current.pointee.ifa_next }
            let name = String(cString: current.pointee.ifa_name)
            guard name.hasPrefix("en") || name.hasPrefix("bridge"), let address = current.pointee.ifa_addr, address.pointee.sa_family == UInt8(AF_INET) else { continue }
            var value = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(address, socklen_t(address.pointee.sa_len), &value, socklen_t(value.count), nil, 0, NI_NUMERICHOST) == 0 { let ip = String(cString: value); if isLocalIPv4(ip) && !ip.hasPrefix("127.") { return ip } }
        }
        return nil
    }
}
