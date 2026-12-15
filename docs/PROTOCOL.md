# PeerPhotos peer protocol v1

Android, iOS and web implement the same PeerPhotos protocol independently. Sessions use a direct TCP stream, a reliable WebRTC data channel, or an optional WSS relay carrying the same framed records. All current clients use `peerphotos-v1` cryptographic domains.

## Discovery and invitation

Bonjour/DNS-SD service type: `_peerphotos._tcp` (Android API spelling: `_peerphotos._tcp.`). A foreground native app advertises `PeerPhotos-<first 8 chars of device UUID>` on an ephemeral TCP port. Advertising contains no album name, photo metadata, or invitation secret. Members select a nearby device and album.

Invitations are UTF-8 JSON encoded as unpadded URL-safe Base64:

```json
{
  "version": 1,
  "album": {
    "id": "album-fixture-0001",
    "title": "Summer",
    "description": "",
    "createdAt": 1700000000000,
    "revision": { "counter": 1, "actor": "device-aaaaaaaa" },
    "entries": {}
  },
  "secret": "<32 random bytes as 64 lowercase hex characters>"
}
```

The native link is `peerphotos://join?invite=<base64url>`. Version 1 invitations may include a `relay` object with `url` and `accessToken`. Version 2 carries managed `webrtc` settings instead: `publishableKey`, `iceServers`, `signalingUrl` (default `wss://rms.metered.ca/v1`), `channelPrefix` (default `peerphotos-`), and `forceRelay` (default false). Each ICE entry contains a `urls` array and optional `username`/`credential`; TURN URLs require both. Configurations are mutually exclusive. Without either, internet sharing needs setup. Opening an invitation creates a local album shell; it cannot retrieve photos from an offline device. A shared album secret is a bearer capability, not a user identity.

Version 3 carries offline `webrtc` settings with `localOnly:true`, a private IPv4
`ws://…/v1` endpoint, optional `localHostId`, empty `publishableKey`/`iceServers`,
and `forceRelay:false`. A native host restarts its local service while foregrounded.
The in-memory service implements the same welcome/subscribe/presence/publish/send
envelope; clients keep the same album-secret MAC verification and peer crypto.
No external signaling or ICE service is contacted. Public/srflx/relay trickled
candidates are rejected in offline mode; local host/mDNS candidates are accepted.

## Managed signaling and WebRTC

### Trystero discovery (0.8)

Version-4 invitations carry a `trystero` object: `strategy` (`nostr` or
`ws-relay`), `relayUrls`, `iceServers`, `forceRelay`, and `localOnly`. Connection
settings are mutually exclusive with `relay` and `webrtc`. Empty Nostr URLs use
Trystero's public relay pool; custom URLs require WSS. A local-only custom relay
requires private IPv4 WS URLs, no ICE services and no forced TURN.

All platforms run the same pinned Trystero 0.27 networking module with app ID
`harrisong/peer-photos/v1`. Its room ID is lowercase hex
`SHA256(UTF8("peerphotos-trystero-v1|" + albumId + "|" + secretHex))`.
The album secret is also the Trystero room password. Endpoint identities are
ephemeral (`identity:"none"`); stable PeerPhotos device identities continue to
come from the authenticated inventory. Room admission is bounded at 64 users.

Trystero supplies encrypted SDP discovery and WebRTC channels. The lower
Trystero peer ID proposes a session using `peerphotos-link-v1`; messages contain
`type` (`offer`, `accept`, `busy`, `finish`, `finished`), a fresh UUID `session`,
and the stable `deviceId`. Both endpoints reserve their app-wide transfer slot
before accepting the session. Busy peers retry through the foreground scheduler.

`peerphotos-bytes-v1` carries at most 65,536 bytes per action, targeted only at
the selected peer, with its session UUID as metadata. The receiver gates size,
peer and session before accepting data. Actions form the unchanged framed
PeerPhotos byte stream documented below. The room's incoming-action budget is
256 KiB; the application stream queue is bounded to one maximum original plus
inventory overhead. Neither Face/GPS annotations nor original-file metadata is
published into Trystero signaling messages.

The native bridge accepts only bounded JSON from its bundled runtime and forwards
data to native PeerSession/storage. It does not download scripts or load remote
HTML. Cancellation closes transports and releases reservations; a subsequent
join waits for the previous room to leave. Signaling failures after a data channel
connects do not interrupt an otherwise healthy transfer. A short finish handshake
drains the final protocol records before closing.

