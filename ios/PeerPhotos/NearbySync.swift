import Foundation
import Network
import Combine

struct NearbyPeer: Identifiable {
    var id: String; var endpoint: NWEndpoint
}
@MainActor final class NearbySync: ObservableObject {
    @Published private(set) var peers: [NearbyPeer] = []
    @Published private(set) var status = "Ready for a direct connection"
    @Published private(set) var busy = false
    private let library: Library
    lazy var automatic = AutomaticSync(library: library, reserve: { [weak self] in guard let self, !self.busy else { return false }; self.busy = true; return true }, release: { [weak self] in self?.busy = false }, progress: { _ in })
    private var listener: NWListener?
    private var browser: NWBrowser?
    private var nearbyWorker: Task<Void, Never>?
    private var transport: PeerTransport?
    private var localHost: LocalSignalingServer?
    private var foreground = false
    private let queue = DispatchQueue(label: "peerphotos.discovery")
    init(library: Library) { self.library = library }
    func start() {
        foreground = true
        Task {
            do { let catalog = library.snapshot; if catalog.internet?.webrtc?.localHostId == catalog.device.id || catalog.albums.values.contains(where: { $0.webrtc?.localHostId == catalog.device.id }) { try library.refreshLocalHost(await localConfiguration()) } }
            catch { status = error.localizedDescription }
            if foreground { automatic.start() }
        }
        guard listener == nil else { return }
        do {
            let parameters = NWParameters.tcp
            parameters.includePeerToPeer = true
            let listener = try NWListener(using: parameters, on: .any)
            let ownName = "PeerPhotos-\(library.snapshot.device.id.prefix(8))"
            listener.service = NWListener.Service(name: ownName, type: "_peerphotos._tcp")
            listener.newConnectionHandler = { [weak self] connection in Task { @MainActor in self?.run(connection: connection, albumID: nil) } }
            listener.stateUpdateHandler = { [weak self] state in if case .failed(let error) = state { Task { @MainActor in self?.status = "Local discovery: \(error.localizedDescription)" } } }
            listener.start(queue: queue); self.listener = listener
            let browser = NWBrowser(for: .bonjour(type: "_peerphotos._tcp", domain: nil), using: parameters)
            browser.browseResultsChangedHandler = { [weak self] results, _ in
                let peers = results.compactMap { result -> NearbyPeer? in
                    if case .service(let name, _, _, _) = result.endpoint, name.hasPrefix("PeerPhotos-"), !name.hasPrefix(ownName) { return NearbyPeer(id: name, endpoint: result.endpoint) }
                    return nil
                }
                Task { @MainActor in self?.peers = peers.sorted { $0.id < $1.id } }
            }
            browser.stateUpdateHandler = { [weak self] state in if case .failed = state { Task { @MainActor in self?.status = "Allow Local Network access in Settings." } } }
            browser.start(queue: queue); self.browser = browser
            nearbyWorker = Task { [weak self] in
                var attempts: [String: TimeInterval] = [:]
                while !Task.isCancelled {
                    self?.scheduleNearbySync(attempts: &attempts)
                    do { try await Task.sleep(for: .milliseconds(Int.random(in: 1000...2500))) } catch { return }
                }
            }
        } catch { status = error.localizedDescription }
    }
    func stop() { nearbyWorker?.cancel(); nearbyWorker = nil; foreground = false; localHost?.stop(); localHost = nil; automatic.stop(); browser?.cancel(); browser = nil; listener?.cancel(); listener = nil; transport?.close(); peers = [] }
    func cancelSync() { automatic.cancelActive(); transport?.close() }
    private func localConfiguration() async throws -> ManagedConfig {
        try check(foreground, "Open PeerPhotos to start local sharing")
        let server = localHost ?? LocalSignalingServer(); localHost = server
        let url = try await server.start()
        try check(foreground && localHost === server, "Local sharing stopped")
        return ManagedConfig(publishableKey: "", signalingUrl: url, localOnly: true, localHostId: library.snapshot.device.id)
    }
    func useLocalWifi(albumID: String?, useForNewAlbums: Bool) async throws {
        let config = try await localConfiguration(); try library.refreshLocalHost(config)
        try library.setManaged(albumID, config: config, useForNewAlbums: useForNewAlbums)
    }
    private func scheduleNearbySync(attempts: inout [String: TimeInterval]) {
        guard foreground, !busy else { return }
        let now = ProcessInfo.processInfo.systemUptime
        let albumIDs = library.snapshot.albums.keys.sorted()
        let candidates = peers.flatMap { peer in
            albumIDs.map { id in (peer: peer, album: id, key: "\(peer.id)/\(id)") }
        }
        let keys = Set(candidates.map { $0.key })
        attempts = attempts.filter { keys.contains($0.key) }
        guard let next = candidates.min(by: { (attempts[$0.key] ?? -.infinity) < (attempts[$1.key] ?? -.infinity) }),
              now - (attempts[next.key] ?? -.infinity) >= 30 else { return }
        attempts[next.key] = now
        connect(next.peer, albumID: next.album)
    }
    private func connect(_ peer: NearbyPeer, albumID: String) {
        let parameters = NWParameters.tcp; parameters.includePeerToPeer = true
        run(connection: NWConnection(to: peer.endpoint, using: parameters), albumID: albumID)
    }
    private func run(connection: NWConnection, albumID: String?) {
        guard foreground, !busy else { connection.cancel(); return }
        busy = true; status = "Connecting directly…"
        if let albumID { automatic.transferPercent(albumID, -1) }
        let transport = PeerTransport(connection); self.transport = transport
        let library = self.library
        Task.detached { [weak self] in
            var syncingAlbum: String?
            do {
                try await transport.start()
                let session = PeerSession(transport: transport, library: library) { text in
                    syncingAlbum = syncingAlbum ?? albumID
                    let id = syncingAlbum
                    Task { @MainActor in self?.status = text; if let id { self?.automatic.reportNearby(id, text) } }
                }
                session.onTransferPercent = { percent in
                    if let id = syncingAlbum ?? albumID { await self?.automatic.transferPercent(id, percent) }
                }
                if let albumID { try await session.connect(albumID: albumID) } else { try await session.accept { syncingAlbum = $0 } }
            } catch {
                let id = syncingAlbum, message = error.localizedDescription
                await MainActor.run {
                    self?.status = "\(message). Will retry automatically."
                    if let id { self?.automatic.reportNearby(id, "Connection interrupted. Will retry automatically.") }
                }
            }
            transport.close()
            await MainActor.run { self?.automatic.endTransfer(); self?.busy = false; self?.transport = nil }
        }
    }
}
