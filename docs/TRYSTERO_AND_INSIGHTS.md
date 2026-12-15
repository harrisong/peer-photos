# Trystero, Faces and Places (0.8.0)

## Peer discovery

New albums use **Trystero** automatically. Share the album's invitation and keep
the apps open. Public Nostr relays introduce peers without an account or API key;
WebRTC carries the original-file session between the devices. The album secret
protects discovery and PeerPhotos still authenticates and encrypts its framed
original-file protocol, including durable-save acknowledgements and deletion
tombstones.

**Library → Internet sharing** on phones, or **Storage → Internet sharing** on
web, configures discovery. Choose public Nostr relays or provide custom Nostr
URLs. **Custom Trystero relay** uses the `@trystero-p2p/ws-relay/server` protocol;
it is a signaling service, with no photo storage. Advanced STUN/TURN JSON accepts
`urls`, `username` and `credential`; restrictive networks can require TURN.
**Force TURN** requires actual TURN credentials. Public discovery does not supply
a free TURN account.

The phone interfaces remain Jetpack Compose and SwiftUI. A bundled Trystero
0.27.0 networking runtime runs in a private WebView/WKWebView, forwarding bounded
byte chunks to the native PeerSession implementation. Android serves packaged
assets through its WebView client; iOS serves only those static assets on
loopback. No remote page or script is loaded into the bridge. Connections close
when the app backgrounds. One active original-file session per device is
reserved across all albums.

**Offline Wi-Fi** continues to use phone-hosted local signaling and empty ICE
server lists, with the existing native WebRTC adapters. See [OFFLINE_WIFI.md](OFFLINE_WIFI.md).
Legacy Metered and PeerPhotos relay invitations can still be joined explicitly.

### Upgrade existing albums

Catalog format 3 moves existing online Metered/unconfigured albums to Trystero,
retaining album IDs, secrets, membership, deletion markers and explicit ICE
credentials. Offline Wi-Fi and self-hosted PeerPhotos relay settings are kept.
New Trystero invitations use version 4. Update all members to 0.8.0 and share a
fresh invitation after changing connection settings. If an old setup relied on
Metered to supply temporary TURN credentials, configure those credentials in
Trystero when the network needs them.

The browser upgrades its existing database connection to version 3. Close older
PeerPhotos tabs if prompted, then retry. Originals are migrated in place.

## Facial detection

Existing, imported and received image originals are indexed locally while the
app is open. **Faces** shows photos containing detected faces. Opening an image
shows face-region outlines; its details report the detected count. From 0.9.0,
[People](PEOPLE.md) also groups faces automatically and lets you name or correct
the groups. Models and image quality can produce missed faces or false detections.

- Android uses its on-device face detector; iOS uses Vision.
- Web uses a bundled BlazeFace model and a pinned MediaPipe JavaScript build
  without usage telemetry. Its code/model are cached with the app for offline
  analysis. Initial caching needs connectivity.
- Results remain local catalog annotations. No image or face descriptor is
  uploaded to a vision service. Original bytes and hashes are unchanged.
- Unsupported images show analysis unavailable; **Retry face analysis** retries
  when the original/model is available. Video originals keep their existing
  playback/sync behavior; this index analyzes still images.

## Geographical metadata

**Places** displays photos with embedded GPS latitude/longitude. An image's
details also offer **View GPS map**, including numeric coordinates and altitude
when present. Android uses MapLibre/OpenFreeMap, iOS uses MapKit, and web uses
Leaflet/OpenStreetMap. Base-map tiles need internet or an existing provider cache;
the coordinates and local analysis are retained offline.

GPS is read from the stored image's metadata, never inferred from the picture or
the phone's current location. Android may request access to image-location
metadata when importing. Some galleries/pickers strip GPS tags; a file without
those tags has no map location. Reimport the unredacted original if needed.
Zero-degree latitude or longitude is valid metadata.

Face/GPS annotation writes check that the original still exists in the catalog,
so a late background result cannot recreate an item deleted for everyone.
Derived annotations are not extra inventory fields; recipients analyze their
own copy of the original.

Web OSM tile requests send the app's origin as their HTTP Referer, retain normal
browser caching and request tiles for the viewed map only. GPS indexing updates
markers without automatically panning through new regions; **Show all locations**
fits the viewport when requested. Tiles are not included in offline prefetching.

## Building

Node 22+ is required for the bundled networking code. Android's Gradle pre-build
task runs the locked `network` install/build. Before generating the iOS project:

```sh
npm --prefix network ci
npm --prefix network run build
xcodegen generate --spec ios/project.yml --project ios
```

For web development, install both `network` and `web` packages before running
Vite. The development server also serves the local vision assets. No provider
keys are required to build. See [THIRD_PARTY.md](THIRD_PARTY.md) for licenses and
the pinned model source.
