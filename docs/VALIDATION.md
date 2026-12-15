# Validation record

## Current 0.9.0 identity

- Android/iOS application ID: `app.peerphotos`.
- Android companion ID: `app.peerphotos.synctest`.
- Native invitation scheme: `peerphotos://`.
- Local discovery: `_peerphotos._tcp`.
- Cryptographic domain: `peerphotos-v1`.
- Browser database: `peerphotos-browser-v1`.

All three clients use the current protocol; compatibility aliases have been
removed at the project owner's request. Verification results are recorded
against this version as the build and browser suites are run.

## 0.9.0 pre-publication verification

- 27 Kotlin core tests, 19 portable Swift tests and 23 browser unit tests passed.
  People coverage includes conservative/ambiguous matching, distinct faces in
  one photo, naming during inference, split/merge corrections, stale generations
  and deleted-photo protection. Merging pending groups protects both sides.
- Network and browser production builds passed. Android debug APK,
  instrumentation compilation and debug lint passed; final native source/test
  changes also passed Kotlin compilation.
- All 23 browser E2E scenarios passed across the full run and targeted reruns.
  Four initial transfer checks lacked the local coturn executable on PATH;
  they passed with the installed coturn binary/libraries. One rerun lost its
  shared preview server when the other test run exited and passed with its own
  server. Direct ICE, real TURN, automatic sync and propagated deletion passed.
- Real descriptors group the rotated/same-person fixtures together and keep a
  second public-domain subject separate. Browser names persist after reload;
  split/merge and name search work through the UI. Matching completes with the
  network offline and makes no third-party/analytics requests.
- People grids and photo naming controls fit 320, 390, 768 and 1400-pixel layouts.
- The live map fix was verified with intercepted tile responses: all tile
  requests carried `Referer: https://harrisong.github.io/`, including when the
  app URL had private query/fragment values. No live OSM tile requests were
  needed for this browser check. Map deployment CI `49502748212` and native CI
  `49502748210` passed.
