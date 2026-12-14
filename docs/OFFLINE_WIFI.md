# Fully offline Wi-Fi sharing

PeerPhotos 0.6.0 can introduce peers locally and transfer photos/videos over
WebRTC without reaching Metered, a public signaling relay, STUN or TURN servers.

## Start an offline group

1. Connect the devices to the same Wi-Fi, Ethernet LAN, or phone hotspot.
2. On an Android phone or iPhone, open the album's **Sync → Set up / Edit
   settings**, choose **Offline Wi-Fi**, and save. This phone starts a small
   local WebSocket signaling service. Keep its app open.
3. Share a **fresh invitation** from the album's **Add people** screen. Nearby
   members can scan its QR with their camera. Existing members can rejoin the
   fresh link to replace the album's connection settings without losing files.
4. Photos and videos synchronize automatically while the apps are open. There
   is no automatic-sync checkbox to enable.

Use **Library → Internet sharing → Offline Wi-Fi** to save an offline profile
for new albums. Existing albums retain their own connection until edited.
An invited device can choose **Host this group on this device** to create a
new local endpoint and share a fresh invitation.

## Browser use

Load/install the web app before going offline so its HTTPS app shell is cached.
Current Chrome/Edge support connecting from that secure app to a private
`ws://` endpoint after you grant **local-network access**. The offline setting
accepts a private IPv4 literal, such as `ws://192.168.1.20:48488/v1`.

The phone's host address is included in the invitation. No browser network scan
or provider account is required. If the host's address changes after switching
Wi-Fi, reopen its app and share a fresh link. Browsers that block local `ws://`
connections from HTTPS cannot use this mode; use the native app or a current
Chrome/Edge browser. Browser local-network permission and folder-write permission
are separate permissions.

## How it works

- Android uses an embedded Java-WebSocket signaling server; iOS uses
  Network.framework WebSockets. The regular Android app and iOS use port 48488;
  the Android Sync Test companion uses 48489.
- A host accepts up to 32 concurrent local signaling connections and bounds
  message sizes, message rates and queued output. It stores no original files
  for other members and exposes no photo-download API.
- Signaling carries the existing album-authenticated SDP/ICE envelopes. A LAN
  observer can see connection metadata, but cannot forge valid offers/answers
  without the album secret. Original files use DTLS plus PeerPhotos encryption.
- Offline mode supplies an empty ICE-server list and accepts only local/private
  host candidates. Public signaling endpoints and external STUN/TURN settings
  are rejected for an offline configuration.
- The signaling host must remain reachable to create new connections. Once two
  other peers have a data channel, their current transfer can finish independently
  of signaling. Backgrounding the host stops its local service.
- The current host setup uses private IPv4 addresses. Guest Wi-Fi/client
  isolation can prevent direct connections even on the same network.

Offline invitations use version 3; install 0.6.0 on every participating client.
Managed internet signaling and its TURN fallback remain available as a separate
connection choice.
