# PeerPhotos for your laptop

A local-first browser app that views and synchronizes original photos with the native Android and iOS apps. React renders the web interface; mobile apps continue using SwiftUI and Jetpack Compose.

## Run locally

Node 22.12+:

```sh
npm --prefix web ci
npm --prefix network ci
npm --prefix web run dev
```

Open the displayed localhost URL on your laptop. HTTPS or localhost is required for WebCrypto and browser storage. A production build is static and can be served by any HTTPS host:

```sh
npm --prefix web run build
npm --prefix web run preview
```

For hosting under a subdirectory, set the base path when building:

```sh
WEB_BASE_PATH=/peer-photos/ npm --prefix web run build
```

The `Web app` GitHub Actions workflow tests the browser and native-protocol interoperability, builds `web/dist`, and deploys it to GitHub Pages on successful main-branch runs. Pages must use **GitHub Actions** as its source. Static hosting serves application code and icons only; it has no photo upload API or access to a visitor's browser database.

## Sync photos from your phone

1. Use PeerPhotos 0.8.0 or newer on the phone and put photos/videos into a shared album.
2. New albums use Trystero discovery automatically. [Connection settings](../docs/TRYSTERO_AND_INSIGHTS.md) support custom discovery relays and TURN.
3. Share the album invitation from the phone and paste it into **Join album** on the laptop. Invitations containing connection settings configure the browser automatically.
4. Synchronization is always enabled for configured albums while the apps are open.
5. Keep both apps open until **Up to date**; there is no checkbox or need to tap Sync on either device.
6. Received originals are committed to the laptop's IndexedDB storage before acknowledging a saved copy.

Sync is bidirectional: photos you import into the album on the laptop transfer back to the phone. Subsequent sessions skip already saved originals. Album titles and add/remove entries use the same Lamport/tombstone merge rules as the native apps.

For fully offline transfers, join a phone-hosted **Offline Wi-Fi** invitation.
Load/cache this app beforehand and allow local-network access in current
Chrome/Edge. No external signaling, STUN or TURN server is used in that mode.
See [Offline Wi-Fi](../docs/OFFLINE_WIFI.md).

Browsers use Trystero/WebRTC or a WSS relay instead of Bonjour/Android NSD and raw TCP. Nostr discovery needs no API key; restrictive networks may need TURN credentials. Explicit legacy connections remain supported. Local viewing/import works offline.

## People, Faces and Places

Images are analyzed locally for face regions and EXIF GPS coordinates. **Faces**
filters photos with detections; the viewer displays face outlines. **Places**
and an image's **View map** button show embedded coordinates. **People** groups
faces automatically on this device. Name a group to search its photos by person;
move a face or merge groups to correct mistaken matches. Names and descriptors
stay in this browser profile; original bytes are unchanged. See [People](../docs/PEOPLE.md).

The bundled vision model/runtime are cached for offline analysis. Map tiles
require connectivity or an existing browser cache. Images without GPS metadata
are not assigned an inferred location. See the [feature guide](../docs/TRYSTERO_AND_INSIGHTS.md).

## What stays on the laptop

### Automatic filesystem copies

Open **Storage → Save originals to a folder → Choose Pictures or another
folder**. The browser starts its directory picker in Pictures where supported;
you select and authorize the actual destination. Imported and received originals
are then saved there automatically, including backfill of existing non-trashed
photos. The directory handle is remembered in this browser profile.

Use **Allow folder access** if browser permission expires. **Save all originals
now** rechecks files and restores missing original copies under non-conflicting
names. **Stop saving to folder** removes the setting without deleting files.
Chrome/Edge support directory access; other browsers retain individual downloads.
Browsers cannot silently write to the OS Pictures folder or arbitrary typed
absolute paths. External edits and deletions are not synchronized back into the
album; folder copies are preserved when deleting photos inside PeerPhotos.

See [the simple-sharing guide](../docs/EASY_SHARING.md) for profiles, QR invitations
and automatic-sync lifecycle details.

- Original bytes, generated thumbnails, album metadata, invitation keys and settings live in IndexedDB, scoped to the site's **origin and browser profile**.
- Data persists across reloads and browser restarts. After the first online visit, a service worker caches the app shell for offline viewing.
- **Storage → Request storage protection** asks the browser to reduce automatic storage eviction. Granting it does not prevent deliberate site-data deletion.
- Clearing site data, deleting a profile, private browsing, running out of available browser storage, or moving to another origin can affect availability. This is browser-managed local storage, not a separately password-encrypted disk vault.
- Use **Download original** in the viewer to save a normal file. Chrome and Edge also support **Export originals to a folder**, including selected photos. Export skips identical files and uses a new filename if an existing file has different contents, preserving edits outside PeerPhotos.
- Folder export is explicit; synchronization does not silently write to your Downloads/Pictures folder.

Use one stable HTTPS origin for your library. Changing hostname, scheme or port creates a separate browser storage area. Hosting alongside other applications on the same origin gives those applications the same origin-level access; serve code you control.

## Features

Photo timeline, album covers, multi-select organization, favorites, archive/trash/restore, captions, local filename/date/album/person search, People groups and corrections, GPS maps, original downloads, folder export, invitation links, managed WebRTC/TURN and relay configuration, transfer status/cancellation, offline app shell, responsive layout, dark mode, and installable PWA metadata.

Limits match the mobile protocol: 50 MiB per original, 2,000 entries per album and foreground one-peer sessions. Photos and videos can be imported, played/viewed, synchronized and saved to the configured folder. Video/HEIC decoding depends on the browser's codecs; unsupported received originals can still be downloaded. Import requires readable dimensions. Editing, semantic object search and background replication are not implemented.

## Browser relay authentication

Browser WebSockets cannot set an `Authorization` header. They negotiate `peerphotos.browser.v1` and send the relay access token in the first length-prefixed join message **over WSS**, never in a URL. The relay validates it before creating or joining a room, bounds unauthenticated connections, and continues supporting the native clients' header authentication. Server ping/pong keeps waiting browser sessions alive.

This transport wraps the same native PSK handshake, directional HKDF-SHA256/AES-256-GCM records, SHA-256 originals, file-level retry, and durable-save ACK semantics. Browser code uses standard WebCrypto. The relay sees connection metadata and the initial handshake, but no decrypted photo bytes. See [the protocol specification](../docs/PROTOCOL.md).

## Tests

```sh
npm --prefix relay ci
npm --prefix web ci
npm --prefix network ci
./gradlew :core:prepareBrowserInterop
npm --prefix web test
npm --prefix web run build
cd web
npx playwright install chromium
# Install coturn (Ubuntu: sudo apt-get install coturn), or set COTURN_BIN.
npm run test:e2e
```

Unit tests compare crypto against the existing Kotlin/Swift/Python vectors and exercise authentication, scoping, merge/removal behavior, transfer integrity and failed-save ACK handling. Browser tests exercise IndexedDB persistence, photo import/download, album/favorite search, offline viewing and two isolated browser profiles syncing through a local TLS relay.

An additional Playwright test launches the **actual Kotlin `PeerSession` and `RelayTransport`** in a JVM and exchanges multi-chunk PNG originals with Chromium in both directions. It verifies hashes on both ends and browser persistence. The fixture is test-only, uses a generated local certificate, and is not packaged in the Android app. Physical Pixel/iPhone smoke testing remains useful for platform-specific networking and UI behavior.

Managed tests use a local Metered-compatible WSS fixture and actual coturn.
They verify direct and forced-TURN paths, original-byte hashes, and provider
credential entry/invitation sharing. These tests do not authenticate to a live
Metered account.
