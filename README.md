# PeerPhotos

**Shared memories, stored on your devices.** A local-first, peer-to-peer photo app with separate native applications:

- **iOS:** SwiftUI, PhotosPicker, Network.framework/Bonjour, URLSession WebSockets, CryptoKit.
- **Android:** Kotlin, Jetpack Compose/Material 3, Android Photo Picker, NSD, OkHttp WebSockets, platform cryptography.
- **Laptop/web:** local-first browser library, IndexedDB original storage, WebCrypto, offline viewing and native-compatible encrypted synchronization.
- **Local-first:** native interfaces, on-device face/GPS indexing and no server-side photo storage. Trystero discovers internet peers; nearby sync needs no external service.

This development release supports **Trystero peer discovery**, **foreground direct LAN syncing**, and **WebRTC with configurable TURN fallback**. A device holding each original must be online during a sync. Default Nostr discovery needs no account or API key.

## What works in this release

**New in 0.9.0:** [automatic People groups, names and face search](docs/PEOPLE.md), plus a web OpenStreetMap request-policy fix.
Includes [Trystero discovery, facial detection and GPS maps](docs/TRYSTERO_AND_INSIGHTS.md).
Also includes [automatic Android updates and Delete for everyone](docs/UPDATES_AND_DELETION.md).
Includes [fully offline Wi-Fi WebRTC](docs/OFFLINE_WIFI.md), video originals,
and automatic album sync.
See [simple sharing](docs/EASY_SHARING.md).
Save an internet connection once, create an album, add existing phone photos,
and invite people by HTTPS link or QR. Configured albums sync while open and check periodically in the background. Android and iOS request an hourly, two-minute window; the OS can delay or skip it. A hidden browser tab can also check while the browser lets it run. Chrome/Edge can also automatically save originals to a user-selected
Pictures or other filesystem folder.

| Capability | Implementation |
| --- | --- |
| Native photo library | The Photos tab shows accessible Android and iPhone photos alongside saved photos, newest first. Browsing does not copy originals or add them to an album. |
| Timeline | Date grouping, lazy photo grids, local thumbnails, full-screen swipe/pinch viewer |
| Organization | Shared albums, album rename, add/remove existing photos, favorites, archive, recoverable local trash |
| Search | Filename, caption, date, album and person name; entirely local |
| People | Automatic on-device grouping, named people, per-person galleries and manual merge/move corrections |
| Places | GPS proximity groups (5 km from a group’s cover photo), with shared album creation and individual photo maps |
| Album links | Persistent `peerphotos://join?invite=…` invitations carrying Trystero or legacy connection settings; native deep linking and paste-to-join fallback |
| Shared contributions | Each member can add photos, share the invitation onward, and contribute offline |
| Peer discovery | Trystero/Nostr online, with Android NSD and iOS Bonjour on local Wi-Fi |
| Direct sync | Encrypted, bidirectional, missing-original transfers over local TCP |
| Internet sync | Trystero discovery, WebRTC data channels and configurable TURN; explicit legacy providers; end-to-end encrypted originals |
| Integrity and retry | SHA-256 content IDs, duplicate avoidance, bounded chunk transfers, acknowledgement after durable save; reconnect skips completed photos |
| Conflict handling | Lamport-clock album metadata and add/remove entries with retained removal tombstones |
| Copy visibility | Other-device copy observations from the last successful sync, explicitly not a live backup guarantee |
| Export | Native share sheets for saving/sharing original files |
| Storage privacy | Android `noBackupFilesDir` and disabled backup; iOS Application Support directory excluded from iCloud backup |

JPEG, PNG, WebP, HEIC/HEIF, GIF, AVIF and common MP4/MOV/WebM/M4V/3GP/MKV video MIME types are accepted. Preview/playback availability depends on the device's codecs. Motion/Live Photo pairs and RAW are not implemented. Limits are **50 MB per original** and **2,000 membership entries per album**, including removal tombstones.

## Open on your laptop

**Open the web app: https://harrisong.github.io/peer-photos/**

The web app provides a local photo timeline, shared albums, favorites, archive/trash, search, original downloads and encrypted synchronization with the phone apps. It stores originals in your browser profile using IndexedDB and can open offline after the first visit. Chrome and Edge also support exporting originals to a regular laptop folder.

