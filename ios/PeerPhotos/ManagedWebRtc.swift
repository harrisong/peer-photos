import Foundation
import WebRTC

@MainActor final class ManagedWebRtc: NSObject, SyncTransport, RTCPeerConnectionDelegate, RTCDataChannelDelegate {
    private static let factory: RTCPeerConnectionFactory = { RTCInitializeSSL(); return RTCPeerConnectionFactory() }()
    private let album: Album
    private let device: Device
    private let config: ManagedConfig
    private let progress: (String) -> Void
    private let reserve: () -> Bool
    nonisolated private let stream = PeerByteStream()
    nonisolated private let channelGate = ChannelGate()
    private var urlSession: URLSession?
    private var socket: URLSessionWebSocketTask?
    private var reading: Task<Void, Never>?
    private var sending: Task<Void, Error>?
    private var deadlines: [Task<Void, Never>] = []
    private var pc: RTCPeerConnection?
    private var dataChannel: RTCDataChannel?
    private var localID = ""; private var remoteID: String?; private var sessionID: String?
    private var room = ""; private let instance = newID(); private var sequence: Int64 = 0
    private var receivedSequence: [String: Int64] = [:]; private var roster = Set<String>()
    private var subscribed = false; private var initiator = false; private var dataOpen = false; private var closed = false
    private var localSdpSent = false; private var remoteSdpSet = false
    private var localIce: [[String: Any]] = []; private var remoteIce: [[String: Any]] = []
    private var servers: [IceServer] = []
    private var readyResult: Result<Bool, Error>?
    private var ready: CheckedContinuation<Bool, Error>?
    private var finishWaiter: CheckedContinuation<Void, Never>?
    private var finishAcknowledged = false
    private(set) var path = "WebRTC"

