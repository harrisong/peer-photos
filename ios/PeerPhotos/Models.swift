import Foundation

let maxPhotoBytes = 50 * 1024 * 1024
let maxAlbumItems = 2000
let sharedDeleteCapability = "album-purge-v1"
func newID() -> String { UUID().uuidString.lowercased() }
func nowMillis() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
struct PeerPhotosError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}
func check(_ condition: Bool, _ message: String = "Invalid peer data") throws { if !condition { throw PeerPhotosError(message) } }
func validID(_ value: String) -> Bool { value.range(of: "^[a-zA-Z0-9_-]{8,80}$", options: .regularExpression) != nil }
func validHash(_ value: String) -> Bool { value.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil }
extension String {
    // Match Kotlin's UTF-16 wire limits without splitting a Unicode character.
    func limited(_ units: Int) -> String {
        var result = ""; var count = 0
        for character in self {
            let size = String(character).utf16.count
            if count + size > units { break }
            result.append(character); count += size
        }
        return result
    }
}

struct Device: Codable, Equatable { var id = newID(); var name = "My iPhone" }
struct Revision: Codable, Equatable, Comparable {
    var counter: Int64
    var actor: String
    static func < (lhs: Revision, rhs: Revision) -> Bool { lhs.counter == rhs.counter ? lhs.actor < rhs.actor : lhs.counter < rhs.counter }
    func validate() throws { try check(counter >= 0 && counter <= 9_007_199_254_740_990 && validID(actor)) }
}
struct AlbumEntry: Codable, Equatable { var present: Bool; var revision: Revision; var purged = false }
extension AlbumEntry {
    private enum CodingKeys: String, CodingKey { case present, revision, purged }
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        self.init(present: try values.decode(Bool.self, forKey: .present), revision: try values.decode(Revision.self, forKey: .revision), purged: try values.decodeIfPresent(Bool.self, forKey: .purged) ?? false)
    }
}
struct PeerCopy: Codable { var name: String; var lastSeen: Int64 }
struct AlbumState: Codable, Equatable {
    var id: String
    var title: String
    var description: String
    var createdAt: Int64
    var revision: Revision
    var entries: [String: AlbumEntry]
    var activeIDs: Set<String> { Set(entries.filter { $0.value.present && !$0.value.purged }.keys) }
    var purgedIDs: Set<String> { Set(entries.filter { $0.value.purged }.keys) }
    func next(_ actor: String) -> Revision { Revision(counter: max(revision.counter, entries.values.map(\.revision.counter).max() ?? 0) + 1, actor: actor) }
    func validate() throws {
        try check(validID(id) && !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && title.utf16.count <= 120 && description.utf16.count <= 1000 && createdAt > 0)
        try revision.validate(); try check(entries.count <= maxAlbumItems)
        for (id, entry) in entries { try check(validHash(id) && (!entry.purged || !entry.present)); try entry.revision.validate() }
    }
    func merging(_ remote: AlbumState) throws -> AlbumState {
        try validate(); try remote.validate(); try check(id == remote.id)
        var result = revision >= remote.revision ? self : remote
        result.entries = entries
        for (id, entry) in remote.entries {
            let old = result.entries[id]
            if old == nil || (entry.purged && !old!.purged) || (entry.purged == old!.purged && entry.revision > old!.revision) { result.entries[id] = entry }
        }
        try check(result.entries.count <= maxAlbumItems, "Album limit reached (2,000 photo entries)")
        return result
    }
}
struct Album: Codable, Identifiable { var state: AlbumState; var secret: String; var peers: [String: PeerCopy] = [:]; var relay: RelayConfig? = nil; var webrtc: ManagedConfig? = nil; var trystero: TrysteroConfig? = nil; var id: String { state.id } }
struct ConnectionProfile: Codable { var relay: RelayConfig? = nil; var webrtc: ManagedConfig? = nil; var trystero: TrysteroConfig? = nil }
struct PhotoInfo: Codable, Equatable {
    var id: String; var fileName: String; var mimeType: String
    var width: Int; var height: Int; var size: Int; var takenAt: Int64; var caption: String
    var isVideo: Bool { mimeType.hasPrefix("video/") }
    func validate() throws {
        try check(validHash(id) && !fileName.isEmpty && fileName.utf16.count <= 240 && caption.utf16.count <= 1000)
        try check(["image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/gif", "image/avif", "video/mp4", "video/quicktime", "video/webm", "video/3gpp", "video/x-matroska", "video/x-m4v"].contains(mimeType))
        try check(width > 0 && width <= 100000 && height > 0 && height <= 100000 && size > 0 && size <= maxPhotoBytes && takenAt >= 0 && takenAt <= 8_640_000_000_000_000)
    }
}
struct Photo: Codable, Identifiable {
    var info: PhotoInfo; var importedAt: Int64; var favorite = false; var archived = false; var trashedAt: Int64? = nil; var copies: [String: PeerCopy] = [:]
    var sharedWith: Set<String>? = nil; var retained: Bool? = nil
    var insights: MediaInsights? = nil
    var faceIndex: FaceIndex? = nil
    var deviceAssetID: String? = nil
    var semanticTags: SemanticTags? = nil
    var id: String { info.id }
}
struct GeoPoint: Codable, Equatable {
    var latitude: Double; var longitude: Double; var altitude: Double? = nil
    var valid: Bool { latitude.isFinite && longitude.isFinite && (-90...90).contains(latitude) && (-180...180).contains(longitude) && (altitude?.isFinite ?? true) }
}
struct FaceBox: Codable, Equatable {
    var x: Double; var y: Double; var width: Double; var height: Double
    var valid: Bool { [x, y, width, height].allSatisfy(\.isFinite) && x >= 0 && y >= 0 && width > 0 && height > 0 && x + width <= 1.000001 && y + height <= 1.000001 }
}
struct SemanticTags: Codable { var objects: [String]; var nearbyCity: String? = nil }
struct MediaInsights: Codable { var version = 1; var location: GeoPoint? = nil; var faces: [FaceBox] = []; var error: String? = nil }
struct Catalog: Codable { var version = 4; var device = Device(); var albums: [String: Album] = [:]; var photos: [String: Photo] = [:]; var internet: ConnectionProfile? = nil; var pendingPurges: Set<String>? = nil; var people: [String: Person]? = nil; var peopleDeduplicated: Bool? = nil; var placeNames: [String: String]? = nil }
struct Invitation: Codable { var version = 1; var album: AlbumState; var secret: String; var relay: RelayConfig? = nil; var webrtc: ManagedConfig? = nil; var trystero: TrysteroConfig? = nil }
struct Inventory: Codable {
    var device: Device; var album: AlbumState; var photos: [PhotoInfo]
    var capabilities: [String]? = nil
    func validate() throws {
        try check(validID(device.id) && !device.name.isEmpty && device.name.utf16.count <= 80)
        try album.validate(); try check(photos.count <= maxAlbumItems && Set(photos.map(\.id)).count == photos.count)
        try check((capabilities?.count ?? 0) <= 16 && (capabilities ?? []).allSatisfy { $0.utf16.count <= 64 })
        for photo in photos { try photo.validate(); try check(album.activeIDs.contains(photo.id), "Photo outside shared album") }
    }
}
struct Message: Codable { var type: String; var inventory: Inventory? = nil; var id: String? = nil }

