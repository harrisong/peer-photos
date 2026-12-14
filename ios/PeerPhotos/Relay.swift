import Foundation

struct RelayConfig: Codable, Equatable {
    var url: String
    var accessToken: String
    func validate() throws {
        try check(url.utf16.count <= 2048 && accessToken.utf16.count >= 16 && accessToken.utf16.count <= 256 && accessToken.unicodeScalars.allSatisfy { $0.value >= 33 && $0.value <= 126 }, "Enter the relay's access token (16–256 characters)")
        guard let endpoint = URLComponents(string: url) else { throw PeerPhotosError("Invalid relay address") }
        try check(endpoint.scheme == "wss" && !(endpoint.host ?? "").isEmpty && endpoint.user == nil && endpoint.password == nil && endpoint.query == nil && endpoint.fragment == nil && endpoint.path == "/ws" && (endpoint.port == nil || (1...65535).contains(endpoint.port!)), "Use a secure relay address such as wss://relay.example.com/ws")
    }
}
private struct RelayJoin: Codable { var type = "join"; var version = 1; var room: String; var deviceId: String }
private struct RelayReply: Codable { var type: String; var role: String? }

enum Relay {
    static func room(_ album: Album) throws -> String {
        PeerPhotosCrypto.hmac(key: try Data(hex: album.secret), data: Data("peerphotos-relay-v1|\(album.id)".utf8)).hex
    }
    static func join(transport: any SyncTransport, album: Album, device: Device, waiting: () -> Void) async throws -> Bool {
        let payload = try JSONEncoder().encode(RelayJoin(room: room(album), deviceId: device.id))
        var count = UInt32(payload.count).bigEndian
        try await transport.write(withUnsafeBytes(of: &count) { Data($0) } + payload)
        func reply() async throws -> RelayReply {
            let header = try await transport.read(4); let size = header.reduce(0) { ($0 << 8) | Int($1) }
            try check(size > 0 && size <= 4096, "Invalid relay response")
            let data = try await transport.read(size)
            return try JSONDecoder().decode(RelayReply.self, from: data)
        }
        var message = try await reply()
        if message.type == "waiting" { waiting(); message = try await reply() }
        try check(message.type == "paired" && ["client", "server"].contains(message.role ?? ""), "Could not pair with another album member")
        return message.role == "client"
    }
}