The following Metered envelope remains supported for explicit legacy connections
and the existing fully offline phone-hosted signaling mode.

Metered JSON WebSockets carry signaling only, authenticated using a publishable
key as the documented `?key=…` query parameter over WSS. Subscribe to:

`channelPrefix + hex(HMAC-SHA256(rawAlbumSecret, UTF8("peerphotos-webrtc-room-v1|" + albumId)))`.

Clients exchange signed broadcast `hello` messages with `{"deviceId":"…"}`
payloads. The lower ASCII provider-assigned peer ID initiates an offer. SDP
(`{"sdp":"…"}`), ICE (`candidate`, `sdpMid`, `sdpMLineIndex`), answers and busy
responses use direct `send`. Messages received as `message` or `direct` must
match provider-stamped sender, local recipient and album channel.

An envelope contains `version:1, channel, from, to, session, kind, sequence,
payload, mac`. `payload` is a JSON **string**. `to` is `*` for hello and the
recipient peer ID otherwise. Session IDs are fresh random IDs; sequence numbers
increase across all outgoing signals on that connection. Reject replayed
sequences, invalid MACs and wrong-session answers/ICE. The MAC is lowercase
hex HMAC-SHA256 with the raw album secret. Its byte input is:

`UTF8("peerphotos-signal-v1\n") || lengthPrefixed(channel, from, to, session, kind, decimalSequence, payload)`

Each field is UTF-8 encoded and prefixed with its decimal **byte** length and
colon (no other separator). Kotlin, Swift and JavaScript assert an independent
Python fixture: channel suffix
`b35892b4adadec33879c668cc19595d7dc4f8f84fb2407e9229400e6c4825237`,
and hello MAC `72564cda74b4ecb90102fc2f121481d4dfcbf83efd98ceea4e167753863ac101`
for the album/secret below, prefix `peerphotos-`, sender `peer-alpha`, recipient
`*`, session `session-aaaaaaaa`, sequence `1`, and payload
`{"deviceId":"device-aaaaaaaa"}`.

Buffer local ICE until its SDP has been sent and remote ICE until remote SDP
is set. ICE uses configured servers or `welcome.metadata.iceServers`. The
`forceRelay` setting maps to WebRTC's relay-only ICE policy. Only a reliable,
ordered binary data channel named `peerphotos-v1` is used; no media tracks or
camera/microphone capture are created.

The data channel concatenates binary fragments into the framed byte stream
below. Senders fragment at 12,000 bytes and apply buffered-amount backpressure.
Receivers bound queued data; RTC message boundaries do not identify protocol
records. The photo handshake, encryption and durable-save ACKs are unchanged.
After protocol completion, text markers `peerphotos-finish-v1` and
`peerphotos-finish-ack-v1` provide a bounded (three-second) drain handshake
before disposing the connection. No photo content travels through signaling.

## Internet relay envelope

See [`../relay/README.md`](../relay/README.md) for deployment. Clients connect to the configured `wss://<host>/ws` with HTTP `Authorization: Bearer <accessToken>`. Certificate/hostname validation is required. A token is 16–256 printable ASCII characters; URLs reject userinfo, query credentials and fragments.

WebSocket messages are binary and contain the same length-prefixed records as TCP. First, each client sends a 4-byte-length-prefixed UTF-8 JSON join message:

```json
{"type":"join","version":1,"room":"<64 lowercase hex>","deviceId":"<local device ID>"}
```

Browser clients negotiate the WebSocket subprotocol `peerphotos.browser.v1` without an Authorization header and add `"accessToken":"<relay token>"` to this first join message. Relay 0.3.0 verifies it before room lookup or admission. The token never appears in the URL, and cookie authentication is not used. Non-browser clients continue using header authentication and the original join payload. Anonymous browser upgrades are capped (eight pending by default) and expire after 15 seconds; server ping/pong keeps established waiting connections alive.

`room = hex(HMAC-SHA256(rawAlbumSecret, UTF8("peerphotos-relay-v1|" + albumId)))`.

The first client receives `{"type":"waiting"}`. Once another distinct device joins the room, the first receives `{"type":"paired","role":"server"}` and the second receives `{"type":"paired","role":"client"}`. These responses are also length-prefixed binary messages. Both then execute the peer handshake below. The room identifier is not an encryption key. Server role assignments do not replace peer authentication.

