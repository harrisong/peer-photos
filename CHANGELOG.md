# Changelog

## 0.9.0

- Refreshed the original app logo with layered photo cards, an indigo sky and mint sun. Added matching web, iOS, Android adaptive/themed and store icons with editable Apache-2.0 SVG sources.
- Added automatic on-device face grouping and People galleries on Android, iOS and web. Name people once and find their photos with local name search.
- Added per-face reassignment, separate-person correction and group merging. Manual corrections take precedence over in-flight matching.
- Bundled aligned 128-dimensional face descriptors and landmark/recognition models for offline matching. Names, descriptors and assignments remain local; originals and encrypted transfers are unchanged.
- Added catalog-format-4 migration, stale-result/deletion guards, correction persistence, native model integration tests and browser offline/no-analytics checks.
- Fixed web OpenStreetMap tile-policy identification with an origin-only Referer, normal caching and explicit viewport fitting. GPS indexing preserves the current map camera.

## 0.8.0

- Added Trystero 0.27 peer discovery with public Nostr relays, optional custom discovery relays and configurable STUN/TURN. Native phone UIs use a bundled networking bridge and the existing encrypted original-file protocol.
- Added local facial detection, face outlines and a Faces collection on Android, iOS and web.
- Added EXIF GPS indexing and Places maps with coordinates/altitude; originals remain byte-for-byte unchanged.
- Added catalog-format-3 migration and version-4 invitations while retaining offline Wi-Fi and explicit legacy connection support.
- Bundled browser vision assets for offline inference and pinned the vision SDK to a telemetry-free build.
- Added native/browser face and GPS fixtures, rotated-image and zero-coordinate coverage, Trystero signaling/transfer tests and dependency-license assets.

## 0.7.0

- Added automatic Android GitHub Release checks, unmetered background downloads, and a native installer handoff in Library. APKs are checked against package/version/build metadata, SHA-256 and the installed signing certificate. Regular and Sync Test updates remain separate.
- Added **Delete for everyone** for photos and videos in shared albums on Android, iOS and web, including browser multi-selection. Permanent album-scoped tombstones reach offline members through later peer sync and defeat stale/concurrent re-additions.
- Delete unneeded app-owned originals after durable deletion commits; retain files used in other albums and independently kept copies. Gallery sources and exported/filesystem copies are preserved.
- Added shared-delete capability checks, catalog migration, per-album original grants and native deletion recovery journals. Updated clients refuse completed sync with older clients for albums containing permanent deletions.
- Added updater policy, offline/conflict, in-flight transfer, cross-tab transaction and native/browser deletion coverage.

## 0.6.0

- Made foreground synchronization always automatic; removed its checkbox and retired old paused-album preferences.
- Added fully offline Wi-Fi WebRTC with phone-hosted local signaling, private/local ICE candidates, and version-3 invitations. No Metered or external STUN/TURN service is needed in this mode.
- Added local album deletion while preserving original files and other members' albums.
- Added video selection, metadata, thumbnails, original-file synchronization/export, and native/browser playback for supported codecs.
- Added offline secure-origin browser tests against the production Android signaling server, video-byte verification, and native offline/video tests.

## 0.5.0

- Added reusable internet connection profiles for new albums and one-tap reuse of existing working settings.
- Added Add people screens, shareable HTTPS invitations, QR codes, and last-synced device lists.
- Added automatic foreground synchronization with per-album pause, lifecycle cancellation, and queued/retried peer connections.
- Added Android phone-photo discovery/folders, selected-photo permissions, direct album import, and Gallery → Share → PeerPhotos.
- Added optional automatic browser filesystem saving, a Pictures-first folder picker, persistent directory handles, permission recovery, and edit-preserving backfill.
- Added native auto-sync/media-import tests and browser auto-sync, profile, QR and filesystem tests.

## 0.4.0

- Added native Android/iOS and browser WebRTC data channels with direct ICE paths and TURN fallback.
- Added managed Metered Realtime signaling with album-authenticated SDP/ICE and bounded connection lifecycle.
- Added publishable-key settings, automatic ICE, TURN URL/username/credential fields, JSON import and Force TURN.
- Added version-2 invitations carrying managed settings and connection-path status.
- Preserved encrypted original transfers, durable-save acknowledgements, reconnect deduplication, LAN sync and self-hosted relay choice.
- Added real TURN browser tests, shared signing vectors and native SDK integration tests in CI.

## 0.3.0

- Added a local-first laptop web app with a photo timeline, albums, favorites, archive/trash, captions, search, original downloads and safe folder export.
- Added IndexedDB original storage, storage-persistence controls and an offline PWA app shell.
- Implemented the native encrypted peer protocol in WebCrypto, including bidirectional synchronization, integrity verification, durable-save acknowledgements and reconnect deduplication.
- Added browser-compatible first-frame relay authentication and connection limits while preserving native header-auth compatibility.
- Added real-browser tests, including original-file transfers through the production Kotlin Android protocol and WSS transport.
- Standardized app IDs, storage, discovery, links and cryptographic domains on PeerPhotos. All clients use `peerphotos-v1`; compatibility aliases were removed.
- Native APKs, the web app and relay are version 0.3.0.

## 0.2.0

- Renamed the project, launcher, native UI, iOS scheme and invitation page to **PeerPhotos**.
- Added `peerphotos://` album invitations.
- Added optional internet syncing through an authenticated secure-WebSocket relay, with end-to-end encrypted peer transfers and no server-side photo storage.
- Added per-album relay settings, invitation-carried connection details, waiting/cancel status and the Sync tab.
- Included a self-hostable relay, Docker/Caddy HTTPS deployment, bounds/timeouts and integration tests.

## 0.1.0

- Initial native Android/iOS implementation with local photo organization, shared album links and direct local-network synchronization.