- Feature-branch web CI
  [49505892623](https://github.com/harrisong/peer-photos/actions/runs/49505892623)
  passed the full suite and the GitHub Pages-base build for `53bea9c`, including
  the distinct-person inference check.
- Initial native CI `49505486322` passed Android build/lint and instrumentation,
  including bundled face-descriptor inference, rotated-image grouping, naming
  persistence and manual separation. Xcode required a long Swift collection
  expression to be split into typed steps; the corrected code also passed all
  19 portable Swift tests.
- Native CI `49505871622` also passed Android build/lint and instrumentation
  with the distinct-person fixture. Its iOS failure was the same expression
  already corrected in `41f7ef9`.
- Corrected native CI
  [49507629291](https://github.com/harrisong/peer-photos/actions/runs/49507629291)
  passed all jobs for `41f7ef9e3bac7fd7e5250bfc21dfe24921432ba9`: Android build/lint
  variants and instrumented tests, iOS build/XCTest, portable Swift and relay.
  Both native clients exercised the bundled recognition models against matching
  and distinct-person fixtures, saved names, reopening, and manual correction.

## 0.9.0 publication and logo

- Main-branch web CI
  [49510964315](https://github.com/harrisong/peer-photos/actions/runs/49510964315)
  passed and deployed `a206558c191d36b93dc343ca9e4a95dea0a277d9`, including the
  original gallery logo and People feature.
- The logo's Android vectors compiled successfully. Generated iOS/store/PWA
  PNG dimensions and opaque RGB output were checked. Color and monochrome marks
  fit Android's adaptive safe circle, and the PWA artwork fits its maskable safe
  circle. Web/invitation SVG copies match the editable Apache-2.0 master.
- A fresh Chromium profile on the live site verified the new logo, separate
  groups for distinct people, persisted naming and two photo search results.
  After going offline, a rotated original matched the named person. No page
  errors or external recognition requests occurred; intercepted map tiles
  carried the correct origin-only Referer. Mobile navigation rendered the new
  logo at 390 pixels wide.
- Android build 49 published both packages from the logo commit `a206558`.
  Downloaded version-code-9 APKs matched SHA256SUMS, updates.json, package names,
  build numbers and sizes. Both retained signer SHA-256
  `76fd722e5e7a7116e1bf70c32cbd54f1ca19f9e1b5c81ff2c15502bc7662a221`.
  Both bundled model hashes matched the documented originals; the regular APK's
  compiled launcher vector also contained the new gallery artwork.
  - Regular APK: 123,453,621 bytes; SHA-256
    `1445b60797563832dbc14cf24de5722e3429c8c76339473be5a6483a80947d3f`.
  - Sync Test APK: 122,697,625 bytes; SHA-256
    `ad4da109218cfe35f5e0c90e188e115f5680cda98321cfa4bc60a848beea8486`.
- Main native CI
  [49510964314](https://github.com/harrisong/peer-photos/actions/runs/49510964314)
  passed all jobs on attempt 2, including iOS build/XCTest, Android build/lint,
  instrumented recognition/transfers and publication. The first iOS job had
  been cancelled before any build steps started. Republished APK assets were
  downloaded and verified again after the successful rerun.
- Source tag `v0.9.0` points to `a206558c191d36b93dc343ca9e4a95dea0a277d9`,
  matching the deployed web app and Android build 49.

## 0.8.0 verification

- Android app compilation and instrumentation compilation passed. Kotlin has
  23 passing tests, including version-4 invitations and local-only relay guards.
- Browser production build and 19 unit tests passed. Six new integration checks
  passed for Nostr/custom Trystero discovery, original hashes, propagated shared
  deletion, rotated face/GPS images, valid zero coordinates, offline cached
  analysis and absence of third-party/analytics requests.
- The vision JavaScript dependency is pinned at 0.10.32. Evaluation of 1.4.0
  found automatic usage telemetry, so it was removed before publication.
- All 20 browser E2E scenarios passed across the full run and a corrected
  native-interop assertion rerun. The interop test now uses native completion
  and both committed hashes rather than a transient foreground status label.
  Real coturn checks verify selected relay candidates with Trystero/Nostr.
- Face overlays and GPS maps fit 320, 390, 768 and 1400-pixel layouts.
- Native CI [49494548174](https://github.com/harrisong/peer-photos/actions/runs/49494548174)
  passed all build/lint jobs and native integration tests, including the bundled
  Trystero runtimes exchanging originals through native PeerSession, native face
  detection/GPS extraction and rotated/zero-coordinate fixtures. Final main-branch
  publication checks are recorded after deployment.

## Published 0.8.0 verification

- Main-branch web CI [49496274185](https://github.com/harrisong/peer-photos/actions/runs/49496274185)
  passed and deployed `3bf8919cd13c5e2358d33c8b523c1bef08b19cca`.
- A fresh Chromium session on the live site verified HTTP 200, a detected face
  overlay, GPS map coordinates, a 390-pixel mobile layout, and a version-4
  invitation using default Nostr discovery. No page errors or vision analytics
  requests were observed.
- Main native run `49496274028` passed Android builds/instrumentation and
  published Android build 41. Its iOS run encountered an intermittent Trystero
  connection timeout after two successful branch runs. The WKWebView networking
  runtime is now attached transparently to the active app window to avoid
  off-window suspension; navigation errors and peer-connection failures are
  reported promptly. Native CI
  [49499419059](https://github.com/harrisong/peer-photos/actions/runs/49499419059)
  subsequently passed all Android/iOS jobs, including the Trystero transfer test.
- Android build 42 (`0c62f878bab82e91f812be74bde3069fcff59b78`) published both
  version-code-8 APKs. Downloaded artifacts matched SHA256SUMS and updates.json
  sizes/hashes/build numbers, and retained certificate SHA-256
  `76fd722e5e7a7116e1bf70c32cbd54f1ca19f9e1b5c81ff2c15502bc7662a221`.
- Web CI [49499419002](https://github.com/harrisong/peer-photos/actions/runs/49499419002)
  passed and deployed the same lifecycle-fix commit. Source tag `v0.8.0` points
  to `0c62f878bab82e91f812be74bde3069fcff59b78`, matching Android build 42.

## 0.7.0 verification

- Browser: 19 unit tests and TypeScript/production build passed. New storage
  tests exercise stale cross-tab state, higher-revision offline re-additions,
  receipts blocked during thumbnail work, private hash claims, multi-album
  retention, independent reimport and transaction rollback after deletion failure.
  Migration also verifies old-tab blocking, preserved originals/preferences and
  rejection of older database writers.
- A real Chromium migration check blocked a version-1 connection in an older
  open tab, recovered after closing it and reloading, and preserved original
  bytes while upgrading the database connection to version 2.
- All 13 browser E2E scenarios passed across the initial run and the corrected
  deletion-test rerun. The new three-browser scenario verifies a reconnected
  offline member learns a purge through an intermediary after the initiator
  disconnects, while a second album keeps its original until separately deleted.
  The initial new-test failure was an exact navigation selector overlooking
  the visible album-count suffix; action timeouts now expose such errors directly.
- Portable Swift: 16 tests passed, including legacy entry decoding and absorbing
  purge merges. Native Swift app/test sources also passed parser validation.
- Workflow actionlint and `git diff --check` passed.
- Kotlin: 21 tests passed. All Android build/lint variants and instrumentation
  compilation passed. The real APK metadata generated valid `updates.json` for
  both packages. Install permission is present in debug/Sync Test and absent
  from the source/F-Droid release variant.
- Native CI [49482269160](https://github.com/harrisong/peer-photos/actions/runs/49482269160)
  passed all Android build/lint variants, Android instrumentation, iOS build/XCTest
  and portable Swift checks. An earlier run failed downloading the emulator
  system image; subsequent native runs passed.
- Web CI [49482269000](https://github.com/harrisong/peer-photos/actions/runs/49482269000)
  passed the full suite and deployed commit `7d166ec4764318a69a45e50583057f6328db0679`.
  Live Chromium verified deletion, database version 2, removal of original bytes,
  and responsive confirmation controls at 320, 390, 768 and 1400 pixels without
  page errors.
- [Android build 37](https://github.com/harrisong/peer-photos/releases/tag/android-build-37)
  published version code 7 (`0.7.0` and `0.7.0-synctest`). Both downloaded APKs
  matched SHA256SUMS and their update-index sizes/hashes/build numbers, and passed
  APK signature verification with the existing certificate
  `76fd722e5e7a7116e1bf70c32cbd54f1ca19f9e1b5c81ff2c15502bc7662a221`.

## 0.6.0 verification

- Kotlin: 16 tests passed. Portable Swift: 15 tests passed. Browser unit tests:
  11 passed. Android debug build/lint and instrumentation compilation passed.
- Twelve browser E2E tests passed, including legacy-pause migration, automatic
  retries after cancellation, three-peer propagation, and original-folder saving.
- Offline testing starts the production Android local signaling server in a JVM.
  Two secure-origin browser clients with local-network permission exchange a PNG
  and MP4 while external requests are blocked and ICE-server lists are empty.
  Tests verify playback metadata, original download hashes, local-only socket
  URLs and album deletion retaining originals and the other member's album.
- Native CI [49243667178](https://github.com/harrisong/peer-photos/actions/runs/49243667178)
  passed all Android build/lint variants, four Android instrumentation tests,
  iOS simulator/XCTest, portable Swift and relay tests. Coverage includes local
  WebRTC on both native SDKs, MediaStore/video imports and retained originals
  after album deletion. Unset/pre-epoch capture dates fall back to import time.
  These offline tests need no live Metered account.

## Published 0.6.0 verification

- Source tag `v0.6.0` points to `966303eb9ad8e4c904372eeb87a2e6f06fab122b`.
- Web CI [49245244106](https://github.com/harrisong/peer-photos/actions/runs/49245244106)
  passed and deployed the site. A fresh Chromium session verified HTTP 200,
  absence of the automatic-sync checkbox on join/album screens, video selection,
  offline connection settings and Delete album, with no page errors.
- [Android build 32](https://github.com/harrisong/peer-photos/releases/tag/android-build-32)
  published both APKs after Android build/lint and integration checks. Downloaded
  APKs passed SHA-256 checksums and signature verification. They report version
  code 6 and `0.6.0` / `0.6.0-synctest`, with video-reading permission present.
- Both retain development certificate SHA-256
  `76fd722e5e7a7116e1bf70c32cbd54f1ca19f9e1b5c81ff2c15502bc7662a221`.

## 0.5.0 verification

- Android debug, Sync Test and release builds/lint passed locally.
- Browser TypeScript/production build and ten unit tests passed.
- Kotlin and Swift portable suites passed 15 and 14 tests respectively,
  including old-catalog migration defaults and stable HTTPS invitations.
- Eleven Chromium E2E tests passed, including automatic forced-TURN sync after
  joining, new-photo propagation, pause/resume, two-album rendezvous, saved
  connection inheritance, HTTPS/QR sharing, and automatic filesystem copies.
- Filesystem tests use the real browser filesystem API with an isolated
  sandbox directory returned by a mocked OS chooser. They verify original
  hashes, persisted directory handles, interrupted-write recovery, permission
  recovery, edit-preserving backfill and disconnect. The auto-sync test also
  verifies three-device convergence and that received originals reach the
  configured directory without an export button.
- Final native CI [49237218859](https://github.com/harrisong/peer-photos/actions/runs/49237218859)
  passed automatic encrypted Android/iOS sessions without manual sync calls,
  connection-profile inheritance, Android MediaStore discovery/import,
  persisted pause settings, all Android build/lint variants and Swift tests.
- The owner reported successful synchronization with the previous 0.4.0 build.

## Published 0.5.0 verification

- Source tag: `v0.5.0`, commit `3015dba01adfa8a7f7818b0817a4aec739ac6c2a`.
- Web CI [49237218831](https://github.com/harrisong/peer-photos/actions/runs/49237218831)
  passed and deployed https://harrisong.github.io/peer-photos/. A fresh Chromium
  session verified HTTP 200, folder-saving and saved-connection controls,
  automatic sync enabled by default, HTTPS invitations and QR rendering,
  with no page errors.
- [Android build 26](https://github.com/harrisong/peer-photos/releases/tag/android-build-26)
  published regular and Sync Test APKs. Downloaded artifacts passed checksums
  and signature checks. Packages report version code 5 and versions `0.5.0`
  and `0.5.0-synctest`, with Android selected-photo permissions present.
- Both APKs retain certificate SHA-256
  `76fd722e5e7a7116e1bf70c32cbd54f1ca19f9e1b5c81ff2c15502bc7662a221`.

## Completed locally for 0.4.0

- Kotlin protocol/configuration suite: **14 passed**.
- Swift portable protocol/configuration suite: **13 passed**; native Swift
  sources also passed parser validation.
- Browser unit suite: **10 passed**; Chromium E2E: **9 passed**.
- Browser E2E includes actual direct WebRTC and forced-coturn transfers,
  original hashes, path selection, and TURN field/invitation round trips.
- Android debug, Sync Test and unsigned release builds and lint passed.
- Web TypeScript and production build passed; workflow actionlint passed.
- Native CI [49216447186](https://github.com/harrisong/peer-photos/actions/runs/49216447186)
  passed Android builds/lint, encrypted bidirectional originals through the
  real Android WebRTC SDK on an API-35 emulator, iOS simulator build/XCTest,
  portable Swift tests, and relay tests. Local Android execution is
  unavailable because this user cannot access `/dev/kvm`.
- Native CI [49216705583](https://github.com/harrisong/peer-photos/actions/runs/49216705583)
  also passed the production Swift managed WSS/WebRTC runtime test: two iOS
  simulator peers exchanged multi-fragment data in both directions, verified
  byte equality, completed the drain handshake and selected a direct ICE path.
- No live Metered credentials were provided. Tests use its documented wire
  protocol via a local TLS fixture; account-specific automatic ICE delivery
  and public-network behavior need verification with the user's credentials.
- The updated F-Droid recipe has not been accepted or validated by F-Droid.

## Published 0.4.0 verification

- Web CI [49217181290](https://github.com/harrisong/peer-photos/actions/runs/49217181290)
  passed all nine browser E2E tests and deployed the updated app.
- https://harrisong.github.io/peer-photos/ returned HTTP 200. A fresh Chromium
  session created an album and opened the deployed managed-signaling/TURN
  fields with no page errors.
- [Android build 19](https://github.com/harrisong/peer-photos/releases/tag/android-build-19)
  published both APKs after all native CI jobs passed in
  [49217248752](https://github.com/harrisong/peer-photos/actions/runs/49217248752),
  including the final iOS lifecycle fixes. Downloaded files passed
  checksum and signature checks. Packages report version code 4, versions
  `0.4.0` / `0.4.0-synctest`, and the existing development signing certificate
  `76fd722e5e7a7116e1bf70c32cbd54f1ca19f9e1b5c81ff2c15502bc7662a221`.
  No camera or microphone permissions are requested.

## Completed locally for 0.3.0

- Kotlin protocol suite: **11 passed**.
- Swift protocol suite: **10 passed**; all iOS source files also passed parser validation.
- Browser protocol unit suite: **8 passed**.
- Chromium end-to-end suite: **5 passed**, including real Kotlin-to-browser
  original transfers, browser-to-browser retry/deduplication, persistence,
  offline viewing, and preservation of existing edits during folder export.
- Relay suite: **7 passed**, including browser/native authentication compatibility.
- Web TypeScript checks and production builds passed for `/` and `/peer-photos/`.
- Android debug, Sync Test and unsigned release builds/lint passed. A clean
  unconstrained parallel packaging attempt failed transiently; rerunning with
  two workers succeeded. Gradle now caps its workers at two.
- APK inspection confirmed `app.peerphotos`, version 0.3.0, code 3.
- Web and relay dependency audits reported zero vulnerabilities.
- Both GitHub workflow files passed actionlint; current-source scans found no
  removed branding/protocol identifiers.
- The pinned `v0.3.0` F-Droid recipe passed metadata lint, source scanning and
  `fdroid build --test --stop --scan-binary app.peerphotos:3` on the local host.
  A first run required priming the source checkout with `fdroid scanner` due
  to the local fdroidserver tool's SOURCE_DATE_EPOCH lookup.

## Published 0.3.0 verification

- Web CI [49211491066](https://github.com/harrisong/peer-photos/actions/runs/49211491066)
  passed its tests/build and deployed to https://harrisong.github.io/peer-photos/.
- The deployed site returned HTTP 200 and rendered the photo library in
  Chromium with no page errors.
- [Android build 8](https://github.com/harrisong/peer-photos/releases/tag/android-build-8)
  published both APKs. Downloads passed SHA-256 checksum and signature checks;
  package inspection confirmed `app.peerphotos`, version 0.3.0, code 3.
- Both development APKs use certificate SHA-256
  `76fd722e5e7a7116e1bf70c32cbd54f1ca19f9e1b5c81ff2c15502bc7662a221`.

## Reproducible checks

```sh
./gradlew :core:test :core:prepareBrowserInterop \
  :android:app:assembleDebug :android:app:lintDebug \
  :android:app:assembleSyncTest :android:app:lintSyncTest \
  :android:app:assembleRelease :android:app:lintRelease
swift test --jobs 4
npm --prefix relay ci
npm --prefix relay test
npm --prefix web ci
npm --prefix web test
npm --prefix web run build
cd web
npx playwright install chromium
npm run test:e2e
```

The browser suite uses Chromium, a local TLS relay and the production Kotlin
peer protocol/WSS adapter running in a JVM. It verifies original hashes in
both directions, persisted browser copies, reconnect deduplication, local
organization, offline viewing and preservation of existing files on export.
The filesystem chooser is mocked for the export collision test; the app's
export logic and original bytes run in the real browser.

Kotlin, Swift and browser crypto tests share independent Python-generated
HKDF/HMAC/AES-GCM fixtures. Native tests also cover frame bounds, failed saves,
album isolation, authentication and removal tombstones. Relay tests cover
both native header authentication and browser first-frame authentication.

## Prior preview evidence

- The developer reported app launch and album persistence on a Pixel 8 Pro
  running Android 17 in an earlier preview.
- GitHub run [49172568265](https://github.com/harrisong/peer-photos/actions/runs/49172568265)
  passed Android, relay, native iOS simulator/XCTest and portable Swift jobs.
- GitHub Android build 6 downloads were checksum-verified and used the same
  development signing certificate as the locally built APKs. CI now verifies
  certificate equality before publishing future development builds.
- The earlier source release also passed a local-host fdroidserver build with
  source and APK scanning.

These are historical results, not a substitute for the current-version checks.

## Physical-device and distribution acceptance

Use the current APKs for Pixel/iPhone smoke testing. Browser/native protocol
tests do not replace physical cross-platform networking and photo-picker tests.
Verify local discovery, phone-to-laptop synchronization through a publicly
reachable updated relay, large photos, interruptions, low storage and native
folder export in Chrome/Edge.

F-Droid catalog inclusion requires maintainer review; no request was filed by
this agent. The project owner selected browser submission. See `FDROID.md`.
No public relay is preconfigured, and static web deployment does not itself
deploy a relay or create server-side photo storage.