enum Invites {
    static func webLink(_ album: Album) throws -> URL { URL(string: "https://harrisonng.dev/peer-photos/join/#invite=" + (try create(album)).absoluteString.components(separatedBy: "invite=")[1])! }
    static func create(_ album: Album) throws -> URL {
        var header = album.state; header.entries = [:]
        let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys]
        let encoded = try encoder.encode(Invitation(version: album.trystero != nil ? 4 : album.webrtc?.localOnly == true ? 3 : album.webrtc == nil ? 1 : 2, album: header, secret: album.secret, relay: album.relay, webrtc: album.webrtc, trystero: album.trystero)).base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        return URL(string: "peerphotos://join?invite=\(encoded)")!
    }
    static func parse(_ text: String) throws -> Invitation {
        try check(text.count <= 48000, "Invitation is too long")
        guard let url = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)) else { throw PeerPhotosError("Invalid album link") }
        try check((url.scheme == "peerphotos" && url.host == "join") || url.scheme == "https", "Not a PeerPhotos album link")
        let items = url.scheme == "https" ? URLComponents(string: "https://local/?\(url.fragment ?? "")")?.queryItems : url.queryItems
        guard let code = items?.first(where: { $0.name == "invite" })?.value, code.range(of: "^[A-Za-z0-9_-]+$", options: .regularExpression) != nil else { throw PeerPhotosError("Missing album invitation") }
        var base64 = code.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        base64 += String(repeating: "=", count: (4 - base64.count % 4) % 4)
        guard let data = Data(base64Encoded: base64) else { throw PeerPhotosError("Invalid album link") }
        let invitation = try JSONDecoder().decode(Invitation.self, from: data)
        try check((1...4).contains(invitation.version) && (2...3).contains(invitation.version) == (invitation.webrtc != nil) && (invitation.version == 3) == (invitation.webrtc?.localOnly == true) && (invitation.version == 4) == (invitation.trystero != nil), "Update PeerPhotos to open this invitation")
        try invitation.album.validate(); try check(invitation.album.entries.isEmpty && validHash(invitation.secret))
        try invitation.relay?.validate()
        try invitation.webrtc?.validate()
        try invitation.trystero?.validate()
        try check([invitation.webrtc != nil, invitation.relay != nil, invitation.trystero != nil].filter { $0 }.count <= 1, "Choose one internet connection method per album")
        return invitation
    }
}
