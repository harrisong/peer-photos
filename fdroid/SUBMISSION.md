# PeerPhotos — request for packaging

## Application

- Name: PeerPhotos
- Application ID: `app.gather.photos`
- Source: https://github.com/harrisong/peer-photos
- License: Apache-2.0 — https://github.com/harrisong/peer-photos/blob/main/LICENSE
- Source release: https://github.com/harrisong/peer-photos/tree/v0.2.0
- Release commit: `d4108c1f91316ec6ab6520629222c0ad67ff8a79`
- Version: 0.2.0 (version code 2)
- Categories: Gallery, File Transfer
- Issues: https://github.com/harrisong/peer-photos/issues
- Store descriptions/icon: https://github.com/harrisong/peer-photos/tree/main/fastlane/metadata/android/en-US
- Build recipe: https://github.com/harrisong/peer-photos/blob/main/fdroid/metadata/app.gather.photos.yml

## Description

PeerPhotos is a native Kotlin/Jetpack Compose photo library with shared album
invitations and encrypted peer synchronization. It imports still photos,
organizes a local timeline, albums, favorites, archive and trash, and supports
local text search. It transfers original files directly over a local network
or through an optional user-configured secure-WebSocket relay. The relay's
source and deployment files are included in the repository. Both members
must keep their apps open; no server-side photo storage is used.

The Android build uses AndroidX/Compose, Kotlin serialization/coroutines,
Coil and OkHttp from Google Maven/Maven Central. It contains no Firebase,
Google Play Services, advertisements or analytics integration. No API key
or service account is required to build or use the local features.

The upstream maintainer requests and consents to F-Droid packaging, as also
stated in the repository README. The original artwork is Apache-2.0 licensed.

## Build

Use OpenJDK 17, Android SDK 35 and Gradle 8.11.1. From the repository root:

```sh
./gradlew :android:app:assembleRelease :android:app:lintRelease
```

Output: `android/app/build/outputs/apk/release/app-release-unsigned.apk`.
The proposed recipe builds from `android/app` using the root Gradle settings.
F-Droid should sign its own release output. The GitHub development APKs are
debug signed; upstream-signature reproducible-build verification is not set up.

The pinned recipe was tested successfully on Linux using fdroidserver 2.4.6,
OpenJDK 21, Gradle 8.11.1 and Android SDK 35:

```sh
fdroid build --test --stop --scan-binary app.gather.photos:2
```

The tool checked out the pinned source, scanned it, built the unsigned release,
validated its version/package and scanned the resulting APK successfully.
This was a host build, not a run in F-Droid's isolated official build server.

## Project maturity and validation

The public repository was created on 2026-12-13. This is an initial release,
and the project does not yet have three months of public development.
Please assess the current inclusion-policy maturity requirement; if no
exception applies, this request can wait until the project qualifies.

The developer reports app launch and album persistence on a Pixel 8 Pro with
Android 17. Automated protocol, crypto and relay tests pass. End-to-end
synchronization between physical phones has not yet been confirmed. Native
screenshots have not been added to the store metadata yet. This submission
does not claim a broader user base, a security audit, or completed F-Droid
build-server verification.