    init(album: Album, device: Device, reserve: @escaping () -> Bool = { true }, progress: @escaping (String) -> Void) throws {
        guard let config = album.webrtc else { throw PeerPhotosError("Set up managed WebRTC first") }
        try config.validate(); self.album = album; self.device = device; self.config = config; self.progress = progress; self.reserve = reserve
        super.init()
    }
    func connect() async throws -> Bool {
        try check(!closed, "Sync cancelled")
        room = try SignalCodec.channel(album, prefix: config.channelPrefix)
        var url = URLComponents(string: config.signalingUrl)!; if !config.localOnly { url.queryItems = [URLQueryItem(name: "key", value: config.publishableKey)] }
        let session = URLSession(configuration: .ephemeral); urlSession = session
        let ws = session.webSocketTask(with: url.url!); ws.maximumMessageSize = 65536; socket = ws; ws.resume()
        after(20) { if self.localID.isEmpty { self.fail("Signaling timed out. Check the publishable key and network.") } }
        after(330) { if !self.dataOpen { self.fail("No album member is available yet. Keep the other app open.") } }
        reading = Task { [weak self] in
            guard let self else { return }
            do {
                while !closed {
                    let message = try await ws.receive()
                    guard case .string(let text) = message, text.utf8.count <= 65536, let data = text.data(using: .utf8), let value = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw PeerPhotosError("Invalid signaling message") }
                    try await handle(value)
                }
            } catch { if !closed && (!dataOpen || error is PeerPhotosError) { fail((error as? PeerPhotosError)?.message ?? (config.localOnly ? "Local signaling unavailable. Keep the host app open on the same Wi-Fi or join a fresh local invitation." : "Managed signaling failed. Check the publishable key, permissions and network.")) } }
        }
        return try await withCheckedThrowingContinuation { continuation in if let result = readyResult { continuation.resume(with: result) } else { ready = continuation } }
    }
    private func after(_ seconds: UInt64, action: @escaping @MainActor () -> Void) {
        deadlines.append(Task { [weak self] in do { try await Task.sleep(nanoseconds: seconds * 1_000_000_000); if self?.closed == false { action() } } catch {} })
    }
    private func send(_ object: [String: Any]) async throws {
        let bytes = try JSONSerialization.data(withJSONObject: object); try check(bytes.count <= 65536, "Signaling message exceeds provider limit")
        let text = String(data: bytes, encoding: .utf8)!; let previous = sending; let ws = socket
        let task = Task { if let previous { try await previous.value }; guard let ws else { throw PeerPhotosError("Signaling is closed") }; try await ws.send(.string(text)) }
        sending = task; try await task.value
    }
    private func signal(_ kind: String, to: String, session: String, payload: [String: Any]) async throws {
        sequence += 1
        let data = try JSONSerialization.data(withJSONObject: payload)
        let envelope = try SignalCodec.sign(SignalEnvelope(channel: room, from: localID, to: to, session: session, kind: kind, sequence: sequence, payload: String(data: data, encoding: .utf8)!), secret: album.secret)
        let encoded = try JSONSerialization.jsonObject(with: JSONEncoder().encode(envelope))
        var message: [String: Any] = ["type": to == "*" ? "publish" : "send", "data": encoded, "requestId": "sig-\(sequence)"]
        message[to == "*" ? "channel" : "to"] = to == "*" ? room : to
        try await send(message)
    }
    private func hello() async throws { if subscribed { try await signal("hello", to: "*", session: instance, payload: ["deviceId": device.id]) } }
    private func handle(_ message: [String: Any]) async throws {
        switch message["type"] as? String {
        case "welcome":
            try check(localID.isEmpty)
            guard let id = message["peerId"] as? String, SignalCodec.validPeerID(id) else { throw PeerPhotosError("Invalid signaling peer ID") }
            localID = id; servers = try config.resolvedIce(message)
            try await send(["type": "subscribe", "channel": room, "requestId": "subscribe"])
            progress(config.localOnly ? "Waiting for an album member on local Wi-Fi" : "Waiting for an album member on Metered. Keep the other app open.")
        case "ack": if message["requestId"] as? String == "subscribe" { subscribed = true; try await hello() }
        case "error":
            if dataOpen { return }
            let code = message["code"] as? String
            throw PeerPhotosError(code == "channel_not_authorized" ? "Allow \(config.channelPrefix)* in the Metered key's channel patterns" : code == "action_not_permitted" ? "Enable Publish, Subscribe, Presence and Send on the Metered publishable key" : "Metered rejected the request. Check key permissions and usage limits.")
        case "presence":
            guard message["channel"] as? String == room else { return }
            let joined = message["joined"] as? [[String: Any]] ?? []; let left = message["left"] as? [[String: Any]] ?? []
            try check(joined.count <= 64 && left.count <= 64)
            for item in joined { if let id = item["peerId"] as? String, id != localID { try check(SignalCodec.validPeerID(id)); roster.insert(id) } }
            try check(roster.count <= 64, "Too many members are trying to sync this album")
            for item in left { if let id = item["peerId"] as? String { roster.remove(id); if id == remoteID && !dataOpen { throw PeerPhotosError("The other device left. Reconnect on both devices.") } } }
            if !joined.isEmpty { try await hello() }
        case "direct", "message":
            guard !localID.isEmpty, let from = message["from"] as? String, from != localID, let raw = message["data"], JSONSerialization.isValidJSONObject(raw) else { return }
            let broadcast = message["type"] as? String == "message"
            if broadcast && message["channel"] as? String != room { return }
            guard let envelope = try? JSONDecoder().decode(SignalEnvelope.self, from: JSONSerialization.data(withJSONObject: raw)), SignalCodec.verify(envelope, secret: album.secret, channel: room, sender: from, recipient: localID), (envelope.kind == "hello") == broadcast, envelope.sequence > (receivedSequence[from] ?? 0) else { return }
            if receivedSequence.count >= 64 && receivedSequence[from] == nil { return }
            receivedSequence[from] = envelope.sequence
            try await incoming(envelope)
        case "going_away": if !dataOpen { throw PeerPhotosError("Signaling is restarting. Try again in a moment.") }
        default: break
        }
    }
    private func incoming(_ envelope: SignalEnvelope) async throws {
        guard let payload = try JSONSerialization.jsonObject(with: Data(envelope.payload.utf8)) as? [String: Any] else { throw PeerPhotosError("Invalid signal payload") }
        switch envelope.kind {
        case "hello":
            guard let id = payload["deviceId"] as? String, validID(id) else { throw PeerPhotosError("Invalid device ID") }
            if id == device.id || remoteID != nil || localID >= envelope.from { return }
            try setup(remote: envelope.from, session: newID(), caller: true)
            let offer = try await createDescription(offer: true); try await sendSdp("offer", description: offer)
        case "offer":
            if envelope.from >= localID { return }
            if remoteID != nil { if remoteID != envelope.from || sessionID != envelope.session { try await signal("busy", to: envelope.from, session: envelope.session, payload: [:]) }; return }
            try setup(remote: envelope.from, session: envelope.session, caller: false)
            try await remoteDescription(type: .offer, sdp: sdp(payload)); remoteSdpSet = true; try await flushRemoteIce()
            let answer = try await createDescription(offer: false); try await sendSdp("answer", description: answer)
        case "answer":
            guard remoteID == envelope.from, sessionID == envelope.session, initiator, !remoteSdpSet else { return }
            try await remoteDescription(type: .answer, sdp: sdp(payload)); remoteSdpSet = true; try await flushRemoteIce()
        case "ice":
            guard remoteID == envelope.from, sessionID == envelope.session else { return }
            if remoteSdpSet { try await addIce(payload) } else { try check(remoteIce.count < 256); remoteIce.append(payload) }
        case "busy": if remoteID == envelope.from && sessionID == envelope.session && !dataOpen { throw PeerPhotosError("That member is already syncing. Try again when their sync finishes.") }
        default: break
        }
    }
    private func sdp(_ payload: [String: Any]) throws -> String { guard let value = payload["sdp"] as? String, (10...48000).contains(value.utf8.count) else { throw PeerPhotosError("Invalid session description") }; if config.localOnly { try check(value.components(separatedBy: .newlines).filter { $0.hasPrefix("a=candidate:") }.allSatisfy { isLocalIce(String($0.dropFirst(2))) }, "Offline Wi-Fi requires local ICE candidates") }; return value }
    private func setup(remote: String, session: String, caller: Bool) throws {
        try check(reserve(), "Another album is syncing; queued for retry")
        remoteID = remote; sessionID = session; initiator = caller
        progress(config.localOnly ? "Connecting directly over local Wi-Fi…" : config.forceRelay ? "Connecting through TURN…" : "Finding a direct WebRTC path, with TURN fallback…")
        let configuration = RTCConfiguration(); configuration.sdpSemantics = .unifiedPlan; configuration.iceTransportPolicy = config.forceRelay ? .relay : .all
        configuration.iceServers = servers.map { RTCIceServer(urlStrings: $0.urls, username: $0.username, credential: $0.credential) }
        pc = Self.factory.peerConnection(with: configuration, constraints: RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil), delegate: self)
        try check(pc != nil, "This device could not create a WebRTC connection")
        if caller { let options = RTCDataChannelConfiguration(); options.isOrdered = true; guard let channel = pc?.dataChannel(forLabel: "peerphotos-v1", configuration: options) else { throw PeerPhotosError("Could not create data channel") }; attach(channel) }
        after(60) { if !self.dataOpen { self.fail("WebRTC could not connect. Check TURN URLs, username, credential and network, then retry.") } }
    }
    private func createDescription(offer: Bool) async throws -> RTCSessionDescription {
        guard let pc else { throw PeerPhotosError("WebRTC is closed") }
        let description: RTCSessionDescription = try await withCheckedThrowingContinuation { continuation in
            let completion: (RTCSessionDescription?, Error?) -> Void = { value, error in if let error { continuation.resume(throwing: error) } else if let value { continuation.resume(returning: value) } else { continuation.resume(throwing: PeerPhotosError("Could not create WebRTC description")) } }
            let constraints = RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)
            if offer { pc.offer(for: constraints, completionHandler: completion) } else { pc.answer(for: constraints, completionHandler: completion) }
        }
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in pc.setLocalDescription(description) { error in if let error { continuation.resume(throwing: error) } else { continuation.resume() } } }
        return description
    }
    private func sendSdp(_ kind: String, description: RTCSessionDescription) async throws {
        try await signal(kind, to: remoteID!, session: sessionID!, payload: ["sdp": description.sdp]); localSdpSent = true
        for candidate in localIce { try await signal("ice", to: remoteID!, session: sessionID!, payload: candidate) }; localIce = []
    }
    private func remoteDescription(type: RTCSdpType, sdp: String) async throws {
        guard let pc else { throw PeerPhotosError("WebRTC is closed") }
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in pc.setRemoteDescription(RTCSessionDescription(type: type, sdp: sdp)) { error in if let error { continuation.resume(throwing: error) } else { continuation.resume() } } }
    }
    private func addIce(_ value: [String: Any]) async throws {
        guard let candidate = value["candidate"] as? String, !candidate.isEmpty && candidate.utf8.count <= 4096, let index = value["sdpMLineIndex"] as? Int, (0...64).contains(index), let pc else { throw PeerPhotosError("Invalid ICE candidate") }
        if config.localOnly && !isLocalIce(candidate) { return }
        let mid = value["sdpMid"] as? String; try check((mid?.utf16.count ?? 0) <= 64)
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in pc.add(RTCIceCandidate(sdp: candidate, sdpMLineIndex: Int32(index), sdpMid: mid)) { error in if let error { continuation.resume(throwing: error) } else { continuation.resume() } } }
    }
    private func flushRemoteIce() async throws { for candidate in remoteIce { try await addIce(candidate) }; remoteIce = [] }
    private func generated(_ candidate: RTCIceCandidate) async {
        guard !closed, !config.localOnly || isLocalIce(candidate.sdp) else { return }
        let payload: [String: Any] = ["candidate": candidate.sdp, "sdpMid": candidate.sdpMid as Any? ?? NSNull(), "sdpMLineIndex": candidate.sdpMLineIndex]
        do { if localSdpSent { try await signal("ice", to: remoteID!, session: sessionID!, payload: payload) } else { try check(localIce.count < 256); localIce.append(payload) } } catch { fail(error.localizedDescription) }
    }
    private func attach(_ channel: RTCDataChannel) {
        guard !closed, dataChannel == nil, channelGate.claim(channel) else { channel.close(); return }
        dataChannel = channel; channel.delegate = self; channelState(channel)
    }
    private func channelState(_ channel: RTCDataChannel) {
        guard !closed, dataChannel === channel else { return }
        if channel.readyState == .open && !dataOpen {
            dataOpen = true; path = config.forceRelay ? "TURN relay" : "WebRTC"
            readyResult = .success(initiator); ready?.resume(returning: initiator); ready = nil
            pc?.statistics { [weak self] report in Task { @MainActor in self?.updatePath(report) } }
        } else if channel.readyState == .closed { stream.end(); if !dataOpen { fail("WebRTC data channel closed") } }
    }
    private func updatePath(_ report: RTCStatisticsReport) {
        let stats = report.statistics
        let id = stats.values.compactMap { $0.values["selectedCandidatePairId"] as? String }.first
        let pair = id.flatMap { stats[$0] } ?? stats.values.first { $0.type == "candidate-pair" && $0.values["state"] as? String == "succeeded" && ($0.values["nominated"] as? NSNumber)?.boolValue == true }
        guard let pair else { return }
        let local = (pair.values["localCandidateId"] as? String).flatMap { stats[$0] }
        let remote = (pair.values["remoteCandidateId"] as? String).flatMap { stats[$0] }
        path = local?.values["candidateType"] as? String == "relay" || remote?.values["candidateType"] as? String == "relay" ? "TURN relay" : "Direct WebRTC"
    }
    nonisolated func read(_ count: Int) async throws -> Data { try await stream.read(count) }
    nonisolated func write(_ bytes: Data) async throws {
        var offset = 0
        while offset < bytes.count { let end = min(offset + 12000, bytes.count); try await sendFragment(Data(bytes.dropFirst(offset).prefix(end - offset))); offset = end }
    }
    private func sendFragment(_ data: Data) async throws {
        let deadline = Date().addingTimeInterval(60)
        while (dataChannel?.bufferedAmount ?? 0) > 256 * 1024 && !closed { try check(Date() < deadline, "Peer stopped receiving WebRTC data"); try await Task.sleep(nanoseconds: 10_000_000) }
        guard !closed, let channel = dataChannel, channel.readyState == .open, channel.sendData(RTCDataBuffer(data: data, isBinary: true)) else { throw PeerPhotosError("WebRTC data channel closed") }
    }
    func finish() async {
        guard let channel = dataChannel, channel.readyState == .open else { return }
        _ = channel.sendData(RTCDataBuffer(data: Data(rtcFinish.utf8), isBinary: false))
        if finishAcknowledged { return }
        await withCheckedContinuation { continuation in finishWaiter = continuation; after(3) { self.finishWaiter?.resume(); self.finishWaiter = nil } }
    }
    private func text(_ value: String) {
        if value == rtcFinish { if dataChannel?.readyState == .open { _ = dataChannel?.sendData(RTCDataBuffer(data: Data(rtcFinishAck.utf8), isBinary: false)) } }
        else if value == rtcFinishAck { finishAcknowledged = true; finishWaiter?.resume(); finishWaiter = nil }
        else { fail("Unexpected WebRTC control message") }
    }
    private func fail(_ message: String) { guard !closed else { return }; let error = PeerPhotosError(message); readyResult = .failure(error); ready?.resume(throwing: error); ready = nil; stream.end(error); dispose() }
    func close() { stream.abort(); if readyResult == nil { let error = PeerPhotosError("Sync cancelled"); readyResult = .failure(error); ready?.resume(throwing: error); ready = nil }; dispose() }
    private func dispose() {
        guard !closed else { return }; closed = true
        finishWaiter?.resume(); finishWaiter = nil
        reading?.cancel(); sending?.cancel(); deadlines.forEach { $0.cancel() }; deadlines = []
        dataChannel?.delegate = nil; dataChannel?.close(); dataChannel = nil; pc?.delegate = nil; pc?.close(); pc = nil
        socket?.cancel(with: .normalClosure, reason: nil); socket = nil; urlSession?.invalidateAndCancel(); urlSession = nil
    }

    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}
    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    nonisolated func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}
    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) { if newState == .failed { Task { @MainActor in self.fail("WebRTC ICE failed. Check TURN credentials and retry.") } } }
    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}
    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) { Task { @MainActor in await self.generated(candidate) } }
    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}
    nonisolated func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {
        guard channelGate.claim(dataChannel) else { dataChannel.close(); return }
        // Set the delegate before returning to WebRTC so an early binary
        // handshake is buffered even if the main actor is rendering the UI.
        dataChannel.delegate = self
        Task { @MainActor in self.attach(dataChannel) }
    }
    nonisolated func dataChannelDidChangeState(_ dataChannel: RTCDataChannel) { Task { @MainActor in self.channelState(dataChannel) } }
    nonisolated func dataChannel(_ dataChannel: RTCDataChannel, didReceiveMessageWith buffer: RTCDataBuffer) {
        if buffer.isBinary { stream.receive(buffer.data) }
        else { let value = String(data: buffer.data, encoding: .utf8) ?? ""; Task { @MainActor in self.text(value) } }
    }
    private final class ChannelGate: @unchecked Sendable {
        private let lock = NSLock(); private var selected: ObjectIdentifier?
        func claim(_ channel: RTCDataChannel) -> Bool {
            lock.lock(); defer { lock.unlock() }
            guard channel.label == "peerphotos-v1" && channel.isOrdered else { return false }
            let id = ObjectIdentifier(channel)
            if let selected { return selected == id }
            selected = id; return true
        }
    }
}
