package app.peerphotos.core

import kotlin.test.*

class TrysteroConfigTest {
    @Test fun `version four invitation carries Trystero discovery and private room capability`() {
        val album = Album(AlbumState("album-trystero-01", "Shared journey", createdAt = 1700000000000, revision = Revision(1, "device-aaaaaaaa")), "ab".repeat(32), trystero = TrysteroConfig())
        val parsed = Invites.parse(Invites.webLink(album))
        assertEquals(4, parsed.version); assertEquals(album.trystero, parsed.trystero); assertEquals(album.secret, parsed.secret)
        assertNull(parsed.webrtc); assertNull(parsed.relay)
    }
    @Test fun `offline discovery rejects public endpoints ICE services and conflicting invitation modes`() {
        val local = TrysteroConfig("ws-relay", listOf("ws://192.168.1.10:48488/relay"), emptyList(), localOnly = true)
        local.validate()
        assertFails { local.copy(relayUrls = listOf("ws://8.8.8.8/relay")).validate() }
        assertFails { local.copy(iceServers = TrysteroConfig().iceServers).validate() }
        assertFails { local.copy(strategy = "nostr").validate() }
        assertFails { TrysteroConfig(relayUrls = listOf("wss://name:secret@relay.example.com")).validate() }
        assertFails { TrysteroConfig(forceRelay = true).validate() }
        val album = Album(AlbumState("album-trystero-01", "Shared", createdAt = 1700000000000, revision = Revision(1, "device-aaaaaaaa")), "ab".repeat(32), relay = RelayConfig("wss://relay.example.com/ws", "test-relay-access-token"), trystero = TrysteroConfig())
        assertFails { Invites.parse(Invites.create(album)) }
    }
}