The relay forwards subsequent binary messages without parsing the peer protocol. It can observe client IPs, room/device IDs, the album ID/nonces in the initial peer handshake, transfer sizes and timing, but receives no album title, secret, filenames or decrypted originals. Internet responders reject handshakes for an album other than the one selected locally, even if a relay reroutes a connection. An active room admits exactly two devices. It is deleted when either disconnects. Initial join timeout is 15 seconds; waiting is 5 minutes; paired inactivity is 90 seconds; session duration is 30 minutes; combined forwarded bytes are capped at 2 GiB per session. Reconnect skips complete originals.

Cross-language room fixture for the album/key below: `61d9f04dcf917993e8cc7c7f5b2bb7b0070195a1ff39779e0c2222bf97799a81`.

## Framing and handshake

All peer frames: **4-byte unsigned big-endian length, followed by exactly that many bytes**. Reject zero/negative/oversized lengths before allocating. Plain handshake frames are limited to 4,096 bytes. Encrypted control frames are limited to 8 MiB; chunk frames to 65,553 bytes. Socket/operation inactivity timeout: 60 seconds, except the initial relay pairing wait.

1. Client sends plaintext JSON `{"version":1,"albumId":"…","nonce":"<16 random bytes in hex>"}`.
2. Server resolves the **already joined** album. Unknown albums are rejected. It sends `{"nonce":"<fresh 16-byte nonce in hex>","proof":"<HMAC in hex>"}`.
3. Client verifies the server proof and sends `{"proof":"<client HMAC in hex>"}`. Server verifies it before receiving/sending any inventory.

HMAC-SHA256 uses the raw 32-byte album secret. Input is UTF-8, with literal pipes:

```text
peerphotos-v1|<server or client>|<albumId>|<clientNonceHex>|<serverNonceHex>
```

Session directional AES-256 keys are RFC 5869 HKDF-SHA256:

- IKM: raw album secret.
- Salt: raw client nonce concatenated with raw server nonce (32 bytes).
- Info: UTF-8 `peerphotos-v1/client-to-server` or `peerphotos-v1/server-to-client`.
- Output length: 32 bytes.

This is PSK authentication and does not provide forward secrecy if the album secret is later compromised. Use trusted invitation delivery. No cryptographic audit is claimed.

## Encrypted records

After authentication, all framed payloads are AES-256-GCM ciphertext plus its 16-byte tag. Nonces are implicit: four zero bytes followed by the **8-byte big-endian sequence counter**. Each direction starts at zero and increments once per record. Separate directional keys prevent nonce reuse across directions. Associated authenticated data is UTF-8 `peerphotos-v1`. Altered, replayed, out-of-order, or cross-direction records fail authentication.

Decrypted record types:

- `0x01` + UTF-8 JSON control message.
- `0x02` + 1–65,536 raw photo bytes.

## Sync sequence

1. Client sends `{"type":"inventory","inventory":{device,album,photos}}`.
2. Server validates scope and limits, merges album state, and sends its current local inventory.
3. Client merges album state and pulls every missing active photo advertised by the server.
4. Client sends `{"type":"turn"}`.
5. Server pulls missing active originals advertised by the client's initial inventory.
6. Server sends `{"type":"done"}`. Client responds with the same; both close.

For each photo:

1. Puller sends `{"type":"get","id":"<sha256>"}`.
2. Sender checks that this photo was offered and is still in the album, and sends `{"type":"start","id":"…"}`.
3. Sender streams encrypted binary chunk records. The inventory declares the exact byte count.
4. Sender sends `{"type":"end","id":"…"}`.
5. Puller validates byte count and SHA-256, saves the original atomically, and commits its catalog entry.
6. Puller sends `{"type":"ack","id":"…"}`. Only then does the sender record a remote copy.

Each session has at most one in-flight photo and one peer; OS send completion/backpressure controls throughput. Originals are capped at 50 MiB and buffered one at a time. Reconnect resumes at the **file level**, not the byte/chunk level. A failed hash or disk save never receives an ACK.

An inventory claiming an already-local file records a *last-seen copy observation*; that is a peer claim, not a live audit of remote storage. Local trash is not advertised. Requests for private/out-of-album photos are rejected. Duplicate metadata IDs, duplicate requests, unexpected transitions and malformed fields end the session.

## Catalog semantics

Catalog format 3 adds optional local `insights` with a model version, normalized
top-left face rectangles, GPS latitude/longitude/altitude and an analysis error
when relevant. These are derived from each saved original and never sent as
inventory extensions. Late analysis updates modify an existing photo row only.
The original and its content hash do not change. Browser database connection
version 3 gates older writers during the Trystero settings migration.

