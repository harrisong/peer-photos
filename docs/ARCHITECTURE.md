# Native architecture

## Two native clients

SwiftUI and Jetpack Compose render their platform's UI directly. Photo import uses system pickers; Android additionally browses MediaStore after runtime photo-access permission, including Android 14 selected-photo access. It copies originals only after selection. Sharing uses the system share sheet. iOS image zoom uses `UIScrollView`; Android uses Compose gestures and a native pager.

The Kotlin JVM core holds Android's serializable models, validators, invitations, crypto, managed signaling and stream-based session. Android uses TCP, OkHttp WebSockets and the native WebRTC SDK. iOS has matching Swift models/session logic over Network.framework TCP, URLSession WebSockets and the WebRTC Swift package. JavaScript uses browser WebRTC/WebCrypto. The native apps also bundle a private Trystero networking runtime and a separate local face-descriptor runtime in WebView/WKWebView; their interfaces remain native Compose/SwiftUI.

## Local storage

Android stores the vault in `Context.noBackupFilesDir/peerphotos`; manifest cloud/device backup is disabled. iOS uses Application Support/PeerPhotos with the directory's `isExcludedFromBackup` flag set and `completeUntilFirstUserAuthentication` data protection. Original filenames are content hashes, preventing path traversal from peer-provided filenames.

Release 0.4.0 uses `app.peerphotos` for the native application/bundle ID, `_peerphotos._tcp` for discovery, `peerphotos://` invitations, and `peerphotos-v1` cryptographic domains. The browser stores originals and metadata in the origin-scoped `peerphotos-browser-v1` IndexedDB database.

Each vault contains:

```text
catalog.json             Album state, identity, photo metadata, local preferences
<sha256>.original        Exact imported/received bytes
<sha256>.jpg             Local generated thumbnail (not required for syncing)
```

Catalog mutations are serialized under a lock and persisted via atomic replacement, then published to Compose StateFlow/SwiftUI. Original saves precede the corresponding catalog save; interruption can leave an unreferenced original, never an acknowledged missing file. Reimport/retransfer can reuse it. Android cleans interrupted `.partial` files on startup. The OS can still erase the app sandbox on uninstall; no recovery account exists.

Catalog format 4 adds local People records and per-photo face descriptors with
generation IDs. Serial foreground indexers compute aligned descriptors from
bounded upright crops. Assignments, names and merges are committed under the
same storage lock/transaction as other edits; late results check the generation
and cannot overwrite manual assignments or recreate deleted records. Shared
inventories contain neither People names nor descriptors. Unused unnamed groups
are pruned with catalog edits. See [PEOPLE.md](PEOPLE.md).

App-owned export copies are temporary/cache files. Other gallery apps' backups are independent: PeerPhotos cannot prevent a source photo or explicitly exported photo from being uploaded by those apps. A separate password-protected encrypted vault is not implemented.

## Membership versus local ownership

An album reference can exist before this device receives the original. Album screens report both album membership count and the local photo count. All received originals become part of the local library. A membership removal changes album organization only. Local trash does not issue a cross-device erase command. Permanently deleted originals can be fetched again if still in an album.

An invitation can be imported with no active network. It grants the ability to authenticate future sessions for one album. All members may contribute and share onward. No global user profile, contact list, owner server, or creator dependency exists.

## Foreground lifecycle

Foreground apps advertise and browse DNS-SD. A chosen peer starts a bounded session for one selected album; the recipient verifies proof of the same invitation key before sharing anything. Receiving a valid session does not require a second manual accept dialog. Only one session runs at a time per app to limit memory and avoid duplicate work.

Android Activity lifecycle and iOS scene lifecycle stop discovery/listeners and cancel live connections in the background. Foreground automatic workers listen independently per configured album and share a non-blocking transfer gate. Busy peers retry with jitter; successful sessions cool down, and shared-content changes wake the next check. Sync is always enabled for configured albums; old pause flags are retired. Browser automatic sync elects one visible tab using Web Locks. No always-on background execution is claimed.

