import Foundation
import Network
import WebKit
import UIKit

/// Serves only packaged networking code on loopback, giving WKWebView a secure localhost origin.
private final class NetworkingAssets: @unchecked Sendable {
    private let queue = DispatchQueue(label: "peerphotos.trystero.assets")
    private var listener: NWListener?
    private var connections: [ObjectIdentifier: NWConnection] = [:]
    func start(ready: @escaping (UInt16) -> Void, failure: @escaping (String) -> Void) throws {
        guard let url = Bundle.main.url(forResource: "trystero", withExtension: "js") else { throw PeerPhotosError("Bundled Trystero runtime is missing") }
        let script = try Data(contentsOf: url)
        var models: [String: Data] = [:]
        for model in ["face_landmark_68_tiny_model", "face_recognition_model"] {
            for name in ["\(model).bin", "\(model)-weights_manifest.json"] {
                if let resource = Bundle.main.url(forResource: name, withExtension: nil, subdirectory: "face-models"), let bytes = try? Data(contentsOf: resource) { models["/face-models/" + name] = bytes }
            }
        }
        let html = Data("<!doctype html><meta charset=utf-8><style>html,body{margin:0;background:transparent}</style><script src='/trystero.js'></script>".utf8)
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        let listener = try NWListener(using: parameters); self.listener = listener
        listener.stateUpdateHandler = { [weak listener] state in
            if case .ready = state, let port = listener?.port { ready(port.rawValue) }
            if case .failed(let error) = state { failure(error.localizedDescription) }
        }
        listener.newConnectionHandler = { [weak self] connection in
            guard let self, connections.count < 8 else { connection.cancel(); return }
            connections[ObjectIdentifier(connection)] = connection; connection.start(queue: queue)
            read(connection, bytes: Data(), script: script, html: html, models: models)
            queue.asyncAfter(deadline: .now() + 10) { [weak self] in self?.finish(connection) }
        }
        listener.start(queue: queue)
    }
    private func read(_ connection: NWConnection, bytes: Data, script: Data, html: Data, models: [String: Data]) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] data, _, complete, error in
            guard let self else { connection.cancel(); return }
            let bytes = bytes + (data ?? Data())
            guard bytes.count <= 8192, error == nil else { finish(connection); return }
            guard let text = String(data: bytes, encoding: .utf8), text.contains("\r\n\r\n") else {
                if complete { finish(connection) } else { read(connection, bytes: bytes, script: script, html: html, models: models) }; return
            }
            let path = text.components(separatedBy: "\r\n")[0].components(separatedBy: " ")
            let valid = path.count == 3 && path[0] == "GET" && (["/index.html", "/trystero.js"].contains(path[1]) || models[path[1]] != nil)
            let body = valid ? (models[path[1]] ?? (path[1] == "/trystero.js" ? script : html)) : Data()
            let mime = !valid ? "text/plain" : path[1].hasSuffix(".js") ? "text/javascript" : path[1].hasSuffix(".json") ? "application/json" : path[1].hasSuffix(".bin") ? "application/octet-stream" : "text/html"
            let headers = Data("HTTP/1.1 \(valid ? "200 OK" : "404 Not Found")\r\nContent-Type: \(mime); charset=utf-8\r\nContent-Length: \(body.count)\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n".utf8)
            connection.send(content: headers + body, completion: .contentProcessed { [weak self] _ in self?.finish(connection) })
        }
    }
    private func finish(_ connection: NWConnection) { connection.cancel(); connections.removeValue(forKey: ObjectIdentifier(connection)) }
    func stop() { queue.async { self.listener?.cancel(); self.listener = nil; self.connections.values.forEach { $0.cancel() }; self.connections.removeAll() } }
}

