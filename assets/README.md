# PeerPhotos identity

The original PeerPhotos mark is a stack of photo cards with an indigo sky, white
landscape and mint sun. The editable artwork is included under the repository's
Apache-2.0 license. It contains no stock artwork, external fonts or linked assets.

- `peerphotos-icon.svg`: full-color master artwork.
- `peerphotos-monochrome.svg`: transparent, single-color mark for themed Android icons.

To regenerate the Android vectors, iOS/store PNGs, web/PWA icons and invitation icon:

```sh
python3 -m pip install -r tools/requirements-icons.txt
python3 tools/make-icon.py
```

PNG outputs are opaque squares so each platform can apply its own icon mask.
The 512-pixel PWA artwork fits its maskable safe circle. Android foreground
artwork is inset to the adaptive-icon safe area; its
monochrome version retains the landscape and sun as transparent cutouts.
