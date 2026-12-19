import Foundation
import Combine

@MainActor final class AutomaticSync: ObservableObject {
    @Published private(set) var states: [String: String] = [:]
    @Published private(set) var transfer: (albumID: String, percent: Int)?
    func transferPercent(_ id: String, _ percent: Int) { transfer = (id, percent) }
    func endTransfer() { transfer = nil }
    private final class Worker {
        let config: Data
        var content = Data(); var next = Date.distantPast; var stopped = false; var reserved = false
        var task: Task<Void, Never>?; var close: (() -> Void)?
        init(config: Data) { self.config = config }
    }
    private let library: Library
    private let trystero = TrysteroRuntime()
    private let reserve: () -> Bool; private let release: () -> Void; private let progress: (String) -> Void
    private var workers: [String: Worker] = [:]
    private var monitor: Task<Void, Never>?
    private(set) var activeAlbum: String?
    init(library: Library, reserve: @escaping () -> Bool, release: @escaping () -> Void, progress: @escaping (String) -> Void) {
        self.library = library; self.reserve = reserve; self.release = release; self.progress = progress
    }
    func start() {
        trystero.resume()
        guard monitor == nil else { return }
        monitor = Task { [weak self] in while !Task.isCancelled { self?.reconcile(); do { try await Task.sleep(nanoseconds: 1_000_000_000) } catch { break } } }
    }
    func stop() {
        monitor?.cancel(); monitor = nil
        for worker in workers.values { worker.stopped = true; worker.close?(); worker.task?.cancel() }
        workers = [:]
        trystero.close()
    }
    func reportNearby(_ id: String, _ text: String) { states[id] = text }
    func retry(_ id: String) { workers[id]?.next = .distantPast; start() }
    func cancelActive() { if let id = activeAlbum { workers[id]?.close?() } }
    private func configuration(_ album: Album) -> Data { let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys]; return (try? encoder.encode(ConnectionProfile(relay: album.relay, webrtc: album.webrtc, trystero: album.trystero))) ?? Data() }
    private func reconcile() {
        let catalog = library.snapshot
        let albums = catalog.albums.filter { $0.value.trystero != nil || $0.value.webrtc != nil || $0.value.relay != nil }
        for (id, worker) in workers where albums[id].map(configuration) != worker.config {
            worker.stopped = true; worker.close?(); worker.task?.cancel(); workers.removeValue(forKey: id)
        }
        let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys]
        for (id, album) in albums {
            let worker = workers[id] ?? Worker(config: configuration(album)); workers[id] = worker
            var content = (try? encoder.encode(album.state)) ?? Data()
            content.append(Data(album.state.activeIDs.sorted().map { "\($0):\(catalog.photos[$0] != nil):\(catalog.photos[$0]?.trashedAt ?? -1)" }.joined(separator: "|").utf8))
            if content != worker.content { worker.content = content; worker.next = .distantPast }
            if worker.task == nil && Date() >= worker.next { worker.task = Task { await self.sync(id, worker) } }
        }
    }
    private func acquire(_ id: String, _ worker: Worker) -> Bool {
        guard !worker.stopped, reserve() else { return false }; worker.reserved = true; activeAlbum = id; transferPercent(id, -1); return true
    }
    private func sync(_ id: String, _ worker: Worker) async {
        var succeeded = false
        let contentAtStart = worker.content
        defer {
            worker.close?(); worker.close = nil; worker.task = nil
            if worker.reserved { worker.reserved = false; activeAlbum = nil; endTransfer(); release() }
            worker.next = succeeded && worker.content != contentAtStart ? .distantPast : Date().addingTimeInterval(succeeded ? Double.random(in: 18...28) : Double.random(in: 6...16))
        }
        guard let album = library.album(id) else { return }
        states[id] = "Waiting for another device"
        let report: (String) -> Void = { [weak self] text in Task { @MainActor in
            guard let self, !worker.stopped else { return }
            if worker.reserved && worker.task != nil { self.states[id] = text }
            if self.activeAlbum == id || (self.activeAlbum == nil && text.hasPrefix("Up to date")) { self.progress(text) }
        } }
        do {
            let connection: SyncTransport; let caller: Bool
            if album.trystero != nil {
                let rtc = try TrysteroTransport(runtime: trystero, album: album, device: library.snapshot.device, reserve: { self.acquire(id, worker) }, progress: report)
                worker.close = { rtc.close() }; connection = rtc; caller = try await rtc.connect()
            } else if album.webrtc != nil {
                let rtc = try ManagedWebRtc(album: album, device: library.snapshot.device, reserve: { self.acquire(id, worker) }, progress: report)
                worker.close = { rtc.close() }; connection = rtc; caller = try await rtc.connect()
            } else {
                let relay = try RelayTransport(config: album.relay!); worker.close = { relay.close() }; connection = relay
                caller = try await Relay.join(transport: relay, album: album, device: library.snapshot.device) { report("Waiting for another device") }
                try check(acquire(id, worker), "Another album is syncing; queued for retry"); relay.readTimeoutSeconds = 60
            }
            try check(!worker.stopped, "Sync paused")
            let repository = library
            try await Task.detached {
                let session = PeerSession(transport: connection, library: repository, progress: report)
                session.onTransferPercent = { percent in await self.transferPercent(id, percent) }
                if caller { try await session.connect(albumID: id) } else { try await session.accept(expectedAlbumID: id) }
            }.value
            if let rtc = connection as? ManagedWebRtc { await rtc.finish() }
            if let rtc = connection as? TrysteroTransport { try await rtc.finish() }
            succeeded = true
            if !worker.stopped && states[id]?.hasPrefix("Up to date") != true { states[id] = "Up to date" }
        } catch { if !worker.stopped { states[id] = "Could not sync. Will try again." } }
    }
}