```sh
npm --prefix web ci
npm --prefix network ci
npm --prefix web run dev
```

Open the localhost address printed by Vite. To receive a phone album, open its invitation and tap **Join album**, then leave the browser tab open. Sync is always automatic for configured albums. Use **Storage → Save originals to a folder** to also save ordinary files outside browser storage.

Use **PeerPhotos 0.8.0 or newer on all devices** for Trystero invitations. New albums use Trystero automatically; [connection settings](docs/TRYSTERO_AND_INSIGHTS.md) include custom relays and TURN. Fully offline Wi-Fi and legacy invitations are supported. This release keeps the `app.peerphotos` app ID, `peerphotos://` links and `peerphotos-v1` encrypted original-file protocol. Static web hosting serves application files, never your library.

See [web/README.md](web/README.md) for storage protection, folder export, PWA installation, deployment and testing. The `Web app` CI workflow builds/tests the site and deploys main-branch builds to GitHub Pages when Pages uses GitHub Actions as its source.

## Run Android

Requires **JDK 17 or 21**, **Node 22+** and **Android SDK 35**. Android 8.0/API 26 or newer with a current system WebView is supported.

1. Open the repository root in Android Studio and let Gradle sync.
2. Set `ANDROID_HOME` or create an untracked `local.properties` containing `sdk.dir=/path/to/Android/sdk`.
3. Run the `android.app` configuration on a physical device, or:

```sh
./gradlew :core:test :android:app:assembleDebug
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Debug APKs are locally signed by Gradle. Production signing and store credentials are intentionally project-owner configuration.

The regular app uses application ID **`app.peerphotos`**; its development companion uses **`app.peerphotos.synctest`**. Both implement the same PeerPhotos protocol. Versions 0.7.0+ support in-app GitHub updates.

**Only have one phone?** Build `:android:app:assembleSyncTest` to install an isolated **PeerPhotos Sync Test** companion app. Run it beside PeerPhotos in split screen to exercise synchronization. See [the single-phone test guide](docs/SINGLE_PHONE_TESTING.md).

### Download CI builds from GitHub Releases

After the Android build, tests and lint succeed on the repository's **default branch**, CI publishes a prerelease named **PeerPhotos Android build N** in the [Releases tab](https://github.com/harrisong/peer-photos/releases). Open its **Assets** section to download:

- **PeerPhotos.apk** — regular Android app.
- **PeerPhotos-Sync-Test.apk** — isolated companion for one-phone synchronization testing.
- **SHA256SUMS** — checksums for both files.
- **updates.json** — app IDs, version/build numbers, sizes and hashes for the updater.

Default-branch pushes and manual **Actions → Native builds → Run workflow** runs publish releases automatically. Each run has its own `android-build-N` tag pointing to the built commit; rerunning a run replaces its assets. Pull requests and other branches upload the `android-apks` Actions artifact for testing. Android publishing requires Android builds/lint and the native WebRTC integration test.

These are debug-signed development APKs. GitHub provides the release publishing token automatically; the publishing job requests `contents: write`.

From 0.7.0, GitHub APKs check automatically on launch (at most every six hours)
and periodically in the background. Downloads use unmetered Wi-Fi automatically.
Open **Library → App updates → Install update**, allow installs from PeerPhotos
if Android asks, and confirm the system installer. Manual checks/downloads and
an automatic-update switch are available there. Your library survives an update.
F-Droid/source `release` builds use their distributor's updater instead. See the
[update and deletion guide](docs/UPDATES_AND_DELETION.md).

#### Keep installed-app updates working across CI runs

Android requires updates to use the same signing key. Set the repository Actions secret **`ANDROID_DEBUG_KEYSTORE_BASE64`** to the Base64-encoded debug keystore used for your installed APK. On the development machine that built it:

```sh
base64 < "$HOME/.android/debug.keystore" | gh secret set ANDROID_DEBUG_KEYSTORE_BASE64 --repo harrisong/peer-photos
```

CI restores this key for push/manual builds, sets an explicit `PEERPHOTOS_DEBUG_KEYSTORE` path for both development variants, and verifies each APK's signing certificate before publication. Publishable builds fail if this secret is absent, rather than replacing the installed app's identity with a fresh runner key. Production signing remains separate from these development downloads.

## Run iOS

Requires a Mac, **Xcode 16+**, **XcodeGen**, **Node 22+**, and iOS 17+.

```sh
brew install xcodegen
npm --prefix network ci
npm --prefix network run build
cd ios
xcodegen generate
open PeerPhotos.xcodeproj
```

Choose a development team in Signing & Capabilities, select a physical iPhone/iPad, and run the **PeerPhotos** scheme. Xcode resolves the pinned WebRTC Swift package. `project.yml` generates both the application and XCTest targets. The root Swift package is a separate protocol/model test harness, not the iOS application.

For simulator tests:

```sh
xcodebuild -project ios/PeerPhotos.xcodeproj -scheme PeerPhotos \
  -destination 'platform=iOS Simulator,name=iPhone 16' test
