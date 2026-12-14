# Test synchronization with one Android phone

The `syncTest` build installs as **PeerPhotos Sync Test**, alongside the normal **PeerPhotos** app. It has a different Android application ID, its own private library, and a separately generated peer identity. Its synchronization code is the same as the regular build.

This lets a Pixel 8 Pro run two peers in Android split-screen mode. It is a useful test of invitations, discovery, transfers, persistence and deduplication. It does not reproduce two physical networks or demonstrate internet NAT traversal.

## Install the companion APK

On GitHub, open **Releases → PeerPhotos Android build N → Assets → PeerPhotos-Sync-Test.apk**. Successful default-branch Android CI runs publish both the normal and companion APK there.

Build it on the development machine:

```sh
./gradlew :android:app:assembleSyncTest
```

The APK is:

```text
android/app/build/outputs/apk/syncTest/app-syncTest.apk
```

Install both current 0.6.0 APKs. The normal installation uses `app.peerphotos`; the companion uses `app.peerphotos.synctest`, so both can be installed together. Keep both panes visible; configured albums sync automatically with no checkbox. You can choose Offline Wi-Fi in one app and share its invitation into the other without Metered or TURN.

With USB debugging, installation is:

```sh
adb install -r android/app/build/outputs/apk/syncTest/app-syncTest.apk
```

## Prepare the two libraries

1. Connect the Pixel to Wi-Fi.
2. Open regular **PeerPhotos**. In **Library → Device name**, call it **Pixel Main**.
3. Create a small test album and import two or three photos into it.
4. Share the album invitation and copy its link.
5. Open **PeerPhotos Sync Test**. Rename its device to **Pixel Test**.
6. In the test app, open **Albums → Join album** and paste the invitation. Use the paste flow to choose the receiving app explicitly when Android has two link handlers installed.

The joined album should initially have no local originals in the test app. Both installations can access the system photo picker, but importing a photo into one does not copy it into the other app's private vault.

## Run both peers in split screen

1. Open the Pixel's recent-apps/Overview screen (swipe up and hold with gesture navigation).
2. Tap the **PeerPhotos** icon above its app preview, then choose **Split screen**. The exact label may vary with the Android version.
3. Select **PeerPhotos Sync Test** for the other pane.
4. Leave both apps visible. In each pane, open **Sync** and select the shared album.
5. Under **Nearby · direct Wi-Fi**, tap **Sync** beside the other peer on **one** side only.
6. Wait for **Up to date**. The test app should now show the transferred photos.

If the other peer is not listed, keep both panes visible, confirm Wi-Fi is connected, and reopen the Sync screens. Some Android/network combinations may not expose same-device DNS-SD services. Alternatively, configure [managed WebRTC with TURN](MANAGED_WEBRTC.md) in one app, share a fresh invitation into the other, and tap **Internet sync** in both panes. **Force TURN relay** exercises TURN even on the same phone. A configured self-hosted PeerPhotos relay is also supported.

## Confirm actual synchronization

- **Receive:** pictures imported only in Pixel Main appear in Pixel Test after sync.
- **Two-way contribution:** import a different picture into the joined album in Pixel Test, return to split screen, and sync. It should appear in Pixel Main.
- **Deduplication:** sync again without edits. There should be no new duplicates; the final session counts should show zero new originals sent/received.
- **Persistence:** reopen the test app and confirm the received photos remain viewable.
- **Copy status:** photo details should list the other device's name as a copy last seen.
- **Album removal:** remove a photo from the album in one app and sync. Membership should update on both; each app can still retain its own original in the main library.

Photo pickers or share sheets may temporarily cover both apps and stop an active session. Do imports and invitation setup first, then return to split screen before syncing.

## Automated checks without any phone

```sh
./gradlew :core:test
swift test --jobs 4
npm --prefix relay test
```

The Kotlin tests create two independent peers and transfer original bytes over real loopback sockets and a local TLS/WebSocket fixture. These check protocol behavior, while the two-app test exercises the Android UI, vault and lifecycle on the phone.
