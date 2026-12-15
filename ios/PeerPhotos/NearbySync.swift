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
    lazy var automatic = AutomaticSync(library: library, reserve: { [weak self] in guard let self, !self.busy else { return false }; self.busy = true; return true }, release: { [weak self] in self?.busy = false }, progress: { [weak self] in self?.status = $0 })
    private var listener: NWListener?
    private var browser: NWBrowser?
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
            browser.stateUpdateHandler = { [weak self] state in if case .failed(let error) = state { Task { @MainActor in self?.status = "Allow Local Network access in Settings. \(error.localizedDescription)" } } }
            browser.start(queue: queue); self.browser = browser
        } catch { status = error.localizedDescription }
    }
    func stop() { foreground = false; localHost?.stop(); localHost = nil; automatic.stop(); browser?.cancel(); browser = nil; listener?.cancel(); listener = nil; transport?.close(); peers = [] }
    func cancelSync() { automatic.cancelActive(); transport?.close() }
    func connectInternet(albumID: String) {
        guard !busy, let album = library.album(albumID) else { return }
        guard album.trystero != nil || album.webrtc != nil || album.relay != nil else { status = "Set up internet sharing first"; return }
        automatic.retry(albumID)
    }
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
    func connect(_ peer: NearbyPeer, albumID: String) {
        let parameters = NWParameters.tcp; parameters.includePeerToPeer = true
        run(connection: NWConnection(to: peer.endpoint, using: parameters), albumID: albumID)
    }
    private func run(connection: NWConnection, albumID: String?) {
        guard !busy else { connection.cancel(); return }
        busy = true; status = "Connecting directly…"
        let transport = PeerTransport(connection); self.transport = transport
        let library = self.library
        Task.detached { [weak self] in
            do {
                try await transport.start()
                let session = PeerSession(transport: transport, library: library) { text in Task { @MainActor in self?.status = text } }
                if let albumID { try await session.connect(albumID: albumID) } else { try await session.accept() }
            } catch { let message = error.localizedDescription; await MainActor.run { self?.status = "\(message). Reconnect to retry; saved photos are kept." } }
            transport.close()
            await MainActor.run { self?.busy = false; self?.transport = nil }
        }
    }
}
