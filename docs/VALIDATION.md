# Validation record

## Executed in the Linux development environment

- PeerPhotos **0.2.0 (version code 2)** Android debug APK assembled with JDK 21, Gradle 8.11.1, AGP 8.9.1 and Android SDK 35. APK metadata confirms the PeerPhotos launcher label and the existing `app.gather.photos` application ID.
- Android `lintDebug`: no errors. Dependency-update notices may remain; versions are pinned together for this build.
- Android companion `syncTest` build and `lintSyncTest` passed. APK inspection confirms the label **PeerPhotos Sync Test**, the isolated `app.gather.photos.synctest` application ID, and distinct file-provider authorities. The regular debug APK also builds with its original application ID. Split-screen discovery/transfers on the Pixel have not yet been confirmed; see `SINGLE_PHONE_TESTING.md`.
- Kotlin JVM tests: **11 passed**. These include real loopback sockets, the production Android secure-WebSocket adapter transferring encrypted originals through a local trusted TLS fixture, relay invitation/room validation, selected-album enforcement, multi-chunk bidirectional transfer, reconnect deduplication, authentication, frame bounds, merge/tombstone behavior and failed-disk-write handling.
- Swift 6.1.2, Swift 5 language mode, portable package: **10 passed**. Tests compile the production models, cryptography, session, relay pairing and URLSession WebSocket adapter. Swift Crypto supplies the CryptoKit-compatible implementation on Linux. Tests include paired sessions over in-memory transports, relay pairing/settings, selected-album enforcement and independent cross-language crypto/room vectors. URLSession's real WebSocket transport on iOS is not exercised by these tests.
- Node relay tests: **5 passed**, covering authenticated upgrades, malformed frames, two-peer pairing, opaque forwarding in both directions, album/device isolation, room expiry/reuse and byte/connection limits. Relay dependency audit reports zero vulnerabilities.
- All iOS application and XCTest Swift files passed Swift parser validation. This is **not** an Apple SDK typecheck or an Xcode application build.
- iOS Info.plist, XcodeGen/CI/Compose YAML and icon paths validated; the invitation page's JavaScript passed syntax validation.
- F-Droid preparation: the regular unsigned release build and `lintRelease` passed. `fdroidserver` 2.4.6 metadata lint passed with official category definitions; its APK scanner reported no known non-free classes or extra signing blocks. Store text limits and the 512-pixel icon were validated. Official F-Droid build-server verification and review have not taken place.
- The pinned `v0.2.0` recipe also passed a complete local-host `fdroid build --test --stop --scan-binary app.gather.photos:2`, with source checkout/scan, release compilation and APK/package/version checks. Apache-2.0 licensing, store metadata and the tagged source were pushed to GitHub. The user selected browser submission; no GitLab review request has been filed by this agent.

Android artifact:

```text
android/app/build/outputs/apk/debug/app-debug.apk
android/app/build/outputs/apk/syncTest/app-syncTest.apk
```

## User-reported Android validation

- Device: **Google Pixel 8 Pro, Android 17** (user-reported).
- The initial **0.1.0** APK launches successfully, and the user confirms that an album persists after reopening the app. The user subsequently reports that the Android version is working; the exact installed version for that report was not specified.
- Photo import/original-file persistence, invitation handling and device-to-device sync still need individual confirmation.

## GitHub CI verification

Run [49172568265](https://github.com/harrisong/peer-photos/actions/runs/49172568265)
completed successfully: Android builds/lint/tests, relay tests, the native
iOS simulator build/XCTest target, portable Swift tests, and APK publication.
Published APKs were downloaded and their checksums and signatures inspected.
That inspection found the runner had used a different development signing
certificate despite restoring the secret. An explicit Gradle keystore path
and a pre-publication certificate check were added to correct this.

## Required platform validation before release

The full iOS application and XCTest target passed on GitHub's macOS simulator runner. The local Linux environment cannot run those Apple SDK components. Android launch has been reported by the user; cross-platform Bonjour discovery, native photo pickers and Android↔iOS networking still require physical-device validation and are not proven by the portable/simulator tests.

On a Mac, generate the Xcode project, build the PeerPhotos scheme, and run its XCTest target. Then use an Android phone and iPhone to validate:

1. Share Android-created and iOS-created album invitations in both directions; open and paste them, including when the app starts cold.
2. Add different JPEG/PNG/HEIC originals on each device; sync; compare exported SHA-256 hashes and membership counts.
3. Reconnect and verify no duplicate files; remove a membership while offline and confirm the tombstone wins over stale state.
4. Background either app mid-transfer; return to the foreground and reconnect; verify only committed originals count as copies.
5. Verify local favorites, captions, archive/trash, restore, export, pinch/swipe, dark mode, VoiceOver/TalkBack and large text.
6. Deny/re-enable iOS Local Network permission; test client-isolated Wi-Fi and low storage; confirm the app reports the problem rather than claiming a backup.
7. Inspect platform backup exclusions and production signing/build settings.
8. Install 0.2.0 over the existing Android build and confirm the previous album/originals persist and legacy invitations still open.
9. Deploy the relay with a valid public TLS certificate. Put phones on different Wi-Fi/mobile networks, share an invitation carrying relay settings, and tap Internet sync on both. Verify exported original hashes, wrong-token errors, waiting/cancel status and interrupted-transfer retry.

The repository is a tested protocol/core and an initial native application implementation. Physical-device acceptance and store-release preparation remain outstanding.

No public relay has been deployed, and the Docker/Caddy stack has not been run here. Node relay tests and the Kotlin local TLS fixture verify components; they are not a claim of a completed real-internet, physical-phone acceptance test. Follow `relay/README.md` to configure a reachable relay before using Internet sync.

`.github/workflows/native.yml` defines Node relay tests, both Android APK builds/lint/tests and a macOS Xcode simulator build/XCTest job. Successful default-branch Android builds publish both APKs and checksums as a GitHub prerelease; other branches and pull requests retain Actions artifacts.

The release workflow passed `actionlint`. Its publishing shell was exercised locally with a mocked GitHub CLI for first publication, rerun asset replacement and rejection of missing APKs. Actual GitHub publishing then succeeded in run 49172568265 as recorded above.
