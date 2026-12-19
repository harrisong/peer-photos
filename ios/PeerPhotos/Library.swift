import Foundation
import Combine
import ImageIO
import UniformTypeIdentifiers
import UIKit
import AVFoundation
import Photos

final class Library: ObservableObject, SyncRepository, @unchecked Sendable {
    @Published private(set) var catalog: Catalog
    private var current: Catalog
    private let lock = NSRecursiveLock()
    let directory: URL
    private let catalogURL: URL
    init(storageDirectory: URL? = nil) throws {
        var folder = try storageDirectory ?? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true).appendingPathComponent("PeerPhotos", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var values = URLResourceValues(); values.isExcludedFromBackup = true; try folder.setResourceValues(values)
        directory = folder; catalogURL = folder.appendingPathComponent("catalog.json")
        var initial = FileManager.default.fileExists(atPath: catalogURL.path) ? try JSONDecoder().decode(Catalog.self, from: Data(contentsOf: catalogURL)) : Catalog()
        try check((1...4).contains(initial.version), "Update PeerPhotos to open your library")
        let migrate = initial.version < 4 || initial.photos.values.contains { $0.sharedWith == nil }
        if initial.version < 3 {
            for id in initial.albums.keys { if var album = initial.albums[id], album.trystero == nil, album.relay == nil, album.webrtc?.localOnly != true {
                album.trystero = trysteroFrom(album.webrtc); album.webrtc = nil; initial.albums[id] = album
            } }
            if initial.internet?.webrtc?.localOnly == false { initial.internet = ConnectionProfile(trystero: trysteroFrom(initial.internet?.webrtc)) }
        }
        initial.version = 4
        for id in initial.photos.keys where initial.photos[id]?.sharedWith == nil {
            initial.photos[id]?.sharedWith = Set(initial.albums.values.filter { $0.state.entries[id] != nil }.map(\.id))
            initial.photos[id]?.retained = !initial.albums.values.contains { $0.state.activeIDs.contains(id) }
        }
        current = initial; catalog = initial
        if migrate || !FileManager.default.fileExists(atPath: catalogURL.path) { try JSONEncoder().encode(initial).write(to: catalogURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
        try? drainPurges()
    }
    var snapshot: Catalog { lock.lock(); defer { lock.unlock() }; return current }
    func edit(_ change: (inout Catalog) throws -> Void) throws {
        lock.lock(); defer { lock.unlock() }
        var draft = current; try change(&draft); People.prune(&draft)
        try JSONEncoder().encode(draft).write(to: catalogURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        current = draft
        DispatchQueue.main.async { self.catalog = draft }
    }
    func original(_ id: String) -> URL { precondition(validHash(id)); return directory.appendingPathComponent("\(id).original") }
    func thumbnail(_ id: String) -> URL { let url = directory.appendingPathComponent("\(id).jpg"); return FileManager.default.fileExists(atPath: url.path) ? url : original(id) }
    func album(_ id: String) -> Album? { snapshot.albums[id] }
    func hasPhoto(_ id: String) -> Bool { snapshot.photos[id] != nil && FileManager.default.fileExists(atPath: original(id).path) }
    func hasSharedPhoto(_ albumID: String, id: String) -> Bool { snapshot.photos[id]?.sharedWith?.contains(albumID) == true && hasPhoto(id) }
    func readPhoto(_ id: String) throws -> Data { try Data(contentsOf: original(id)) }
    func inventory(_ albumID: String) throws -> Inventory {
        let state = snapshot
        guard let album = state.albums[albumID] else { throw PeerPhotosError("Join this album first") }
        return Inventory(device: state.device, album: album.state, photos: album.state.activeIDs.compactMap { state.photos[$0] }.filter { $0.sharedWith?.contains(albumID) == true && $0.trashedAt == nil && FileManager.default.fileExists(atPath: original($0.id).path) }.map(\.info), capabilities: [sharedDeleteCapability])
    }
    func mergeInventory(_ inventory: Inventory) throws -> AlbumState {
        lock.lock(); defer { lock.unlock() }
        try inventory.validate()
        var merged = inventory.album
        try edit { state in
            guard var local = state.albums[inventory.album.id] else { throw PeerPhotosError("Join this album first") }
            merged = try local.state.merging(inventory.album)
            let newly = merged.purgedIDs.subtracting(local.state.purgedIDs); local.state = merged
            local.peers[inventory.device.id] = PeerCopy(name: inventory.device.name, lastSeen: nowMillis())
            state.albums[local.id] = local
            applyPurges(&state, albumID: local.id, ids: newly, requestedHere: false)
        }
        try drainPurges()
        return merged
    }
    func recordCopy(_ id: String, peer: Device) throws { try recordCopies([id], peer: peer) }
    func recordCopies(_ ids: [String], peer: Device) throws {
        let copy = PeerCopy(name: peer.name, lastSeen: nowMillis())
        try edit { state in for id in ids { state.photos[id]?.copies[peer.id] = copy } }
    }
    func savePhoto(_ info: PhotoInfo, bytes: Data, peer: Device) throws { try storePhoto(info, bytes: bytes, peer: peer, albumID: nil) }
    func saveSharedPhoto(_ albumID: String, info: PhotoInfo, bytes: Data, peer: Device) throws { try storePhoto(info, bytes: bytes, peer: peer, albumID: albumID) }
    private func storePhoto(_ info: PhotoInfo, bytes: Data, peer: Device, albumID: String?) throws {
        lock.lock(); defer { lock.unlock() }
        if let albumID { try check(current.albums[albumID] != nil && current.albums[albumID]?.state.entries[info.id]?.purged != true, "This item was deleted from the shared album") }
        try info.validate(); try check(bytes.count == info.size && PeerPhotosCrypto.hash(bytes) == info.id, "Photo integrity check failed")
        if !FileManager.default.fileExists(atPath: original(info.id).path) { try bytes.write(to: original(info.id), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
        makeThumbnail(info.id, bytes: bytes, video: info.isVideo)
        try edit { state in
            var photo = state.photos[info.id] ?? Photo(info: info, importedAt: nowMillis(), sharedWith: [], retained: false)
            if peer.id != state.device.id { photo.copies[peer.id] = PeerCopy(name: peer.name, lastSeen: nowMillis()) }
            photo.sharedWith = (photo.sharedWith ?? []).union(albumID.map { [$0] } ?? [])
            photo.retained = photo.retained == true || albumID == nil
            state.photos[info.id] = photo
            state.pendingPurges?.remove(info.id)
        }
    }
    func createAlbum(_ title: String, ids: Set<String> = []) throws -> String {
        let id = newID(); let secret = try PeerPhotosCrypto.randomHex()
        try check(!title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, "Give your album a name")
        try edit { state in
            state.albums[id] = Album(state: AlbumState(id: id, title: title.limited(120), description: "", createdAt: nowMillis(), revision: Revision(counter: 1, actor: state.device.id), entries: [:]), secret: secret, relay: state.internet?.relay, webrtc: state.internet?.webrtc, trystero: state.internet?.trystero ?? (state.internet?.relay == nil && state.internet?.webrtc == nil ? TrysteroConfig() : nil))
            if !ids.isEmpty { try setMembership(&state, albumID: id, ids: ids, present: true) }
        }
        return id
    }
    func join(_ invite: Invitation) throws -> String {
        try edit { state in
            if var existing = state.albums[invite.album.id] {
                try check(existing.secret == invite.secret, "Invitation does not match this album")
                existing.relay = invite.webrtc != nil || invite.trystero != nil ? nil : invite.relay ?? existing.relay
                existing.webrtc = invite.relay != nil || invite.trystero != nil ? nil : invite.webrtc ?? existing.webrtc
                existing.trystero = invite.webrtc != nil || invite.relay != nil ? nil : invite.trystero ?? existing.trystero
                state.albums[invite.album.id] = existing
            } else { state.albums[invite.album.id] = Album(state: invite.album, secret: invite.secret, relay: invite.relay, webrtc: invite.webrtc, trystero: invite.trystero ?? (invite.relay == nil && invite.webrtc == nil ? TrysteroConfig() : nil)) }
        }
        return invite.album.id
    }
    func setRelay(_ albumID: String?, relay: RelayConfig?, useForNewAlbums: Bool = false) throws {
        try relay?.validate()
        try edit { state in
            if let albumID { state.albums[albumID]?.relay = relay; state.albums[albumID]?.webrtc = nil; state.albums[albumID]?.trystero = nil }
            if albumID == nil || useForNewAlbums { state.internet = relay.map { ConnectionProfile(relay: $0) } }
        }
    }
    func setManaged(_ albumID: String?, config: ManagedConfig, useForNewAlbums: Bool = false) throws {
        try config.validate()
        try edit { state in
            if let albumID { state.albums[albumID]?.webrtc = config; state.albums[albumID]?.relay = nil; state.albums[albumID]?.trystero = nil }
            if albumID == nil || useForNewAlbums { state.internet = ConnectionProfile(webrtc: config) }
        }
    }
    func changeMembership(_ albumID: String, ids: Set<String>, present: Bool) throws {
        try edit { state in try setMembership(&state, albumID: albumID, ids: ids, present: present) }
    }
    private func setMembership(_ state: inout Catalog, albumID: String, ids: Set<String>, present: Bool) throws {
        guard var album = state.albums[albumID] else { throw PeerPhotosError("Album not found") }
        try check(!present || ids.allSatisfy { album.state.entries[$0]?.purged != true }, "This original was deleted for everyone and cannot be re-added to this album")
        let revision = album.state.next(state.device.id)
        for id in ids {
            if album.state.entries[id]?.purged != true { album.state.entries[id] = AlbumEntry(present: present, revision: revision) }
            if var photo = state.photos[id] { photo.sharedWith = (photo.sharedWith ?? []).union([albumID]); photo.retained = photo.retained == true || !present; state.photos[id] = photo }
        }
        try check(album.state.entries.count <= maxAlbumItems, "An album can hold 2,000 photo entries in this release")
        state.albums[albumID] = album
    }
    func setTrystero(_ albumID: String?, config: TrysteroConfig, useForNewAlbums: Bool = false) throws {
        try config.validate()
        try edit { state in
            if let albumID { state.albums[albumID]?.trystero = config; state.albums[albumID]?.relay = nil; state.albums[albumID]?.webrtc = nil }
            if albumID == nil || useForNewAlbums { state.internet = ConnectionProfile(trystero: config) }
        }
    }
    func renameAlbum(_ id: String, title: String) throws {
        try check(!title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        try edit { state in guard var album = state.albums[id] else { return }; album.state.title = title.limited(120); album.state.revision = album.state.next(state.device.id); state.albums[id] = album }
    }
    func deleteAlbum(_ id: String) throws { try edit { state in
        state.albums.removeValue(forKey: id)
        for photoID in state.photos.keys where state.photos[photoID]?.sharedWith?.contains(id) == true { state.photos[photoID]?.retained = true }
    } }
    func deleteForEveryone(_ albumID: String, ids: Set<String>) throws {
        lock.lock(); defer { lock.unlock() }
        try edit { state in
            guard var album = state.albums[albumID] else { throw PeerPhotosError("Album not found") }
            try check(!ids.isEmpty && ids.allSatisfy { album.state.entries[$0] != nil })
            let newly = ids.subtracting(album.state.purgedIDs); let revision = album.state.next(state.device.id); try revision.validate()
            for id in newly { album.state.entries[id] = AlbumEntry(present: false, revision: revision, purged: true) }
            state.albums[albumID] = album; applyPurges(&state, albumID: albumID, ids: newly, requestedHere: true)
        }
        try drainPurges()
    }
    private func applyPurges(_ state: inout Catalog, albumID: String, ids: Set<String>, requestedHere: Bool) {
        let used = Set(state.albums.values.flatMap { $0.state.activeIDs })
        for id in ids { if let photo = state.photos[id], !used.contains(id), photo.sharedWith?.contains(albumID) == true, requestedHere || photo.retained != true {
            state.photos.removeValue(forKey: id); state.pendingPurges = (state.pendingPurges ?? []).union([id])
        } }
    }
    private func drainPurges() throws {
        lock.lock(); defer { lock.unlock() }
        var done = Set<String>()
        for id in current.pendingPurges ?? [] {
            try check(validHash(id))
            if current.photos[id] != nil { done.insert(id); continue }
            do {
                for file in [original(id), directory.appendingPathComponent("\(id).jpg")] where FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
                done.insert(id)
            } catch { /* Keep the journal entry for the next sync/startup. */ }
        }
        if !done.isEmpty { try edit { $0.pendingPurges = ($0.pendingPurges ?? []).subtracting(done) } }
        try check(current.pendingPurges?.isEmpty != false, "Original deletion is pending; check device storage and retry sync")
    }
    func refreshLocalHost(_ config: ManagedConfig) throws {
        try config.validate(); try check(config.localOnly && config.localHostId == snapshot.device.id)
        let old = snapshot
        guard old.albums.values.contains(where: { $0.webrtc?.localHostId == config.localHostId && $0.webrtc != config }) || (old.internet?.webrtc?.localHostId == config.localHostId && old.internet?.webrtc != config) else { return }
        try edit { catalog in
            for id in catalog.albums.keys where catalog.albums[id]?.webrtc?.localHostId == config.localHostId { catalog.albums[id]?.webrtc = config }
            if catalog.internet?.webrtc?.localHostId == config.localHostId { catalog.internet = ConnectionProfile(webrtc: config) }
        }
    }
    func changePhoto(_ id: String, change: (inout Photo) -> Void) throws { try edit { state in guard var photo = state.photos[id] else { return }; change(&photo); state.photos[id] = photo } }
    func prepareFaces(_ id: String) throws { try edit { People.prepare(&$0, photoID: id) } }
    func applyFaceEmbeddings(_ id: String, generation: String, descriptors: [String: String], error: String?) throws { try edit { People.apply(&$0, photoID: id, generation: generation, descriptors: descriptors, error: error) } }
    func renamePerson(_ id: String, name: String) throws { try edit { try People.rename(&$0, personID: id, name: name) } }
    func assignFace(_ photoID: String, faceID: String, personID: String?, name: String = "") throws { try edit { try People.assign(&$0, photoID: photoID, faceID: faceID, personID: personID, name: name) } }
    func mergePeople(_ source: String, target: String) throws { try edit { try People.merge(&$0, source: source, target: target) } }
    func retryFaces(_ id: String) throws { try edit { People.retry(&$0, photoID: id) } }
    func deletePhoto(_ id: String) throws {
        lock.lock(); defer { lock.unlock() }
        try edit { $0.photos.removeValue(forKey: id) }
        if FileManager.default.fileExists(atPath: original(id).path) { try FileManager.default.removeItem(at: original(id)) }
        try? FileManager.default.removeItem(at: directory.appendingPathComponent("\(id).jpg"))
    }
    private func timestamp(_ date: Date?) -> Int64? {
        guard let milliseconds = date.map({ $0.timeIntervalSince1970 * 1000 }), milliseconds.isFinite,
              (0...8_640_000_000_000_000).contains(milliseconds) else { return nil }
        return Int64(milliseconds.rounded())
    }

    func repairGalleryDates() throws {
        let linked = Set(snapshot.photos.values.compactMap(\.deviceAssetID))
        guard !linked.isEmpty else { return }
        var dates: [String: Int64] = [:]
        let assets = PHAsset.fetchAssets(withLocalIdentifiers: Array(linked), options: nil)
        assets.enumerateObjects { asset, _, _ in dates[asset.localIdentifier] = self.timestamp(asset.creationDate) }
        guard snapshot.photos.values.contains(where: { photo in photo.deviceAssetID.flatMap { dates[$0] }.map { $0 != photo.info.takenAt } == true }) else { return }
        try edit { state in
            for (id, photo) in state.photos {
                if let assetID = photo.deviceAssetID, let date = dates[assetID] { state.photos[id]?.info.takenAt = date }
            }
        }
    }

    func importPhoto(bytes: Data, fileName: String, albumID: String?, mimeTypeHint: String? = nil, deviceAssetID: String? = nil, galleryDate: Date? = nil) throws {
        let galleryTime = timestamp(galleryDate ?? deviceAssetID.flatMap { id -> Date? in
            let access = PHPhotoLibrary.authorizationStatus(for: .readWrite)
            guard access == .authorized || access == .limited else { return nil }
            return PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).firstObject?.creationDate
        })
        try check(bytes.count <= maxPhotoBytes, "This file exceeds 50 MB")
        let videoTypes = ["mp4": "video/mp4", "mov": "video/quicktime", "webm": "video/webm", "3gp": "video/3gpp", "mkv": "video/x-matroska", "m4v": "video/x-m4v"]
        if let mime = mimeTypeHint.flatMap({ $0.hasPrefix("video/") ? $0 : nil }) ?? videoTypes[(fileName as NSString).pathExtension.lowercased()] {
            let temporary = FileManager.default.temporaryDirectory.appendingPathComponent(newID()).appendingPathExtension((fileName as NSString).pathExtension)
            try bytes.write(to: temporary); defer { try? FileManager.default.removeItem(at: temporary) }
            let asset = AVURLAsset(url: temporary)
            guard let track = asset.tracks(withMediaType: .video).first else { throw PeerPhotosError("This device could not read the video") }
            let size = track.naturalSize.applying(track.preferredTransform)
            try check(size.width.isFinite && size.height.isFinite && (1...100000).contains(abs(size.width)) && (1...100000).contains(abs(size.height)), "Invalid video dimensions")
            let takenAt = galleryTime ?? timestamp(asset.creationDate?.dateValue) ?? nowMillis()
            let info = PhotoInfo(id: PeerPhotosCrypto.hash(bytes), fileName: fileName.limited(240), mimeType: mime, width: Int(abs(size.width)), height: Int(abs(size.height)), size: bytes.count, takenAt: takenAt, caption: "")
            try storePhoto(info, bytes: bytes, peer: snapshot.device, albumID: albumID); try changePhoto(info.id) { $0.trashedAt = nil; $0.deviceAssetID = deviceAssetID ?? $0.deviceAssetID; if let galleryTime { $0.info.takenAt = galleryTime } }
            if let albumID { try changeMembership(albumID, ids: [info.id], present: true) }
            return
        }
        guard let source = CGImageSourceCreateWithData(bytes as CFData, nil), let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any], let type = CGImageSourceGetType(source) as String? else { throw PeerPhotosError("This image format is not supported") }
        let width = properties[kCGImagePropertyPixelWidth] as? Int ?? 0; let height = properties[kCGImagePropertyPixelHeight] as? Int ?? 0
        let exif = properties[kCGImagePropertyExifDictionary] as? [CFString: Any]
        let formatter = DateFormatter(); formatter.dateFormat = "yyyy:MM:dd HH:mm:ss"; formatter.locale = Locale(identifier: "en_US_POSIX")
        let date = [kCGImagePropertyExifDateTimeOriginal, kCGImagePropertyExifDateTimeDigitized]
            .compactMap { (exif?[$0] as? String).flatMap { formatter.date(from: $0) } }.first
        let mime = UTType(type)?.preferredMIMEType ?? "image/jpeg"
        let takenAt = galleryTime ?? timestamp(date) ?? nowMillis()
        let info = PhotoInfo(id: PeerPhotosCrypto.hash(bytes), fileName: fileName.limited(240), mimeType: mime, width: width, height: height, size: bytes.count, takenAt: takenAt, caption: "")
        try storePhoto(info, bytes: bytes, peer: snapshot.device, albumID: albumID)
        try changePhoto(info.id) { $0.trashedAt = nil; $0.deviceAssetID = deviceAssetID ?? $0.deviceAssetID; if let galleryTime { $0.info.takenAt = galleryTime } }
        if let albumID { try changeMembership(albumID, ids: [info.id], present: true) }
    }
    private func makeThumbnail(_ id: String, bytes: Data, video: Bool) {
        let url = directory.appendingPathComponent("\(id).jpg")
        if video {
            guard !FileManager.default.fileExists(atPath: url.path) else { return }
            let generator = AVAssetImageGenerator(asset: AVURLAsset(url: original(id))); generator.appliesPreferredTrackTransform = true; generator.maximumSize = CGSize(width: 500, height: 500)
            if let image = try? generator.copyCGImage(at: .zero, actualTime: nil), let data = UIImage(cgImage: image).jpegData(compressionQuality: 0.8) { try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
            return
        }
        guard !FileManager.default.fileExists(atPath: url.path), let source = CGImageSourceCreateWithData(bytes as CFData, nil), let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 500, kCGImageSourceCreateThumbnailWithTransform: true] as CFDictionary), let data = UIImage(cgImage: image).jpegData(compressionQuality: 0.8) else { return }
        try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
    func export(_ photo: Photo) throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("PeerPhotosExports", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let ext = UTType(mimeType: photo.info.mimeType)?.preferredFilenameExtension ?? "jpg"
        let url = folder.appendingPathComponent("\(photo.id.prefix(12)).\(ext)")
        if !FileManager.default.fileExists(atPath: url.path) { try FileManager.default.copyItem(at: original(photo.id), to: url) }
        return url
    }
}
