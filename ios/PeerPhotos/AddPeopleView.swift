import SwiftUI
import CoreImage.CIFilterBuiltins

struct AddPeopleView: View {
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss
    let albumID: String
    @State private var configuring = false
    @State private var showQR = false
    @State private var qr: UIImage?
    private var album: Album? { library.catalog.albums[albumID] }
    var body: some View {
        NavigationStack {
            List {
                if let album, let link = try? Invites.webLink(album) {
                    Section {
                        Text("Send an invitation. They open it and tap Join. Photos sync automatically while your apps are open.")
                        if album.webrtc == nil && album.relay == nil { Button("Set up internet sharing") { configuring = true } }
                        else { Label("Internet connection included", systemImage: "checkmark.circle.fill").foregroundStyle(.teal) }
                        ShareLink(item: link) { Label("Share invitation", systemImage: "square.and.arrow.up") }
                        Button("Copy link") { UIPasteboard.general.url = link }
                        Button(showQR ? "Hide QR code" : "Show QR code") { showQR.toggle() }
                        if showQR {
                            if let qr { Image(uiImage: qr).interpolation(.none).resizable().scaledToFit().padding(16).background(.white).accessibilityLabel("Album invitation QR code") }
                            else { Text("These connection settings are too large for a QR code. Use Share invitation or Copy link.") }
                        }
                    }
                    Section("People & devices") {
                        Label("\(library.catalog.device.name) · You", systemImage: "iphone")
                        ForEach(album.peers.keys.sorted(), id: \.self) { id in if let peer = album.peers[id] {
                            VStack(alignment: .leading) { Text(peer.name); Text("Last synced \(Date(timeIntervalSince1970: Double(peer.lastSeen) / 1000).formatted())").font(.caption).foregroundStyle(.secondary) }
                        } }
                    }
                    Section { Text("Anyone with the invitation can join, contribute and invite others.").font(.footnote) }
                    .task(id: link.absoluteString) {
                        let text = link.absoluteString
                        qr = await Task.detached {
                            let filter = CIFilter.qrCodeGenerator(); filter.message = Data(text.utf8); filter.correctionLevel = "M"
                            guard let image = filter.outputImage, let cg = CIContext().createCGImage(image.transformed(by: CGAffineTransform(scaleX: 5, y: 5)), from: image.extent.applying(CGAffineTransform(scaleX: 5, y: 5))) else { return nil as UIImage? }
                            return UIImage(cgImage: cg)
                        }.value
                    }
                }
            }
            .navigationTitle("Add people").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .sheet(isPresented: $configuring) { InternetSettingsView(album: album) }
        }
    }
}

struct AlbumSyncControls: View {
    @EnvironmentObject var library: Library
    @ObservedObject var automatic: AutomaticSync
    let album: Album
    @State private var error: String?
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Toggle("Sync automatically while open", isOn: Binding(get: { album.autoSync != false }, set: { value in do { try library.setAutoSync(album.id, enabled: value) } catch { self.error = error.localizedDescription } }))
            Text(album.autoSync == false ? "Automatic sync paused" : album.webrtc == nil && album.relay == nil ? "Set up internet sharing to connect automatically" : automatic.states[album.id] ?? "Waiting for another device").font(.footnote).foregroundStyle(.secondary)
        }.errorAlert($error)
    }
}
