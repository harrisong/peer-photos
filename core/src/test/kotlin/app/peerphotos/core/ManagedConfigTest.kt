package app.peerphotos.core

import kotlin.test.*
import kotlinx.serialization.encodeToString

class ManagedConfigTest {
    @Test fun `offline invitations require private signaling and local host ICE`() {
        val config = ManagedConfig("", signalingUrl = "ws://192.168.1.20:48488/v1", localOnly = true)
        config.validate(); assertTrue(config.resolvedIce(kotlinx.serialization.json.buildJsonObject {}).isEmpty())
        assertEquals(3, Invites.parse(Invites.webLink(album.copy(webrtc = config))).version)
        assertFails { config.copy(signalingUrl = "ws://8.8.8.8:80/v1").validate() }
        assertFails { config.copy(publishableKey = "pk_live_not_for_offline").validate() }
        assertFails { config.copy(forceRelay = true).validate() }
        assertTrue(isLocalIce("candidate:1 1 udp 1 192.168.1.5 12345 typ host"))
        assertTrue(isLocalIce("candidate:1 1 udp 1 peer-test.local 12345 typ host"))
        assertFalse(isLocalIce("candidate:1 1 udp 1 8.8.8.8 12345 typ host"))
        assertFalse(isLocalIce("candidate:1 1 udp 1 192.168.1.5 12345 typ relay"))
    }
    @Test fun `old pause preferences are retired without changing album data`() {
        val old = """{"version":1,"device":{"id":"device-aaaaaaaa","name":"Old phone"},"albums":{"album-aaaaaaaa":{"state":{"id":"album-aaaaaaaa","title":"Old album","description":"","createdAt":1700000000000,"revision":{"counter":1,"actor":"device-aaaaaaaa"},"entries":{}},"secret":"${"00".repeat(31)}01","peers":{},"autoSync":false}},"photos":{}}"""
        val catalog = json.decodeFromString<Catalog>(old)
        assertFalse(json.encodeToString(catalog).contains("autoSync"))
        assertNull(catalog.internet)
        val album = catalog.albums.getValue("album-aaaaaaaa")
        val link = Invites.webLink(album)
        assertTrue(link.startsWith("https://")); assertEquals(album.secret, Invites.parse(link).secret)
        assertFalse(String(java.util.Base64.getUrlDecoder().decode(link.substringAfter("invite="))).contains("autoSync"))
    }
    private val secret = "00".repeat(31) + "01"
    private val album = Album(AlbumState("album-fixture-0001", "Managed", createdAt = 1700000000000, revision = Revision(1, "device-aaaaaaaa")), secret)
    @Test fun `normalizes provider ICE JSON and rejects unrelated credentials`() {
        val servers = parseIceServers("""[{"urls":"stun:host:3478"},{"urls":["turn:host:3478","turns:host:443?transport=tcp"],"username":"user","credential":"pass"}]""")
        assertEquals(2, servers.size); assertEquals("user", servers[1].username)
        assertFails { parseIceServers("""{"urls":"turn:host:3478"}""") }
        assertFails { parseIceServers("""{"urls":"wss://host/ws","username":"u","credential":"p"}""") }
        assertFails { ManagedConfig("sk_secret_not_for_apps", servers).validate() }
        val config = ManagedConfig("pk_live_peerphotos_test", servers)
        config.validate()
        val invitation = Invites.parse(Invites.create(album.copy(webrtc = config)))
        assertEquals(2, invitation.version); assertEquals(config, invitation.webrtc)
    }
    @Test fun `signal MAC binds routing session sequence and payload across languages`() {
        val channel = SignalCodec.channel(album, "peerphotos-")
        assertEquals("peerphotos-b35892b4adadec33879c668cc19595d7dc4f8f84fb2407e9229400e6c4825237", channel)
        val signal = SignalCodec.sign(SignalEnvelope(channel = channel, from = "peer-alpha", to = "*", session = "session-aaaaaaaa", kind = "hello", sequence = 1, payload = """{"deviceId":"device-aaaaaaaa"}"""), secret)
        assertEquals("72564cda74b4ecb90102fc2f121481d4dfcbf83efd98ceea4e167753863ac101", signal.mac)
        assertTrue(SignalCodec.verify(signal, secret, channel, "peer-alpha", "peer-beta"))
        assertFalse(SignalCodec.verify(signal.copy(payload = "{}"), secret, channel, "peer-alpha", "peer-beta"))
        assertFalse(SignalCodec.verify(signal, secret, channel, "impostor", "peer-beta"))
    }
    @Test fun `fragmented byte streams preserve records and drain before remote close`() {
        val chunks = mutableListOf<ByteArray>(); val sender = PeerByteStream { chunks.add(it) }
        val original = ByteArray(180003) { (it % 251).toByte() }
        sender.output.writeInt(original.size); sender.output.write(original); sender.output.flush()
        assertTrue(chunks.all { it.size <= RTC_FRAGMENT_BYTES })
        val receiver = PeerByteStream {}
        chunks.forEach(receiver::receive); receiver.end()
        assertEquals(original.size, receiver.input.readInt()); val bytes = ByteArray(original.size); receiver.input.readFully(bytes); assertContentEquals(original, bytes)
        assertFails { receiver.input.readByte() }
    }
    @Test fun `full photo records fit in one Trystero write and older frames still reassemble`() {
        val writes = mutableListOf<ByteArray>()
        val sender = PeerByteStream(fragmentBytes = 65536) { writes.add(it) }
        val receiver = PeerByteStream {}
        for (payload in listOf(PHOTO_CHUNK_BYTES, 65536)) {
            val sealed = ByteArray(payload + 1 + 16) { (it % 251).toByte() }
            sender.output.writeInt(sealed.size); sender.output.write(sealed); sender.output.flush()
            assertEquals(if (payload == PHOTO_CHUNK_BYTES) 1 else 2, writes.size)
            writes.forEach(receiver::receive); writes.clear()
            assertEquals(sealed.size, receiver.input.readInt())
            val actual = ByteArray(sealed.size); receiver.input.readFully(actual); assertContentEquals(sealed, actual)
        }
    }
}
