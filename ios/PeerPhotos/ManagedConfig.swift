import Foundation

struct IceServer: Codable, Equatable {
    var urls: [String]
    var username: String? = nil
    var credential: String? = nil
    var hasTurn: Bool { urls.contains { $0.hasPrefix("turn:") || $0.hasPrefix("turns:") } }
    func validate() throws {
        try check((1...8).contains(urls.count), "Each ICE server needs 1–8 URLs")
        for url in urls {
            try check(url.utf16.count <= 2048 && url.range(of: "^(stun|stuns|turn|turns):([A-Za-z0-9.-]+|\\[[0-9A-Fa-f:.]+\\])(:[0-9]{1,5})?(\\?transport=(udp|tcp))?$", options: .regularExpression) != nil, "Use stun:, turn:, or turns: URLs")
            let authority = String(url.dropFirst(url.firstIndex(of: ":")!.utf16Offset(in: url) + 1)).components(separatedBy: "?")[0]
            let port = authority.hasPrefix("[") ? authority.components(separatedBy: "]").last!.replacingOccurrences(of: ":", with: "") : authority.contains(":") ? authority.components(separatedBy: ":").last! : ""
            try check(port.isEmpty || (1...65535).contains(Int(port) ?? 0), "Invalid ICE server port")
        }
        try check((username?.utf16.count ?? 0) <= 256 && (credential?.utf16.count ?? 0) <= 512)
        try check((username ?? "").unicodeScalars.allSatisfy { $0.value >= 32 } && (credential ?? "").unicodeScalars.allSatisfy { $0.value >= 32 })
        if hasTurn { try check(!(username ?? "").isEmpty && !(credential ?? "").isEmpty, "TURN URLs need a username and credential") }
    }
}
extension ManagedConfig {
    private enum CodingKeys: String, CodingKey { case publishableKey, iceServers, signalingUrl, channelPrefix, forceRelay }
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        self.init(publishableKey: try values.decode(String.self, forKey: .publishableKey), iceServers: try values.decodeIfPresent([IceServer].self, forKey: .iceServers) ?? [], signalingUrl: try values.decodeIfPresent(String.self, forKey: .signalingUrl) ?? "wss://rms.metered.ca/v1", channelPrefix: try values.decodeIfPresent(String.self, forKey: .channelPrefix) ?? "peerphotos-", forceRelay: try values.decodeIfPresent(Bool.self, forKey: .forceRelay) ?? false)
    }
}
struct ManagedConfig: Codable, Equatable {
    var publishableKey: String
    var iceServers: [IceServer] = []
    var signalingUrl = "wss://rms.metered.ca/v1"
    var channelPrefix = "peerphotos-"
    var forceRelay = false
    func validate() throws {
        try check(publishableKey.range(of: "^pk_live_[A-Za-z0-9_-]{8,256}$", options: .regularExpression) != nil, "Use a Metered Realtime publishable key (pk_live_), not a TURN API key or secret key")
        guard let url = URLComponents(string: signalingUrl) else { throw PeerPhotosError("Invalid signaling URL") }
        try check(signalingUrl.utf16.count <= 2048 && url.scheme == "wss" && !(url.host ?? "").isEmpty && url.user == nil && url.password == nil && url.query == nil && url.fragment == nil && url.path == "/v1" && (url.port == nil || (1...65535).contains(url.port!)), "Use a secure signaling URL ending in /v1")
        try check(channelPrefix.range(of: "^[A-Za-z0-9_./-]{1,80}$", options: .regularExpression) != nil, "Invalid channel prefix")
        try check(iceServers.count <= 16); try iceServers.forEach { try $0.validate() }
    }
    func resolvedIce(_ welcome: [String: Any]) throws -> [IceServer] {
        let servers = iceServers.isEmpty ? try parseIceServers((welcome["metadata"] as? [String: Any])?["iceServers"]) : iceServers
        try check(servers.contains(where: \.hasTurn), "No TURN credentials were supplied. Paste the provider ICE JSON or enable automatic TURN for your Metered account.")
        return servers
    }
}
func parseIceServers(_ text: String) throws -> [IceServer] {
    if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return [] }
    try check(text.utf16.count <= 24000, "ICE configuration is too large")
    return try parseIceServers(JSONSerialization.jsonObject(with: Data(text.utf8)))
}
func parseIceServers(_ raw: Any?) throws -> [IceServer] {
    guard let raw, !(raw is NSNull) else { return [] }
    let value = (raw as? [String: Any])?["iceServers"] ?? raw
    let entries = value as? [Any] ?? [value]
    try check(entries.count <= 16)
    return try entries.map { entry in
        guard let data = entry as? [String: Any] else { throw PeerPhotosError("Paste the provider ICE object or array") }
        let urls: [String]
        if let single = data["urls"] as? String { urls = [single] }
        else if let multiple = data["urls"] as? [String] { urls = multiple }
        else { throw PeerPhotosError("Each ICE server needs urls") }
        let result = IceServer(urls: urls, username: data["username"] as? String, credential: data["credential"] as? String)
        try result.validate(); return result
    }
}

struct SignalEnvelope: Codable {
    var version = 1; var channel: String; var from: String; var to: String
    var session: String; var kind: String; var sequence: Int64; var payload: String; var mac = ""
}
enum SignalCodec {
    static func channel(_ album: Album, prefix: String) throws -> String { prefix + PeerPhotosCrypto.hmac(key: try Data(hex: album.secret), data: Data("peerphotos-webrtc-room-v1|\(album.id)".utf8)).hex }
    static func signingBytes(_ signal: SignalEnvelope) -> Data {
        let fields = [signal.channel, signal.from, signal.to, signal.session, signal.kind, String(signal.sequence), signal.payload]
        var result = Data("peerphotos-signal-v1\n".utf8)
        for field in fields { let bytes = Data(field.utf8); result.append(Data("\(bytes.count):".utf8)); result.append(bytes) }
        return result
    }
    static func sign(_ signal: SignalEnvelope, secret: String) throws -> SignalEnvelope { var result = signal; result.mac = PeerPhotosCrypto.hmac(key: try Data(hex: secret), data: signingBytes(signal)).hex; return result }
    static func verify(_ signal: SignalEnvelope, secret: String, channel: String, sender: String, recipient: String) -> Bool {
        guard signal.version == 1, signal.channel == channel, signal.from == sender, validPeerID(sender), signal.to == recipient || (signal.kind == "hello" && signal.to == "*"), validID(signal.session), (1...9_007_199_254_740_990).contains(signal.sequence), ["hello", "offer", "answer", "ice", "busy"].contains(signal.kind), signal.payload.utf8.count <= 48000, validHash(signal.mac), let key = try? Data(hex: secret) else { return false }
        return PeerPhotosCrypto.equalHex(signal.mac, PeerPhotosCrypto.hmac(key: key, data: signingBytes(signal)).hex)
    }
    static func validPeerID(_ id: String) -> Bool { id.range(of: "^[!-~]{1,128}$", options: .regularExpression) != nil }
}