Version 0.6 accepts video MIME types `video/mp4`, `video/quicktime`, `video/webm`,
`video/3gpp`, `video/x-matroska`, and `video/x-m4v`, using the existing PhotoInfo
dimensions, byte count, content hash and 50 MiB limit. No live media tracks are
used; videos are original binary files over the reliable data channel. Older
clients may reject video inventories, so all video-sharing peers need 0.6.0.
Local album deletion and connection defaults are not replicated album operations.

All times are epoch milliseconds. Identifiers contain 8–80 ASCII letters/digits/underscores/hyphens. Photo IDs are SHA-256 lowercase hex. Filenames are display metadata and never used as filesystem paths.

Album state contains metadata plus an entry map `photoHash → {present, revision, purged?}`. Revision is a Lamport `(counter, actor)` pair, ordered first numerically, then by ASCII actor string. Every local mutation increments the maximum clock observed in that album. Metadata and ordinary photo entries merge independently by maximum revision. A membership removal remains a `present:false` tombstone, preventing stale members from resurrecting it. Explicit re-additions receive newer revisions.

### Permanent album deletion capability (0.7)

Inventories add `capabilities:["album-purge-v1"]`. An absent list means an older
client. Updated clients reject inventories from a client without this capability
when either local or remote album contains purged entries. This prevents a
successful sync from implying deletion support on older apps; an old initiator
cannot receive a new responder's inventory for a purged album. A new initiator's
first inventory may reach an old responder before capability rejection. Older
clients do not delete their originals and must be updated.

`purged:true` requires `present:false`. It dominates every non-purged entry,
regardless of revision; between two purged entries the higher revision wins.
Purges are never converted back to ordinary entries or garbage-collected. The
2,000-entry bound includes all tombstones. Album secrets remain the authorization
boundary: any member can purge any known item in that album.

Catalog format 2 adds **local-only** per-original `sharedWith` album grants and
`retained` intent, plus a native `pendingPurges` file-deletion journal. Inventories
only advertise originals granted to that album; a peer naming a locally-private
hash cannot cause it to be uploaded or erased. Importing directly into an album,
adding it locally, or durably receiving its bytes grants that album access.
Importing independently, local ordinary membership removal, or leaving an album
retains a personal copy. Migration infers grants from prior album entries and
retains originals outside active albums.

On a **newly learned** purge, delete the app-owned original/thumbnail only if it
was granted to this album, has no active membership in any local album, and is
not independently retained. The requesting device may remove its otherwise
unneeded retained copy too. Processing only new markers protects a later
independent import from repeated deletion. Other albums and external filesystem
copies are never erased by this operation.

The browser upgrades its existing `peerphotos-browser-v1` database to connection
version 2, waiting for older open tabs to close before migration. Old code opens
version 1 and cannot reopen the upgraded database, so an already-running old
membership writer cannot silently drop new purge fields in the same vault.

Native catalog removal and pending journal entries commit before file removal;
startup and inventory merge drain the journal. Browser deletion is one strict
read/write transaction over catalog, originals and thumbnails. Receiving a file
includes the album ID and checks current purge state under the same commit lock
or transaction. If deletion commits before the receipt save, that late transfer
cannot recreate the entry or receive an ACK. An ACK records a completed durable
save, not a promise against subsequent deletion. Senders check purges between chunks;
deletions learned after a transfer finishes take effect on the next sync.

The album secret and local replica observations are never included in wire album state. Device names are self-asserted display names. All album-capability holders are equal contributors. Private favorite/archive/trash state never appears in inventories. Captions travel only as first-import metadata; later local caption edits are not a shared conflict-resolution stream.

## Cross-language crypto fixture

Generated independently with Python `hmac`, `hashlib`, and `cryptography.AESGCM`; asserted in both native-language test suites:

```text
secret       = 0000000000000000000000000000000000000000000000000000000000000001
clientNonce  = 11111111111111111111111111111111
serverNonce  = 22222222222222222222222222222222
albumId      = album-fixture-0001
clientKey    = c02de53c7789f62c198191d469e3d54d6bae92ff630f4c26608b784e933b8ddb
serverProof  = 426dab36ded0c6bdaab93d0ee987431df895f5cfcc2ed920b52b8f8142fd9eb1
plaintext    = 017b2274797065223a22646f6e65227d
sequence     = 0
cipher + tag = 8c6df8b3e9d512b5a7d9ba9311f62bffe8371b6909e08784ae10f205514b8b74
```
