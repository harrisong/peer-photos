# PeerPhotos internet relay

A small authenticated WebSocket forwarder for PeerPhotos. It pairs two outbound connections so phones on different Wi-Fi/cellular networks can sync without opening ports on their routers.

**The relay stores no photos.** It forwards end-to-end encrypted records in memory. Both phones must be online with PeerPhotos open. Relay hosting and bandwidth are real costs borne by its operator; this repository does not include a public relay service.

## Deploy with Docker and automatic HTTPS

You need a server reachable on TCP **80 and 443**, Docker Compose, and a DNS hostname pointing to that server. Only the relay host needs inbound ports, not the phones.

On that server, check out/copy the repository and run:

```sh
export RELAY_DOMAIN=relay.your-domain.example
export RELAY_ACCESS_TOKEN=$(openssl rand -hex 32)
docker compose -f relay/compose.yml up -d --build
```

Use your actual DNS name. Keep the generated token in your server's environment/secret management so it is reused when restarting Compose. To inspect it locally for entering into the app, run `printf '%s\n' "$RELAY_ACCESS_TOKEN"` in that shell. Do not include it in public support logs.

Caddy obtains a public TLS certificate and forwards WebSockets to the internal relay container. Its persistent volumes contain TLS/configuration data, not photos. The relay container has a read-only filesystem and no persistent volume. No access-log configuration is enabled.

Check availability:

```sh
curl https://relay.your-domain.example/health
```

Expected: `{"status":"ok"}`.

### Connect the phones

1. Install PeerPhotos 0.3.0 on both devices.
2. On the first phone, open **Sync**, select the album, and tap **Set up relay**.
3. Enter **`wss://relay.your-domain.example/ws`** and the access token.
4. Save and share a fresh album invitation. Joining it installs the same relay settings on the recipient's phone.
5. Both members tap **Internet sync** for that album. They may use different Wi-Fi networks or mobile data.
6. Keep both apps open until they report **Up to date**. The first phone waits for up to five minutes; use **Cancel sync** to stop.

Any member with an original can supply it to another member. The creator is not required after replication. Only one pair can use an album's relay room at a time; sync additional members in later sessions.

### Connect a laptop browser

Update the relay to **0.3.0** (this repository's browser-capable server) and rebuild its container:

```sh
git pull
docker compose -f relay/compose.yml up -d --build
```

Keep the relay domain and access token in the environment used for Compose. Native PeerPhotos 0.3.0 APKs use an Authorization header. The browser uses the `peerphotos.browser.v1` WebSocket subprotocol and supplies the token in its first length-prefixed join message over WSS, because browsers cannot set a custom Authorization header. Tokens are not placed in URLs or cookies.

Open PeerPhotos Web on the laptop, join the phone's album invitation, then start **Sync now** on the laptop and **Internet sync** on the phone. Both use the same relay and end-to-end encrypted peer protocol. Public app hosting stores only HTML/JavaScript/icons; received originals are stored in the laptop's browser database.

Up to eight unauthenticated browser upgrades can wait for first-frame authentication, subject also to the normal global/per-address limits and 15-second join timeout. A browser cannot create or join a room before authenticating. Server ping/pong maintains waiting connections. No cross-site cookie authentication is accepted; a caller must explicitly possess the access token.

## Configuration and limits

| Environment variable | Default / requirement |
| --- | --- |
| `RELAY_ACCESS_TOKEN` | Required, at least 16 characters. Generate 32 random bytes in hex for app compatibility. |
| `PORT` | `8080` inside the container |
| `HOST` | `0.0.0.0` |
| `MAX_CONNECTIONS` | `64` authenticated WebSocket connections |
| `MAX_PER_IP` | `64` in the CLI/Compose setup, including traffic behind Caddy |
| `RELAY_DOMAIN` | Used by Caddy; your publicly reachable DNS hostname |

Limits in `src/server.js`: 8 MiB + 4 bytes per WebSocket message, bounded forwarding buffers, 15-second join timeout, 5-minute room wait, 90-second inactive paired session timeout, 30-minute session duration, and 2 GiB combined forwarding per pair. Interrupted transfers restart at file boundaries; already committed originals are skipped. A photo is limited to 50 MiB in the apps.

The relay access token controls access to server resources. It is separate from each album's encryption capability, and album links intentionally carry it. The relay can observe connection metadata and can refuse service, but it cannot authenticate as an album member or decrypt transfers without the album capability. For a multi-tenant public service, per-user credentials, quotas and operational controls would need further work; this implementation is intended for a private/trusted deployment.

Changing the URL/token requires saving the new album relay settings and sending a fresh invitation. Disabling internet sharing removes that device's relay configuration; it does not revoke an already shared album capability or someone else's copy.

## Development and tests

Node 22+:

```sh
npm --prefix relay ci
npm --prefix relay test
RELAY_ACCESS_TOKEN=local-development-token npm --prefix relay start
```

The development server speaks HTTP/WebSocket on port 8080; production mobile clients require **WSS** with a trusted certificate, so use Caddy or your own TLS reverse proxy to connect a phone. TLS verification is never disabled in the app. Automated Node tests use loopback WebSockets. Kotlin integration tests additionally exercise the production Android transport against a local, explicitly trusted TLS fixture.

See [`../docs/PROTOCOL.md`](../docs/PROTOCOL.md) for framing, room derivation and encryption.
