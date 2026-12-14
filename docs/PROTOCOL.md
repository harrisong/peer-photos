# PeerPhotos peer protocol v1

Android, iOS and web implement the same PeerPhotos protocol independently, using native networking or browser WebSockets and cryptography. Sessions use a direct TCP stream or an optional internet relay carrying the same framed records. All current clients use `peerphotos-v1` cryptographic domains.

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

The native link is `peerphotos://join?invite=<base64url>`. Invitations may include an optional `relay` object with `url` and `accessToken` string fields. Absent/null means local-network mode only. Opening an invitation creates a local album shell; it cannot retrieve photos from an offline device. A shared album secret is a bearer capability, not a user identity.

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

All times are epoch milliseconds. Identifiers contain 8–80 ASCII letters/digits/underscores/hyphens. Photo IDs are SHA-256 lowercase hex. Filenames are display metadata and never used as filesystem paths.

Album state contains metadata plus an entry map `photoHash → {present, revision}`. Revision is a Lamport `(counter, actor)` pair, ordered first numerically, then by ASCII actor string. Every local mutation increments the maximum clock observed in that album. Metadata and each photo entry merge independently by maximum revision. A removal remains a `present:false` tombstone, preventing stale members from resurrecting it. Explicit re-additions receive newer revisions.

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
