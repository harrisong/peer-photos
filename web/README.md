# PeerPhotos for your laptop

A local-first browser app that views and synchronizes original photos with the native Android and iOS apps. React renders the web interface; mobile apps continue using SwiftUI and Jetpack Compose.

## Run locally

Node 22.12+:

```sh
npm --prefix web ci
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

1. Use PeerPhotos 0.3.0 on the phone and put photos into a shared album.
2. Configure an internet relay for that album, using [the relay instructions](../relay/README.md). Use the browser-capable 0.3.0 relay from this repository.
3. Share the album invitation from the phone and paste it into **Join album** on the laptop. Invitations containing relay settings configure the browser automatically.
4. On your phone, open **Sync → select album → Internet sync**.
5. On the laptop, open **Sync devices**, select the same album, and click **Sync now**.
6. Keep both apps open until **Up to date**. Received originals are committed to the laptop's IndexedDB storage before acknowledging a saved copy.

Sync is bidirectional: photos you import into the album on the laptop transfer back to the phone. Subsequent sessions skip already saved originals. Album titles and add/remove entries use the same Lamport/tombstone merge rules as the native apps.

Browsers cannot browse Bonjour/Android NSD or open the native raw TCP listener. Browser sessions therefore use the relay even when both devices are on the same Wi-Fi. The relay is optional for local viewing/import, but required for browser-to-phone synchronization in this version. No public relay or managed TURN integration is preconfigured.

## What stays on the laptop

- Original bytes, generated thumbnails, album metadata, invitation keys and settings live in IndexedDB, scoped to the site's **origin and browser profile**.
- Data persists across reloads and browser restarts. After the first online visit, a service worker caches the app shell for offline viewing.
- **Storage → Request storage protection** asks the browser to reduce automatic storage eviction. Granting it does not prevent deliberate site-data deletion.
- Clearing site data, deleting a profile, private browsing, running out of available browser storage, or moving to another origin can affect availability. This is browser-managed local storage, not a separately password-encrypted disk vault.
- Use **Download original** in the viewer to save a normal file. Chrome and Edge also support **Export originals to a folder**, including selected photos. Export skips identical files and uses a new filename if an existing file has different contents, preserving edits outside PeerPhotos.
- Folder export is explicit; synchronization does not silently write to your Downloads/Pictures folder.

Use one stable HTTPS origin for your library. Changing hostname, scheme or port creates a separate browser storage area. Hosting alongside other applications on the same origin gives those applications the same origin-level access; serve code you control.

## Features

Photo timeline, album covers, multi-select organization, favorites, archive/trash/restore, captions, local filename/date/album search, original downloads, folder export, invitation links, relay configuration, transfer status/cancellation, offline app shell, responsive layout, dark mode, and installable PWA metadata.

Limits match the mobile protocol: 50 MiB per original, 2,000 entries per album and foreground one-peer sessions. HEIC/HEIF originals can be saved from peers even when the browser cannot preview them; download them to view with a supported desktop application. Import requires readable dimensions. Video, editing, semantic/face search and background replication are not implemented.

## Browser relay authentication

Browser WebSockets cannot set an `Authorization` header. They negotiate `peerphotos.browser.v1` and send the relay access token in the first length-prefixed join message **over WSS**, never in a URL. The relay validates it before creating or joining a room, bounds unauthenticated connections, and continues supporting the native clients' header authentication. Server ping/pong keeps waiting browser sessions alive.

This transport wraps the same native PSK handshake, directional HKDF-SHA256/AES-256-GCM records, SHA-256 originals, file-level retry, and durable-save ACK semantics. Browser code uses standard WebCrypto. The relay sees connection metadata and the initial handshake, but no decrypted photo bytes. See [the protocol specification](../docs/PROTOCOL.md).

## Tests

```sh
npm --prefix relay ci
npm --prefix web ci
./gradlew :core:prepareBrowserInterop
npm --prefix web test
npm --prefix web run build
cd web
npx playwright install chromium
npm run test:e2e
```

Unit tests compare crypto against the existing Kotlin/Swift/Python vectors and exercise authentication, scoping, merge/removal behavior, transfer integrity and failed-save ACK handling. Browser tests exercise IndexedDB persistence, photo import/download, album/favorite search, offline viewing and two isolated browser profiles syncing through a local TLS relay.

An additional Playwright test launches the **actual Kotlin `PeerSession` and `RelayTransport`** in a JVM and exchanges multi-chunk PNG originals with Chromium in both directions. It verifies hashes on both ends and browser persistence. The fixture is test-only, uses a generated local certificate, and is not packaged in the Android app. Physical Pixel/iPhone smoke testing remains useful for platform-specific networking and UI behavior.