@MainActor final class TrysteroRuntime: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
    private var web: WKWebView?
    private var assets: NetworkingAssets?
    private var listeners: [String: ([String: Any]) -> Void] = [:]
    private var pending: [[String: Any]] = []
    private var ready = false
    private var active = true
    private var port: UInt16?
    func attach(_ id: String, listener: @escaping ([String: Any]) -> Void) { listeners[id] = listener }
    func detach(_ id: String) { listeners.removeValue(forKey: id) }
    func resume() { active = true }
    func command(_ value: [String: Any]) {
        guard active else { fail("Open PeerPhotos to reconnect"); return }
        if assets == nil && value["type"] as? String == "close" { return }
        do {
            if assets == nil { try start() }
            if ready { send(value) } else { try check(pending.count < 256, "Networking queue limit reached"); pending.append(value) }
        } catch { fail(error.localizedDescription) }
    }
    private func start() throws {
        let assets = NetworkingAssets(); self.assets = assets
        try assets.start(ready: { [weak self] port in Task { @MainActor in self?.load(port) } }, failure: { [weak self] message in Task { @MainActor in self?.fail(message) } })
        Task { [weak self] in try? await Task.sleep(nanoseconds: 15_000_000_000); if let self, assets === self.assets, !ready { fail("Trystero networking did not start") } }
    }
    private func load(_ port: UInt16) {
        self.port = port
        let config = WKWebViewConfiguration(); config.websiteDataStore = .nonPersistent()
        // Scheduled sync may start without a window. The sync owner closes the
        // runtime when its background window ends or iOS expires the task.
        config.preferences.inactiveSchedulingPolicy = .none
        config.userContentController.add(self, name: "peerphotos")
        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 1, height: 1), configuration: config)
        web.navigationDelegate = self; web.isOpaque = false; web.backgroundColor = .clear
        web.isUserInteractionEnabled = false; web.accessibilityElementsHidden = true; web.scrollView.backgroundColor = .clear
        self.web = web
        // WebKit can suspend an unattached view even while the app is foregrounded.
        // Keep the networking document in the active window; it has no visible UI.
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let window = scenes.filter { $0.activationState == .foregroundActive || $0.activationState == .foregroundInactive }.flatMap(\.windows).first(where: \.isKeyWindow)
        if let window { web.frame.origin = CGPoint(x: window.safeAreaInsets.left, y: window.safeAreaInsets.top); window.addSubview(web) }
        web.load(URLRequest(url: URL(string: "http://localhost:\(port)/index.html")!))
    }
    private func send(_ value: [String: Any]) {
        guard let bytes = try? JSONSerialization.data(withJSONObject: value), let text = String(data: bytes, encoding: .utf8) else { return }
        web?.evaluateJavaScript("void window.PeerPhotosBridge.command(\(text))") { [weak self] _, error in if let error { Task { @MainActor in self?.fail(error.localizedDescription) } } }
    }
    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, message.frameInfo.securityOrigin.host == "localhost", let text = message.body as? String, text.utf8.count <= 131072,
              let bytes = text.data(using: .utf8), let value = try? JSONSerialization.jsonObject(with: bytes) as? [String: Any] else { return }
        if value["type"] as? String == "ready" {
            guard value["crypto"] as? Bool == true, value["rtc"] as? Bool == true else { fail("This iOS WebKit version cannot run Trystero"); return }
            ready = true; let commands = pending; pending.removeAll(); commands.forEach(send)
        } else if let id = value["id"] as? String { listeners[id]?(value) }
    }
    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        let url = navigationAction.request.url
        decisionHandler(url?.host == "localhost" && url?.port == port.map(Int.init) && url?.path == "/index.html" ? .allow : .cancel)
    }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { fail("Networking process stopped. Reopen PeerPhotos to reconnect.") }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { fail(error.localizedDescription) }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { fail(error.localizedDescription) }
    private func fail(_ message: String) { for (id, listener) in listeners { listener(["type": "error", "id": id, "message": message]) } }
    func close() {
        active = false
        fail("Sync cancelled"); listeners.removeAll(); pending.removeAll(); ready = false
        web?.configuration.userContentController.removeScriptMessageHandler(forName: "peerphotos")
        web?.stopLoading(); web?.removeFromSuperview(); web = nil; assets?.stop(); assets = nil; port = nil
    }
}

