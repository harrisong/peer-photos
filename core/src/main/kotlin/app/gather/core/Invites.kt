package app.gather.core

import kotlinx.serialization.encodeToString
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

object Invites {
    fun create(album: Album): String {
        val invitation = Invitation(album = album.state.copy(entries = emptyMap()), secret = album.secret, relay = album.relay)
        return "peerphotos://join?invite=" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.encodeToString(invitation).toByteArray(Charsets.UTF_8))
    }
    fun parse(text: String): Invitation {
        require(text.length <= 10000) { "Invitation is too long" }
        val uri = URI(text.trim())
        // HTTPS fragment links are supported for an optional static app-link page.
        require((uri.scheme in setOf("peerphotos", "gatherphotos") && uri.host == "join") || uri.scheme == "https") { "Not a PeerPhotos album link" }
        val params = (if (uri.scheme == "https") uri.rawFragment else uri.rawQuery).orEmpty()
        val value = params.split('&').firstOrNull { it.startsWith("invite=") }?.substringAfter('=') ?: error("Missing album invitation")
        val code = URLDecoder.decode(value, "UTF-8")
        require(code.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid invitation encoding" }
        val invite = json.decodeFromString<Invitation>(Base64.getUrlDecoder().decode(code).toString(Charsets.UTF_8))
        require(invite.version == 1) { "Update PeerPhotos to open this invitation" }
        invite.album.validate(); require(invite.album.entries.isEmpty()); requireHash(invite.secret)
        invite.relay?.validate()
        return invite
    }
}
