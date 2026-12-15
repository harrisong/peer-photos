# Third-party components added in 0.8

- **Trystero 0.27.0** and its core/Nostr/WebSocket strategy packages: MIT,
  Copyright 2021 Dan Motzenbecker. https://github.com/dmotz/trystero
- **Noble secp256k1** (Trystero's Nostr signing dependency): MIT,
  Copyright 2019 Paul Miller. https://github.com/paulmillr/noble-secp256k1
- **Leaflet 1.9.4**: BSD-2-Clause, Volodymyr Agafonkin and CloudMade.
  https://github.com/Leaflet/Leaflet
- **MapLibre Native Android 12.3.1**: BSD-2-Clause, MapLibre contributors,
  MapTiler and Mapbox. https://github.com/maplibre/maplibre-native
- **MediaPipe Tasks Vision 0.10.32** and **BlazeFace short-range**: Apache-2.0,
  Google/MediaPipe Authors. https://github.com/google-ai-edge/mediapipe
  The model and WebAssembly runtime are bundled with the web app; the model
  source is pinned to
  `https://storage.googleapis.com/mediapipe-models/face_detector/blaze_face_short_range/float16/1/blaze_face_short_range.tflite`.
  Model SHA-256:
  `b4578f35940bf5a1a655214a1cce5cab13eba73c1297cd78e1a04c2380b0152f`.
  This JavaScript version is pinned to avoid newer SDK builds that enable
  usage telemetry. A browser integration check verifies that analysis makes
  no third-party requests, including after the metrics-flush interval.

Native networking assets include `third-party-licenses.txt`, generated from the
locked dependencies. The web build also includes that file with MediaPipe's
copyright/Apache license and Leaflet's license. Maps retain provider attribution:
OpenStreetMap on web, OpenFreeMap/MapLibre on Android, and Apple's MapKit on iOS.
Android's system face detector and iOS Vision are OS-provided APIs.

## Test images

`protocol/fixtures/face-gps.jpg` and `face-gps-rotated.jpg` derive from the NASA
public-domain astronaut sample distributed by scikit-image v0.22.0:
https://github.com/scikit-image/scikit-image/blob/v0.22.0/skimage/data/astronaut.png

`tools/make-insights-fixtures.py` adds **synthetic** GPS coordinates and creates
the orientation variant. The coordinates do not describe the subject's location.
`zero-gps.jpg` is an original solid-color fixture for testing valid `(0, 0)` GPS.