@MainActor final class TrysteroTransport: SyncTransport {
    nonisolated private let stream = PeerByteStream()
    private let runtime: TrysteroRuntime
    private let id = newID()
    private let reserve: () -> Bool
    private let progress: (String) -> Void
    private var result: Result<Bool, Error>?
    private var connected: CheckedContinuation<Bool, Error>?
    private var replies: [String: CheckedContinuation<Void, Error>] = [:]
    private var deadlines: [String: Task<Void, Never>] = [:]
    private var closed = false
    let path = "Trystero WebRTC"
    init(runtime: TrysteroRuntime, album: Album, device: Device, reserve: @escaping () -> Bool, progress: @escaping (String) -> Void) throws {
        guard let config = album.trystero else { throw PeerPhotosError("Configure Trystero first") }; try config.validate()
        self.runtime = runtime; self.reserve = reserve; self.progress = progress
        let encoded = try JSONSerialization.jsonObject(with: JSONEncoder().encode(config))
        runtime.attach(id) { [weak self] value in self?.receive(value) }
        runtime.command(["type": "open", "id": id, "options": ["albumId": album.id, "secret": album.secret, "deviceId": device.id, "config": encoded]])
        deadlines["connect"] = Task { [weak self] in do { try await Task.sleep(nanoseconds: 345_000_000_000); self?.fail(PeerPhotosError("No album member is available yet")) } catch {} }
    }
    func connect() async throws -> Bool {
        try await withTaskCancellationHandler(operation: {
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { continuation in if let result { continuation.resume(with: result) } else { connected = continuation } }
        }, onCancel: { Task { @MainActor in self.close() } })
    }
    private func receive(_ value: [String: Any]) {
        guard !closed else { return }
        switch value["type"] as? String {
        case "reserve": runtime.command(["type": "reserve", "id": id, "accepted": reserve()])
        case "connected":
            guard let caller = value["caller"] as? Bool else { fail(PeerPhotosError("Invalid Trystero role")); return }
            deadlines.removeValue(forKey: "connect")?.cancel(); result = .success(caller); connected?.resume(returning: caller); connected = nil
        case "status": if let message = value["message"] as? String { progress(message.limited(500)) }
        case "data":
            guard let text = value["data"] as? String, let bytes = Data(base64Encoded: text), bytes.count <= 65536 else { fail(PeerPhotosError("Invalid networking data")); return }
            stream.receive(bytes)
        case "completed": if let request = value["request"] as? String { deadlines.removeValue(forKey: request)?.cancel(); replies.removeValue(forKey: request)?.resume() }
        case "error": fail(PeerPhotosError((value["message"] as? String)?.limited(500) ?? "Trystero connection failed"))
        default: break
        }
    }
    nonisolated func read(_ count: Int) async throws -> Data { try await stream.read(count) }
    nonisolated func write(_ bytes: Data) async throws {
        for offset in stride(from: 0, to: bytes.count, by: 65536) { try await request("write", data: bytes.subdata(in: offset..<min(offset + 65536, bytes.count)).base64EncodedString()) }
    }
    private func request(_ type: String, data: String? = nil) async throws {
        try check(!closed, "Sync cancelled"); let request = newID()
        try await withCheckedThrowingContinuation { continuation in
            replies[request] = continuation
            deadlines[request] = Task { [weak self] in do { try await Task.sleep(nanoseconds: type == "finish" ? 5_000_000_000 : 60_000_000_000); self?.fail(PeerPhotosError("Trystero transfer timed out")) } catch {} }
            var value: [String: Any] = ["type": type, "id": id, "request": request]; if let data { value["data"] = data }; runtime.command(value)
        }
    }
    func finish() async throws { try await request("finish") }
    private func fail(_ error: Error) {
        if result == nil { result = .failure(error) }; connected?.resume(throwing: error); connected = nil
        stream.end(error); replies.values.forEach { $0.resume(throwing: error) }; replies.removeAll(); deadlines.values.forEach { $0.cancel() }; deadlines.removeAll()
    }
    func close() { if closed { return }; closed = true; fail(PeerPhotosError("Sync cancelled")); stream.abort(); runtime.command(["type": "close", "id": id]); runtime.detach(id) }
}
