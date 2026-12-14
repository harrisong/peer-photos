# F-Droid submission

PeerPhotos is being prepared for the **official F-Droid catalog**. It is not
listed there yet. F-Droid maintainers must review the source and metadata,
successfully build it, and accept the application before it appears in clients.

## Submission files

- `LICENSE`: Apache-2.0, selected by the project owner.
- `fastlane/metadata/android/en-US/`: app title, short/full descriptions,
  version-code changelog and original app icon.
- `fdroid/metadata/app.gather.photos.yml`: build/update recipe to copy into
  the `metadata/` directory of an `fdroiddata` fork.
- `fdroid/SUBMISSION.md`: review-request text for the browser submission.
- Source tag: `v0.2.0`; version 0.2.0, code 2, pinned to
  `d4108c1f91316ec6ab6520629222c0ad67ff8a79` in the proposed recipe.

Only the regular Android application is proposed. The companion Sync Test APK
is a development helper and is not part of the official-catalog request.

## Submit through GitLab in your browser

The project owner selected browser submission; this development environment
has no GitLab authentication, so no review request has been submitted for you.

1. Sign in to GitLab.
2. Open [F-Droid's request-for-packaging form](https://gitlab.com/fdroid/rfp/-/issues/new).
3. Use the title **PeerPhotos — shared albums with encrypted peer sync**.
4. Copy the contents of [`fdroid/SUBMISSION.md`](../fdroid/SUBMISSION.md) into
   the issue description, retaining its project-age and validation notes.
5. Submit the request and respond to maintainer questions.

[Open a pre-filled review request](https://gitlab.com/fdroid/rfp/-/issues/new?issue%5Btitle%5D=PeerPhotos+%E2%80%94+shared+albums+with+encrypted+peer+sync&issue%5Bdescription%5D=Please+package+PeerPhotos+%28app.gather.photos%29%2C+licensed+Apache-2.0.%0A%0ASource%3A+https%3A%2F%2Fgithub.com%2Fharrisong%2Fpeer-photos%0ARelease%3A+https%3A%2F%2Fgithub.com%2Fharrisong%2Fpeer-photos%2Ftree%2Fv0.2.0%0ABuild+recipe+and+full+submission+details%3A+https%3A%2F%2Fgithub.com%2Fharrisong%2Fpeer-photos%2Fblob%2Fmain%2Ffdroid%2FSUBMISSION.md%0A%0AThe+maintainer+consents+to+inclusion.+The+pinned+release+successfully+builds+locally+with+fdroidserver+2.4.6%2C+including+source+and+APK+scanning.%0A%0AThis+public+repository+was+created+on+2026-12-13.+The+three-month+public-development+requirement+or+an+applicable+exception+still+needs+review.+Physical-phone+synchronization+validation+and+store+screenshots+remain+outstanding%3B+the+linked+submission+records+the+current+status.%0A). If GitLab does not retain the pre-filled text after signing in, use the copy/paste steps above.

For a direct build-metadata merge request, fork
[fdroiddata](https://gitlab.com/fdroid/fdroiddata), add the supplied recipe as
`metadata/app.gather.photos.yml`, run its CI, and open a merge request back to
`fdroid/fdroiddata`. Maintainers recommend this route when the recipe has been
verified in their build environment.

## Current inclusion-policy timing

The public repository was created on **2026-12-13**. The current
[F-Droid inclusion policy](https://f-droid.org/en/docs/Inclusion_Policy/)
normally asks for at least **three months of public development**, with
exceptions including demonstrated users, an author maintaining other F-Droid
apps, or an event-specific app. No exception or larger user base has been
established for this project. Maintainers may defer inclusion while it matures.

Local build success and an APK on GitHub Releases do not establish official
F-Droid acceptance. The request text explicitly discloses the current testing
status. Add real, non-private phone screenshots under
`fastlane/metadata/android/en-US/images/phoneScreenshots/` when available;
screenshots are not fabricated from untested UI.

## Source build and signing

```sh
./gradlew :android:app:assembleRelease :android:app:lintRelease
```

The release variant is non-debuggable and unsigned, with no signing secret
required. The output is `android/app/build/outputs/apk/release/app-release-unsigned.apk`.
CI retains this as a build-verification artifact; it is not an installable APK
until signed. The F-Droid build recipe uses `subdir: android/app` and Gradle's
regular release task, with the root settings selecting the shared Kotlin core.

F-Droid normally signs the release with its own key. This differs from the
development key used by the GitHub APKs. Android does not allow an in-place
update across signing keys. Export important originals and plan a migration
before switching an existing personal library; a library-wide migration tool
is not yet implemented. F-Droid inclusion does not justify uninstalling your
current app before preserving its local files.

## Maintainer verification

Local checks completed with `fdroidserver` 2.4.6:

- Regular Android release build and release lint passed.
- APK metadata reports version 0.2.0, code 2, and no debuggable flag.
- F-Droid metadata lint passed using the official category definitions.
- The pinned recipe completed `fdroid build --test --stop --scan-binary
  app.gather.photos:2` successfully, including its source checkout/scan,
  Gradle release build, package/version validation and APK scan. This used
  the local Linux host with OpenJDK 21, not the official isolated build VM.
- F-Droid's APK scanner reported no known non-free classes or extra signing
  blocks in the unsigned release output.
- Fastlane text-length limits and the 512-pixel store icon were checked.

This is not a full isolated F-Droid build-server run or an acceptance decision.

With the recipe in an `fdroiddata` checkout and `fdroidserver` installed:

```sh
fdroid readmeta
fdroid lint app.gather.photos
fdroid rewritemeta app.gather.photos
fdroid build app.gather.photos
```

The recipe's initial build is pinned to the full commit hash behind
`v0.2.0`. Auto-updates track only semantic version tags (`vX.Y.Z`), excluding
the continuously published `android-build-N` development tags. Future releases
must increase the version code, add the corresponding Fastlane changelog and
tag the release source.

Official process: [Submitting to F-Droid](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/).