Connection profiles are local catalog settings inherited only by newly created
albums. Invitations supply album-scoped settings without changing a recipient's
default. Android indexes accessible MediaStore metadata and lazy thumbnails;
gallery-share intents import content URIs into an explicitly selected album.

The browser's optional `FolderSync` observes committed vault changes and saves
original files into an authorized directory. A separate IndexedDB database
stores structured-clone directory handles and completion records. Writes are
serialized between tabs, preserve existing edits, and never delete external
files. File permission failures pause that copy queue without changing the
peer protocol's durable browser-vault ACK contract.

## Optional internet relay

An album can store a `RelayConfig` containing a `wss://…/ws` address and access token. Invitation links include it for easy joining. Relay settings are local connection configuration, not part of the replicated album CRDT; sharing a fresh invitation distributes a change. The join screen shows the relay hostname before accepting the invitation.

Both phones make an outbound, normally certificate-validated TLS WebSocket connection. An opaque room identifier is HMAC-derived from the album capability; the album key is never sent to the relay. The relay pairs two connections and assigns initiator/responder roles. The existing authenticated AES-GCM peer protocol then runs unchanged. TLS protects credentials and network metadata in transit to the relay; the independent peer encryption protects originals from the relay itself.

The Node relay maintains only temporary rooms and forwarding buffers. It bounds payload sizes, connections, waiting time, inactivity, total session duration and bytes; it pauses senders when downstream sockets drain. Caddy provides public HTTPS certificates in the included deployment. It has no photo storage or offline delivery. A device holding a copy must remain online.

## Managed WebRTC

Offline Wi-Fi uses the same signed signaling envelopes over a phone-hosted local
WebSocket service. A `localOnly` configuration requires a private IPv4 endpoint,
an empty provider key and ICE-server list, and relay-only mode disabled. Both
outgoing and incoming trickled candidates are restricted to local/private host
candidates. Android embeds Java-WebSocket; iOS embeds Network.framework. A
`localHostId` marks the host so its service restarts with the app and refreshes
its own saved endpoint. Version-3 invitations distribute this configuration.

Deleting an album removes local membership/configuration and cancels its worker;
it never deletes originals or issues a global tombstone. PhotoInfo's accepted
MIME types also include videos. System media APIs read dimensions and produce
poster thumbnails; file bytes use the same hash, encryption and durable ACK
rules. Playback is local via VideoView, AVKit or HTML video controls.

`ManagedConfig` is an alternative per-album connection configuration. Setters
clear the other method and version-2 invitations distribute the settings.
Metered WSS signaling discovers peers and transports album-secret-authenticated
SDP/ICE. Native SDK/browser peer connections negotiate a reliable ordered
`peerphotos-v1` data channel. Fragment queues adapt SCTP messages to the existing
encrypted byte-stream protocol, with bounded buffering and send backpressure.
ICE prefers direct paths and falls back to TURN; relay-only mode supports
provider/network troubleshooting. No audio/video tracks are used.

Android isolates signaling state on a serial executor. Web serializes async
incoming/outgoing signaling. Swift serializes orchestration on the main actor
while receiving binary data into a lock-protected stream off the main thread.
All transports preserve save-before-ACK and use a final drain exchange before
closing RTC connections. See [managed setup](MANAGED_WEBRTC.md).

## Extending toward Google Photos parity

1. **On-device intelligence:** extend existing local face grouping with text recognition and semantic object search.
2. **Editing:** non-destructive edit recipes with independent versioned metadata, rendered by Core Image and Android image tooling.
3. **Larger libraries:** migrate the catalog to indexed SQLite/Room tables, stream hashing/disk writes, thumbnail scheduling and storage management.
4. **Richer media:** Live Photo component manifests, transcoding unsupported codecs and larger streaming imports.
5. **Replication:** remembered member trust, per-album target copy counts, chunk-level checkpoints, explicitly opted-in Android foreground services and opportunistic iOS background scheduling.
6. **Availability:** optional user-owned always-online peers for offline-member access and replication targets.
7. **Membership controls:** identity keys, authenticated authorship, invitation rotation, membership epochs and member removal. Rotation prevents future access; it cannot erase originals already saved by a former member.

These are future milestones, not switches for features already implemented.
