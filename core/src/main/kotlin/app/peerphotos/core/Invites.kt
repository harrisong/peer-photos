package app.peerphotos.core

import kotlinx.serialization.encodeToString
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

object Invites {
    fun webLink(album: Album) = "https://harrisonng.dev/peer-photos/join/#invite=" + create(album).substringAfter("invite=")
    fun create(album: Album): String {
        val invitation = Invitation(version = if (album.trystero != null) 4 else if (album.webrtc?.localOnly == true) 3 else if (album.webrtc != null) 2 else 1, album = album.state.copy(entries = emptyMap()), secret = album.secret, relay = album.relay, webrtc = album.webrtc, trystero = album.trystero)
        return "peerphotos://join?invite=" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.encodeToString(invitation).toByteArray(Charsets.UTF_8))
    }
    fun parse(text: String): Invitation {
        require(text.length <= 48000) { "Invitation is too long" }
        val uri = URI(text.trim())
        // HTTPS fragment links are supported for an optional static app-link page.
        require((uri.scheme == "peerphotos" && uri.host == "join") || uri.scheme == "https") { "Not a PeerPhotos album link" }
        val params = (if (uri.scheme == "https") uri.rawFragment else uri.rawQuery).orEmpty()
        val value = params.split('&').firstOrNull { it.startsWith("invite=") }?.substringAfter('=') ?: error("Missing album invitation")
        val code = URLDecoder.decode(value, "UTF-8")
        require(code.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid invitation encoding" }
        val invite = json.decodeFromString<Invitation>(Base64.getUrlDecoder().decode(code).toString(Charsets.UTF_8))
        require(invite.version in 1..4 && (invite.version in 2..3) == (invite.webrtc != null) && (invite.version == 3) == (invite.webrtc?.localOnly == true) && (invite.version == 4) == (invite.trystero != null)) { "Update PeerPhotos to open this invitation" }
        invite.album.validate(); require(invite.album.entries.isEmpty()); requireHash(invite.secret)
        invite.relay?.validate()
        invite.webrtc?.validate()
        invite.trystero?.validate()
        require(listOfNotNull(invite.webrtc, invite.relay, invite.trystero).size <= 1) { "Choose one internet connection method per album" }
        return invite
    }
}
