# Android updates and shared deletion (0.7.0)

## Automatic Android updates

Install the 0.7.0 GitHub APK once over your existing app. Subsequent GitHub
development releases can be downloaded from inside PeerPhotos:

1. Updates are enabled by default. Foreground checks run at most once every six
   hours when internet access is validated. Android WorkManager also schedules
   a check every 12 hours on an unmetered connection; OS scheduling may delay it.
2. New APKs download automatically on unmetered Wi-Fi. **Library → App updates**
   also offers **Check now** and **Download**, including manual cellular downloads.
3. A ready-update banner links to Library. Tap **Install update**. On the first
   attempt, Android may ask to allow installs from PeerPhotos; enable that and
   return. Confirm the system installer. Ordinary apps cannot silently approve
   an installation. Cancelling leaves the download available for another attempt.

The regular and Sync Test apps only select their own package. Releases are
GitHub **prereleases** named `android-build-N`; selection compares the APK's
numeric version code, then its signed CI build number, rather than release dates
or alphabetic version strings. Each release includes an `updates.json` generated
from the actual APKs. Downloads use HTTPS, bounded sizes and SHA-256 checks;
before installation Android's archive reader must confirm the same package,
declared version/build, supported minimum OS and the installed app's signer set.
Verification is repeated when installation is requested.

Files are cached privately and exposed only through a temporary read-granted
FileProvider URI. Failed or partial downloads are discarded and can be retried.
Installed/outdated cached candidates are cleared. Updates retain the app's
existing catalog and originals. Keep the persistent CI signing key configured.

The source/F-Droid `release` variant has GitHub updates disabled and omits
`REQUEST_INSTALL_PACKAGES`; updates belong to that distributor. Sync Test and
GitHub debug APKs include the updater. GitHub checks do not run on an offline
LAN without validated internet, so offline peer sync still works independently.

## Delete for everyone

Open a photo or video **inside a shared album** and choose **Delete for everyone**
(iOS: the More menu). Web also offers it for selected album items. Confirm the
album-scoped permanent deletion.

- The item disappears from this album on each updated device as they sync.
  Offline members receive the deletion when they next connect to any member
  who has it; the device that initiated it need not remain online.
- The item cannot be re-added to the same album, even by a stale device with a
  newer membership revision. A fresh independent import may be kept privately
  or shared in another album, but does not clear the deletion marker.
- PeerPhotos deletes its unneeded original and thumbnail after committing the
  deletion. A copy still used by another local album is retained. Copies imported
  independently into the personal library, explicitly kept by removing ordinary
  membership, or kept when leaving an album are also retained on other devices.
  Choosing this action locally also removes your own otherwise-unneeded copy.
- Android Gallery/Apple Photos source files, downloads, exported files and the
  browser's optional filesystem destination are separate copies and are kept.
- All invitation holders have equal rights, including shared deletion. There
  are no album owner/moderator roles or individually revocable member identities.

Use **0.7.0 or newer on every member device**. Updated clients reject completed
sync with older clients once an album has a shared-deletion marker. Older apps
cannot guarantee original-file cleanup and can still exchange stale state among
themselves; updating them enables deletion propagation. A peer that never
reconnects, leaves the album, or keeps an independent copy cannot be remotely
erased. “Up to date” reflects a sync with one peer, not confirmation from everyone.

**Remove from album** remains reversible shared membership removal and keeps
originals. **Trash / Delete permanently** is local-only. **Delete album** leaves
the shared album on this device and keeps its originals.

## Storage and protocol details

Catalog format 2 migrates old libraries in place. Migration associates existing
album entries with their app-owned originals; files outside active albums are
treated as independently retained. Downgrading the app is not supported.
Browser database connection version 2 also prevents older tabs from writing over
permanent markers. If prompted, close other PeerPhotos tabs and choose **Try again**;
your existing originals stay in the same database and are migrated in place.
The native file-deletion journal survives interruption between catalog and
filesystem commits; browser metadata, originals and thumbnails change in one
strict IndexedDB transaction. Receipts racing with a deletion are checked again
at commit and are not acknowledged after a deletion wins. Tombstones are kept
within the album's existing 2,000-entry limit. See [PROTOCOL.md](PROTOCOL.md).
