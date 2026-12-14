# F-Droid submission

PeerPhotos welcomes inclusion in the official F-Droid catalog. No review
request has been submitted by this agent, and the app is not listed yet.
The project owner selected browser submission.

## Current package

- Application ID: `app.peerphotos`.
- Release: 0.4.0, version code 4, source tag `v0.4.0`.
- License: Apache-2.0.
- Store descriptions and icon: `fastlane/metadata/android/en-US/`.
- Build recipe: `fdroid/metadata/app.peerphotos.yml`.
- Review-request text: [`fdroid/SUBMISSION.md`](../fdroid/SUBMISSION.md).

Only the regular Android release variant is proposed for the catalog.
The Sync Test companion is a development helper.

## Submit in your browser

1. Sign into GitLab and open [a request for packaging](https://gitlab.com/fdroid/rfp/-/issues/new).
2. Use the title **PeerPhotos — shared albums with encrypted peer sync**.
3. Paste `fdroid/SUBMISSION.md` into the description and submit it.
4. Respond to the maintainers' questions about eligibility and testing.

Alternatively, fork [fdroiddata](https://gitlab.com/fdroid/fdroiddata), copy
the recipe into `metadata/app.peerphotos.yml`, run its CI, and open a merge
request. The source commit in the recipe must match the 0.4.0 release.

## Build and verification

```sh
./gradlew :android:app:assembleRelease :android:app:lintRelease
```

Output: `android/app/build/outputs/apk/release/app-release-unsigned.apk`.
The variant is non-debuggable and needs no signing secret. CI retains this
unsigned artifact for build verification; F-Droid applies its own signing key.

In an fdroiddata checkout with the recipe installed:

```sh
fdroid lint app.peerphotos
fdroid rewritemeta app.peerphotos
fdroid scanner --exit-code app.peerphotos
fdroid build --test --stop --scan-binary app.peerphotos:4
```

Auto-updates track semantic version tags (`vX.Y.Z`), excluding development CI
tags. Bump `versionCode`, add its Fastlane changelog, and tag each source release.
See [VALIDATION.md](VALIDATION.md) for the current checks rather than treating
the presence of a recipe as proof of F-Droid acceptance.

## Eligibility and distribution

The recipe declares optional `NonFreeNet` use for Metered managed signaling.
LAN and the included self-hosted relay work without that service. Version
0.4.0 adds a BSD-licensed native WebRTC Maven dependency; its source-build
eligibility needs review. The recorded 0.3.0 F-Droid build does not validate
this newer dependency or constitute acceptance of the 0.4.0 recipe.

The repository was made public on 2026-12-13. F-Droid's
[inclusion policy](https://f-droid.org/en/docs/Inclusion_Policy/)
normally requires three months of public development unless an exception
applies, such as demonstrated users or an author maintaining other F-Droid
apps. An exception has not been established for this project. Maintainers
may defer inclusion while it matures.

Add real, non-private phone screenshots under
`fastlane/metadata/android/en-US/images/phoneScreenshots/` when available.
Physical-phone synchronization validation is still useful in addition to
the automated native/browser protocol tests.

F-Droid's signing identity is separate from the GitHub development builds.
Android does not support in-place updates across signing keys. Preserve your
local originals before switching distribution channels; a library-wide
migration tool is not implemented.
