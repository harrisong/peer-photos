# Managed WebRTC and TURN

PeerPhotos 0.6.0 on Android, iOS and web can connect using **Metered Realtime
Messaging** for signaling and standard **STUN/TURN** for network traversal.
You need provider credentials, but do not need to run a PeerPhotos server.

## Set up an album

For one-time setup, use **Library → Internet sharing** (web: **Storage**).
You can reuse the connection from an existing working album. New albums inherit
the saved profile; joined albums carry their own configuration. Use **Add
people** to share the HTTPS link or QR code. Automatic foreground sync is on
by default. See [the simple-sharing guide](EASY_SHARING.md).

1. In Metered, create a **Realtime Messaging publishable key** beginning with
   `pk_live_`. Enable **Publish, Subscribe, Presence and Send**, and allow the
   channel pattern **`peerphotos-*`**. If the provider offers origin restrictions,
   include your web app's origin and allow native clients without an Origin
   header. A TURN-only account credential is not a signaling key.
2. In PeerPhotos, select an album under **Sync → Set up / Edit settings →
   Managed WebRTC**. Paste that key into the signaling-key field.
3. Configure TURN using one of these modes:
   - **Automatic / supplied ICE servers:** reads `metadata.iceServers` from the
     provider's welcome message. Availability depends on provider/account
     configuration. If none are supplied, use fields or JSON instead.
   - **TURN fields:** copy `urls` into **TURN / STUN URLs**, one URL per line;
     copy `username` into **TURN username** and `credential` into **TURN
     credential (password)**. Keep the complete `turn:` or `turns:` URL,
     including port and `?transport=…`. These three values configure TURN;
     the signaling key is a separate value.
   - **ICE JSON:** paste the complete provider object, array, or
     `{"iceServers":[…]}` wrapper. This preserves multiple servers with
     different credentials. Both a string and array are accepted for `urls`.
4. Save and share a **fresh invitation**. It includes the connection settings,
   so other members need only join the album.
5. Keep both apps visible until **Up to date**. Synchronization is automatic;
   no checkbox or two-device button sequence is needed.

Example ICE JSON (replace the example values with your provider's values):

```json
[
  { "urls": "stun:stun.example.com:3478" },
  {
    "urls": ["turn:turn.example.com:3478?transport=udp", "turns:turn.example.com:443?transport=tcp"],
    "username": "your-turn-username",
    "credential": "your-turn-password"
  }
]
```

Do not paste an account secret (`sk_…`) or TURN REST API key into either the
signaling or TURN-password field. PeerPhotos accepts ready-to-use TURN
credentials, not an API key used to fetch them. When manually entered
credentials expire, obtain fresh ones, update settings and re-share the link.
Automatic credentials are resolved anew when signaling connects.

## Connection behavior

- WebRTC ICE selects a direct device-to-device path when possible; otherwise
  it uses TURN. Status shows **Direct WebRTC**, **TURN relay**, or **WebRTC**
  while path statistics are unavailable.
- **Advanced → Force TURN relay** is useful for testing provider credentials
  and networks that require relaying. It forces all photo traffic onto TURN.
- The default signaling endpoint is `wss://rms.metered.ca/v1` and channel
  prefix is `peerphotos-`. A custom endpoint must implement the documented
  Metered JSON protocol; it is not the address of a PeerPhotos WSS relay.
- Waiting is bounded to approximately five minutes; negotiation and inactive
  transfers also time out. Reconnect skips originals already saved.
- One session connects two album members. Repeat sync for additional members.
  Use 0.6.0 on each participant for videos and offline invitations. Version 0.4.0
  clients can still use the encrypted transport with manual sync.

## Privacy, sharing and costs

The signaling service exchanges authenticated connection messages (SDP/ICE,
opaque album channel, peer/device identifiers). It can see connection metadata
and candidate addresses. Photos and their metadata use the existing encrypted
PeerPhotos protocol over a reliable WebRTC data channel. TURN forwards encrypted
packets and does not provide a photo library or offline retrieval service.

Invitations include the album capability, publishable signaling key and any
manual TURN credentials. Share them with intended members. Provider key and
TURN usage limits/billing apply even though PeerPhotos has no hosted photo
storage. No provider account or credentials are bundled with the app.

Native LAN sync and the **Self-hosted PeerPhotos relay** choice remain available.
See [the relay guide](../relay/README.md) for that separate connection method.

For WebRTC with no internet access, choose [Offline Wi-Fi](OFFLINE_WIFI.md).
Managed connections can also use direct host/STUN paths without TURN; only
Force TURN requires supplied TURN credentials.

## Verification

Automated fixtures implement Metered's documented JSON WebSocket protocol.
Browser tests transfer originals directly and through a real local coturn
server, and assert hashes and selected ICE paths. Native SDK tests run in CI.
A live Metered account has not been tested because no account credentials were
provided. In particular, automatic ICE delivery should be confirmed for your
account; manual TURN configuration is supported independently.

Provider references:
[wire format](https://www.metered.ca/docs/realtime-messaging/protocol/wire-format/),
[authentication](https://www.metered.ca/docs/realtime-messaging/protocol/authentication/),
[no-backend signaling guide](https://www.metered.ca/docs/realtime-messaging/guides/integrations/webrtc-signalling-no-backend/).
