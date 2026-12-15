# PeerPhotos 0.8: create, add media, add people

## Internet setup once

New albums use **Trystero** discovery automatically. No account or API key is
needed for public Nostr discovery. See [Trystero, Faces and Places](TRYSTERO_AND_INSIGHTS.md)
for custom relays, TURN, on-device facial detection and GPS maps.

Open **Library → Internet sharing** on Android/iOS, or **Storage → Internet
sharing** on web. If you already have a working album, choose **Use connection
from …**. Otherwise enter your Metered signaling key and TURN settings once.
See [the provider setup guide](MANAGED_WEBRTC.md) for the exact fields.

New albums inherit this saved connection. **Use this connection for new albums**
also saves a default when editing an individual album. Invitations carry the
album's connection; recipients do not enter keys. Joining an invitation does
not change the recipient's default for unrelated new albums. Existing albums
keep their own settings. Removing the default does not disconnect them.

## Add people

Open an album and tap **Add people**. Share the HTTPS invitation, copy it, or
show its QR code. The recipient's camera can scan the QR. The web invitation
offers **Join album** and **Open this invitation in the phone app**; verified
OS App Links/Universal Links are not required. Very large provider settings
may exceed QR capacity; the shareable link still works.

The People & devices section lists this device and devices seen during past
syncs, with their last-sync times. This is not an account directory or a live
online-status guarantee. Invitations remain album bearer capabilities.

## No two-device Sync buttons

Synchronization is always automatic while the apps are open; there is no
checkbox. Older saved pause preferences are ignored. Join the same album and
keep the apps visible. Each configured album listens for peers. A per-device gate admits one
transfer at a time; other albums retry with jitter. Completed checks repeat
after a short cooldown, and shared-content changes wake the next check.

**Sync now** retries an album immediately. **Cancel sync** ends the current
attempt; automatic retries remain enabled. Foreground lifecycle
exit closes connections. The browser elects one visible tab for automatic sync.
This version does not wake a closed app, provide an Android foreground service,
or promise continuous iOS/browser background execution.

One signaling connection per enabled managed album is used while listening.
Provider connection/message and TURN quotas still apply. A copied manual TURN
credential still needs replacement when it expires; an app-operated credential
provisioning service is not bundled with this release.

## Existing Android photos

In **Photos → On this phone**, allow photo access and browse Camera, Screenshots,
Downloads and other indexed photo folders. Android 14+ selected-photo access is
supported; **Manage selected-photo access** lets you change the accessible set.
The browser includes photos and videos, scans metadata and loads thumbnails lazily. It copies original
bytes only when you select photos and tap **Add photos**.

Inside an album, **Add photos → On this phone** imports directly into that
album. **Already in PeerPhotos** adds originals already imported/received.
**Android photo picker** remains available without broad library access and
can show supported cloud providers. You can also use another gallery's
**Share → PeerPhotos**, then choose the destination album.

Discovering a file does not add it to a shared album automatically. Select up
to 50 photos/videos at a time; the 50 MB per-original limit still applies.

## Offline Wi-Fi, videos and album deletion

Choose **Offline Wi-Fi** in a phone's connection settings to host local
signaling, then share its fresh invitation. This works without internet access
or external STUN/TURN servers. See [the offline guide](OFFLINE_WIFI.md).

Photo pickers also accept videos. Common MP4, MOV, WebM, M4V, 3GP and MKV MIME
types are accepted; decoding/playback depends on the platform's codecs. Videos
use native playback controls or the browser video player. Originals are copied
without app transcoding. Use 0.6.0 on all peers when sharing video inventories.

**Delete album** removes the album from this device and stops its synchronization.
Original photos/videos remain in the local library and configured filesystem
folder. Other members keep their album. This is not a global deletion request.

## Automatically save browser originals to a filesystem folder

For **Delete for everyone** and Android's automatic GitHub updates, see the
[update and deletion guide](UPDATES_AND_DELETION.md). Shared deletion is available
inside an album's photo/video viewer; the web app also supports selected items.

In **Storage → Save originals to a folder**, choose **Pictures or another
folder**. The system picker starts in Pictures where the browser/OS supports
that hint. You choose and authorize the actual destination. Browsers do not
allow silently resolving an arbitrary absolute path or writing to Pictures
without that permission.

PeerPhotos remembers the directory handle in this browser profile and copies
existing, imported and newly received non-trashed originals into it. Photos
also remain available in IndexedDB for normal offline viewing. If permission
expires, use **Allow folder access**; a banner reports paused folder saving.

- Chrome/Edge support this feature. Other browsers retain original downloads.
- The UI shows the folder name; browsers do not expose its full OS path.
- Files use sanitized names plus a content-hash suffix. Identical copies are
  skipped; edited/unrelated files are preserved by choosing a new filename.
- **Save all originals now** rechecks/backfills the destination, including
  externally removed/edited copies. Normal automatic operation copies newly
  saved originals rather than continuously scanning external changes.
- **Change folder** backfills the new destination. **Stop saving to folder**
  forgets the setting and leaves existing files alone.
- This is one-way original-file saving: external edits/deletions are not
  imported back into albums, and deleting/trashing photos in PeerPhotos does
  not delete copies in your folder.
- Transfer ACKs follow durable browser-vault saves. A full/revoked folder can
  pause filesystem saving without losing successfully received originals.
