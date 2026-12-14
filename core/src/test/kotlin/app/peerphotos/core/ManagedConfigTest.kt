package app.peerphotos.core

import kotlin.test.*
import kotlinx.serialization.encodeToString

class ManagedConfigTest {
    @Test fun `old catalogs enable auto sync and invitations never change local defaults`() {
        val old = """{"version":1,"device":{"id":"device-aaaaaaaa","name":"Old phone"},"albums":{"album-aaaaaaaa":{"state":{"id":"album-aaaaaaaa","title":"Old album","description":"","createdAt":1700000000000,"revision":{"counter":1,"actor":"device-aaaaaaaa"},"entries":{}},"secret":"${"00".repeat(31)}01","peers":{}}},"photos":{}}"""
        val catalog = json.decodeFromString<Catalog>(old)
        assertTrue(catalog.albums.getValue("album-aaaaaaaa").autoSync)
        assertNull(catalog.internet)
        val album = catalog.albums.getValue("album-aaaaaaaa").copy(autoSync = false)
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
}