```

Use a simulator available in your installed Xcode. Bonjour discovery and actual Android↔iOS transfers should be verified on physical devices on the same Wi-Fi; emulator networks may isolate multicast.

## Share an album between Android and iPhone

1. On either device, open **Albums → New album** and add photos.
2. Use the album's invite button to send its link via the native share sheet.
3. The recipient installs PeerPhotos, opens the link, and taps **Join album**. If a messaging app does not make custom-scheme links clickable, use **Albums → Join album** and paste it.
4. Joining works while the inviter is offline. The link contains the album identity and an invitation key, **not the photos**.
5. Put both devices on the same Wi-Fi, open PeerPhotos on both, and allow Local Network access on iOS.
6. On **one** device, open **Sync**, select the album, and tap **Sync** beside the other device under **Nearby · direct Wi-Fi**. Both directions are synchronized in that session.
7. Keep both apps visible until they report **Up to date**. New edits made after an inventory was taken are picked up on the next sync.

Any member with a saved original can pass it to another member. The creator's device is not special or required after replication. Wi-Fi internet access is not required. Guest/client-isolated networks may prevent peers from connecting.

### Share across the internet

**Managed option:** follow [the Metered/WebRTC setup guide](docs/MANAGED_WEBRTC.md).
In **Library → Internet sharing**, enter a Realtime publishable key plus TURN
`urls`, `username` and `credential`, or reuse an existing album's connection.
New albums inherit the settings. Share an invitation from **Add people**. WebRTC selects a direct path
or falls back to TURN.

**Self-hosted option:**

1. Deploy the included relay using [`relay/README.md`](relay/README.md), or obtain the address/token of a trusted PeerPhotos relay.
2. Open **Sync → select album → Set up → Self-hosted**. Enter `wss://your-relay.example.com/ws` and its access token.
3. Save, then share a fresh album invitation. The recipient receives the same relay settings when joining; they do not need to type them separately.
4. Devices can be on different Wi-Fi networks or mobile data.
5. For an immediate transfer, open both apps and tap **Sync now**; cancellation stops the current attempt without disabling future automatic synchronization.

The self-hosted relay pairs two members for one session and forwards encrypted records in memory. It has no photo database, file persistence, thumbnails, account directory or offline download API. Managed mode uses WebRTC direct-path negotiation with TURN fallback; native nearby mode uses direct TCP.

Relay access tokens are included in album invitations. Anyone receiving a link can use that relay credential; distribute links to intended members and share fresh invitations if the operator changes the token or endpoint. Disable internet sharing in the album's relay settings to remove it locally.

### Optional HTTPS invitation links

The apps also accept pasted invitations shaped as `https://your-domain/#invite=…`. The optional static page in [`invite/`](invite/) opens the native custom-scheme link. It contains no upload API, storage service, analytics or third-party assets. The invitation is in the URL **fragment**, which browsers do not send in the HTTP request.

Native sharing now uses the deployed web app's HTTPS fragment link. Its join screen includes an **Open this invitation in the phone app** link using `peerphotos://`. Verified Universal Links/App Links and deferred install attribution are not configured; those require domain association files and app signing identities.

## Data and synchronization model

