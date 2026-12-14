# PeerPhotos — request for packaging

## Application

- Name: PeerPhotos
- Application ID: `app.peerphotos`
- Source: https://github.com/harrisong/peer-photos
- License: Apache-2.0 — https://github.com/harrisong/peer-photos/blob/main/LICENSE
- Source release: https://github.com/harrisong/peer-photos/tree/v0.6.0
- Version: 0.6.0 (version code 6)
- Categories: Gallery, File Transfer
- Issues: https://github.com/harrisong/peer-photos/issues
- Store descriptions/icon: https://github.com/harrisong/peer-photos/tree/main/fastlane/metadata/android/en-US
- Build recipe: https://github.com/harrisong/peer-photos/blob/main/fdroid/metadata/app.peerphotos.yml

## Description

PeerPhotos is a native Kotlin/Jetpack Compose photo library with shared album
invitations and encrypted peer synchronization. It imports photos and videos,
organizes a local timeline, albums, favorites, archive and trash, and supports
local text search. It transfers originals directly over a local network,
through managed WebRTC/TURN, or through a self-hosted secure-WebSocket relay. The relay and laptop web
client are open source in the same repository. No server-side photo storage,
advertising or analytics integration is used.

Android dependencies include AndroidX/Compose, Kotlin serialization/coroutines,
Coil, OkHttp and BSD-licensed io.github.webrtc-sdk:android from Google Maven/Maven Central. The Android build does not
require the web application's Node tooling or the iOS toolchain. No API key
or service account is required to build or use local features. The upstream
maintainer requests and consents to F-Droid packaging. Original artwork is
Apache-2.0 licensed.

Optional managed signaling uses Metered with user-supplied credentials and is
declared as NonFreeNet in the recipe. LAN and self-hosted relay features need
no Metered account. Please review the new native WebRTC dependency's source
build eligibility; the previous 0.3.0 F-Droid build did not include it.

## Build

Use OpenJDK 17+, Android SDK 35 and Gradle 8.11.1:

```sh
./gradlew :android:app:assembleRelease :android:app:lintRelease
```

Output: `android/app/build/outputs/apk/release/app-release-unsigned.apk`.
The recipe builds from `android/app` using the root settings. F-Droid should
sign its release output. The GitHub development APKs use a separate debug key;
upstream-signature reproducible-build verification is not configured.

Current build/test evidence is recorded in:
https://github.com/harrisong/peer-photos/blob/main/docs/VALIDATION.md

## Project maturity

The public repository was created on 2026-12-13 and does not yet have three
months of public development. Please assess the maturity requirement or an
applicable exception; this request can wait if the project is not eligible.

The developer reported launch and album persistence on a Pixel 8 Pro with
Android 17 in an earlier preview. Automated tests exercise native and browser
protocol interoperability, but physical-phone synchronization has not yet
been confirmed. Phone screenshots have not been added. This request does not
claim a broad user base, a security audit or prior F-Droid approval.
