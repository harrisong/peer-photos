# People: automatic local face groups (0.9.0)

PeerPhotos groups faces in still photos while the app is open. Android and iOS
offer **Library → People**; web has **People** in the sidebar. Existing photos
are indexed too. Open a person to browse all their visible photos.

## Name and correct people

1. Open **People**, choose a group, and select **Name person**.
2. Enter a name. It applies to the group and becomes searchable in the photo
   library. **Rename person** changes it later.
3. To correct a match, open the photo and tap its face under **People in this
   photo**. Choose another group with **Move face**, or **This is someone else**
   to create a separate group. Name the new group as needed.
4. If one person appears in multiple groups, open a group and choose **Merge
   people**. Select the group whose name you want to keep.

Names, moves and merges take precedence over automatic matching, including
inference already in progress. Groups are matched conservatively, so different
angles, lighting, small faces and poor-quality pictures can need corrections.
Two faces in one photo are not automatically assigned to the same person.
Archived and trashed photos are hidden from the People grid. Removing the last
photo prunes an unnamed group; named people remain available for manual assignment.

If matching reports an error, **Retry face matching** resumes from the photo's
face list. Small faces may have a group available for naming without a usable
automatic descriptor. Videos are stored and shared as before; face indexing
currently analyzes still images.

## Local processing and storage

- Detection uses the existing native/Web detectors. Aligned face crops are
  described by the bundled FaceAPI 1.7.15 landmark/recognition models, with a
  128-dimensional descriptor. Only those two model assets are packaged.
- Native interfaces remain Kotlin/Jetpack Compose and SwiftUI. A private local
  runtime performs descriptor inference; photos never go to a recognition API.
- People names, face descriptors and group assignments stay in the device's
  catalog. They are not synchronized to album members or sent to a cloud service.
  Each member can use their own names and corrections.
- Native model assets ship with the app. Web caches the model and application
  assets on the first online visit; matching then works offline.
- Catalog format 4 upgrades existing local records in place. Originals, hashes,
  album invitations and encrypted transfer formats are preserved. Close older
  browser tabs if a database upgrade is blocked.
- Matching uses a distance threshold and ambiguity margin, with at most eight
  samples per person. There is no external identity lookup.

The web map also sends an origin-only Referer for OpenStreetMap tiles, keeps
browser caching and provider attribution, and preserves the camera while GPS
indexing adds markers. Use **Show all locations** to fit all markers explicitly.
