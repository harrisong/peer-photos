import SwiftUI

struct InternetSettingsView: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var nearby: NearbySync
    @Environment(\.dismiss) private var dismiss
    var album: Album? = nil
    private var profile: ConnectionProfile? { if let album, album.trystero != nil || album.relay != nil || album.webrtc != nil { return ConnectionProfile(relay: album.relay, webrtc: album.webrtc, trystero: album.trystero) }; return library.catalog.internet }
    @State private var useDefault = true
    @State private var trystero = true
    @State private var strategy = "nostr"
    @State private var discoveryURLs = ""
    @State private var managed = true
    @State private var localOnly = false
    @State private var hostHere = true
    @State private var key = ""
    @State private var iceMode = 0
    @State private var urls = ""
    @State private var username = ""
    @State private var credential = ""
    @State private var iceJSON = "[]"
    @State private var prefix = "peerphotos-"
    @State private var signaling = "wss://rms.metered.ca/v1"
    @State private var force = false
    @State private var url = ""
    @State private var token = ""
    @State private var error: String?
    var body: some View {
        NavigationStack {
            Form {
                Section { Text("Set up once. New albums reuse your saved connection; invited people receive the settings automatically.") }
                if album == nil && library.catalog.internet == nil {
                    Section("Use a working connection") { ForEach(library.catalog.albums.values.filter { $0.trystero != nil || $0.webrtc != nil || $0.relay != nil }.sorted { $0.state.title < $1.state.title }) { existing in
                        Button(existing.state.title) { do { if let config = existing.trystero { try library.setTrystero(nil, config: config) } else if let config = existing.webrtc { try library.setManaged(nil, config: config) } else { try library.setRelay(nil, relay: existing.relay) }; dismiss() } catch { self.error = error.localizedDescription } }
                    } }
                }
                Section { Toggle("Offline Wi-Fi · no internet", isOn: $localOnly) }
                if localOnly {
                    Section {
                        Text("Direct WebRTC on the same Wi-Fi or hotspot. No Metered key, STUN or TURN is used.")
                        Text(hostHere ? "This device will host local signaling. Keep PeerPhotos open, save, then share a fresh invitation." : "Local host: \(profile?.webrtc?.signalingUrl ?? "")")
                        if !hostHere { Button("Host this group on this device") { hostHere = true } }
                    }
                } else {
                Section { Toggle("Trystero peer discovery", isOn: $trystero) }
                if trystero {
                    Section {
                        Text("Trystero introduces album members through encrypted signaling. Nostr discovery needs no account or API key. Originals travel peer to peer over WebRTC.")
                        Picker("Discovery relays", selection: $strategy) { Text("Public Nostr relays").tag("nostr"); Text("Custom Trystero relay").tag("ws-relay") }
                        TextField("Relay URLs (optional for Nostr)", text: $discoveryURLs, axis: .vertical).lineLimit(2...4).textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    DisclosureGroup("STUN / TURN configuration") {
                        TextField("ICE server JSON", text: $iceJSON, axis: .vertical).lineLimit(3...8).textInputAutocapitalization(.never).autocorrectionDisabled().font(.system(.footnote, design: .monospaced))
                        Toggle("Force TURN relay", isOn: $force)
                        Text("Restrictive networks may need TURN URLs, username and credential.").font(.footnote)
                    }
                } else { Section { Picker("Connection method", selection: $managed) { Text("Legacy WebRTC — Metered").tag(true); Text("Self-hosted PeerPhotos relay").tag(false) } }
                if managed {
                    Section {
                        TextField("Signaling key: pk_live_…", text: $key).textInputAutocapitalization(.never).autocorrectionDisabled()
                    } header: { Text("Metered Realtime publishable key") } footer: { Text("Allow peerphotos-* channels and enable Publish, Subscribe, Presence and Send. This is separate from your TURN credential or TURN API key.") }
                    Section {
                        Picker("TURN configuration", selection: $iceMode) { Text("Use supplied ICE servers").tag(0); Text("Enter TURN fields").tag(1); Text("Paste ICE JSON").tag(2) }
                        if iceMode == 1 {
                            TextField("TURN / STUN URLs, one per line", text: $urls, axis: .vertical).lineLimit(2...5).textInputAutocapitalization(.never).autocorrectionDisabled()
                            TextField("TURN username", text: $username).textInputAutocapitalization(.never).autocorrectionDisabled()
                            SecureField("TURN credential (password)", text: $credential).textInputAutocapitalization(.never).autocorrectionDisabled()
                        } else if iceMode == 2 { TextField("Provider ICE server JSON", text: $iceJSON, axis: .vertical).lineLimit(4...10).textInputAutocapitalization(.never).autocorrectionDisabled().font(.system(.footnote, design: .monospaced)) }
                    } header: { Text("TURN fallback") } footer: { Text("Automatic mode uses ICE servers from Metered's welcome message. If none arrive, paste your provider's urls / username / credential values. TURN usage limits apply.") }
                    DisclosureGroup("Advanced options") {
                        TextField("Channel prefix", text: $prefix).textInputAutocapitalization(.never).autocorrectionDisabled()
                        TextField("Signaling server", text: $signaling).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                        Toggle("Force TURN relay", isOn: $force)
                    }
                } else {
                    Section {
                        TextField("wss://relay.example.com/ws", text: $url).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                        SecureField("Relay access token", text: $token).textInputAutocapitalization(.never).autocorrectionDisabled()
                    } header: { Text("Self-hosted relay") } footer: { Text("Get these settings from your PeerPhotos relay operator.") }
                }
                }
                }
                Section { Text("New invitations include these connection settings. Share a fresh invitation after changes. Photos stay on your devices, encrypted end to end.") }
                if album != nil { Toggle("Use this connection for new albums", isOn: $useDefault) }
                if profile != nil { Button(album == nil ? "Remove saved default" : "Disable internet sharing here", role: .destructive) { save(disable: true) } }
            }
            .navigationTitle("Internet connection").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }; ToolbarItem(placement: .confirmationAction) { Button("Save") { save() } } }
            .onAppear {
                localOnly = profile?.webrtc?.localOnly == true
                trystero = profile?.trystero != nil || (profile?.webrtc == nil && profile?.relay == nil)
                hostHere = !localOnly || profile?.webrtc?.localHostId == library.snapshot.device.id
                managed = profile?.webrtc != nil || profile?.relay == nil
                if let config = profile?.webrtc {
                    key = config.publishableKey; iceMode = config.iceServers.isEmpty ? 0 : config.iceServers.count > 1 ? 2 : 1
                    urls = config.iceServers.flatMap(\.urls).joined(separator: "\n"); username = config.iceServers.compactMap(\.username).first ?? ""; credential = config.iceServers.compactMap(\.credential).first ?? ""
                    let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys]; iceJSON = (try? encoder.encode(config.iceServers)).flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
                    prefix = config.channelPrefix; signaling = config.signalingUrl; force = config.forceRelay
                }
                url = profile?.relay?.url ?? ""; token = profile?.relay?.accessToken ?? ""
                if trystero {
                    let config = profile?.trystero ?? TrysteroConfig(); strategy = config.strategy; discoveryURLs = config.relayUrls.joined(separator: "\n"); force = config.forceRelay
                    let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
                    iceJSON = (try? encoder.encode(config.iceServers)).flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
                }
            }
            .errorAlert($error)
        }
    }
    private func save(disable: Bool = false) {
        if trystero && !localOnly && !disable {
            do {
                let config = TrysteroConfig(strategy: strategy, relayUrls: discoveryURLs.components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }, iceServers: try parseIceServers(iceJSON), forceRelay: force, localOnly: profile?.trystero?.localOnly ?? false)
                try library.setTrystero(album?.id, config: config, useForNewAlbums: useDefault); dismiss()
            } catch { self.error = error.localizedDescription }
            return
        }
        if localOnly && !disable {
            Task { do {
                if hostHere || profile?.webrtc?.localOnly != true { try await nearby.useLocalWifi(albumID: album?.id, useForNewAlbums: useDefault) }
                else if let config = profile?.webrtc { try library.setManaged(album?.id, config: config, useForNewAlbums: useDefault) }
                dismiss()
            } catch { self.error = error.localizedDescription } }
            return
        }
        do {
            let managedConfig: ManagedConfig?
            if managed && !disable {
                let servers: [IceServer]
                if iceMode == 0 { servers = [] } else if iceMode == 2 { servers = try parseIceServers(iceJSON) }
                else { servers = [IceServer(urls: urls.components(separatedBy: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ","))).filter { !$0.isEmpty }, username: username.isEmpty ? nil : username, credential: credential.isEmpty ? nil : credential)] }
                managedConfig = ManagedConfig(publishableKey: key.trimmingCharacters(in: .whitespacesAndNewlines), iceServers: servers, signalingUrl: signaling.trimmingCharacters(in: .whitespacesAndNewlines), channelPrefix: prefix.trimmingCharacters(in: .whitespacesAndNewlines), forceRelay: force)
            } else { managedConfig = nil }
            let relay = disable ? nil : RelayConfig(url: url.trimmingCharacters(in: .whitespacesAndNewlines), accessToken: token.trimmingCharacters(in: .whitespacesAndNewlines))
            let repository = library; let albumID = album?.id; let saveDefault = useDefault && !disable
            Task { do { try await Task.detached { if let config = managedConfig { try repository.setManaged(albumID, config: config, useForNewAlbums: saveDefault) } else { try repository.setRelay(albumID, relay: relay, useForNewAlbums: saveDefault) } }.value; dismiss() } catch { self.error = error.localizedDescription } }
        } catch { self.error = error.localizedDescription }
    }
}