See [`docs/PROTOCOL.md`](docs/PROTOCOL.md) for the interoperable wire format and [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for storage and lifecycle details.

- Originals are named by SHA-256 and stored in the app sandbox. Importing does not delete the source photo from Apple Photos/Android's gallery. Source photos may already be backed up by those other apps.
- A catalog is atomically replaced after edits. Receipt is acknowledged only after saving and verifying the original and its catalog record.
- Album membership and titles synchronize; favorites, archive, trash, and subsequent caption edits are local. A caption is included as initial metadata when a new device first receives the original.
- Removing a photo from an album synchronizes the membership removal. It does not destroy anyone's saved original.
- Permanently deleting a local original does not add a global deletion instruction; syncing an album that still includes it can download it again.
- **Delete for everyone**, inside a shared album, permanently removes its item for updated members when they reconnect. Unneeded app-owned copies are deleted; other albums, independently kept copies, gallery originals and exports stay. Anyone holding the album invitation can perform this action.
- Invitations are bearer capabilities. Anyone with one can read and contribute to that album, including resharing the link. This release has no per-member revocation, key rotation, read-only role or verified account identity.
- Links should be exchanged through a trusted channel. Local files rely on OS sandbox/data protection; transfer encryption is not a separately password-encrypted vault.

## Costs and Google Photos parity

There is **no hosted photo-storage bill**. Nearby transfers require no service. Managed signaling and TURN use provider quotas/billing; self-hosted relaying consumes the operator's hosting and bandwidth. Members also use device storage and network data. Apple/Google distribution fees, development hardware and any domain are separate costs.

With no always-online storage, a missing photo cannot be retrieved until a member holding it is reachable. Android and iOS can suspend apps in the background, so this release syncs while both are open. Losing every copy loses the photo; “joined album” does not mean “backed up.”

Not implemented: scheduled background replication, automatic camera-roll watching, Live Photo pairs, object search, editing, comments/reactions, member revocation, library-wide backup, chunk-level resume, or simultaneous transfers on one device. The local-first model and protocol can extend without introducing centralized photo storage.

## Tests

```sh
./gradlew :core:test
swift test --jobs 4
npm --prefix relay ci
npm --prefix relay test
```

Kotlin tests exercise real loopback TCP peers and the production Android WSS transport against a local TLS WebSocket fixture: bidirectional encrypted originals, album isolation, deduplication, authentication, bounded frames, removal conflicts and failed-disk-save handling. Swift tests compile the production models, cryptography, session and URLSession relay adapter, and exercise sessions and relay pairing with in-memory transports. Both languages assert the same crypto and relay-room vectors. Node tests exercise the actual relay's authentication, pairing, isolation, forwarding and limits. iOS XCTest additionally checks CryptoKit and backup exclusion.

See [`docs/VALIDATION.md`](docs/VALIDATION.md) for the recorded checks and remaining device acceptance work.

## Layout

```text
android/app/             Native Android UI, local vault, and NSD lifecycle
core/                    Kotlin models, invitations, encryption, TCP/WSS sync, tests
web/                     Local-first laptop web app, offline shell, browser tests
ios/PeerPhotos/          Native iOS app, vault, Bonjour, and matching sync protocol
ios/PeerPhotosTests/     iOS-specific tests
protocol/swift-tests/    Portable tests of the production Swift models/crypto
invite/                 Optional self-contained invitation landing page
relay/                  Optional authenticated WebSocket relay and deployment files
docs/                   Architecture, protocol, and validation notes
```

## F-Droid

The upstream project welcomes inclusion in F-Droid. Store text and the icon are in `fastlane/metadata/android/en-US/`; the current source release is `v0.8.0`. F-Droid should build the regular, non-debuggable `release` variant from source. The companion Sync Test variant is a development aid, not a separate catalog submission.

```sh
./gradlew :android:app:assembleRelease :android:app:lintRelease
```

This produces `android/app/build/outputs/apk/release/app-release-unsigned.apk` for F-Droid's own signing process. CI retains it as an `android-release-unsigned` artifact; the installable GitHub development APKs remain separately available on Releases. F-Droid inclusion requires its maintainers' review and approval; preparing a recipe does not mean the app is already listed.

See [the F-Droid submission guide](docs/FDROID.md) for the build recipe, review-request text and current submission status.

## License

Copyright 2026 PeerPhotos contributors.

PeerPhotos's original source code, documentation and artwork are licensed under the [Apache License, Version 2.0](LICENSE), unless otherwise noted. Third-party components retain their respective licenses and copyright notices.
