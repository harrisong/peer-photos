# Generated media fixture

`clip.mp4.base64` is a one-frame, blue 32×32 H.264 MP4 generated for tests:

```sh
ffmpeg -f lavfi -i color=c=blue:s=32x32:r=1 -frames:v 1 \
  -c:v libx264 -profile:v baseline -pix_fmt yuv420p \
  -bsf:v filter_units=remove_types=6 -an -movflags +faststart clip.mp4
base64 -w 0 clip.mp4
```

It contains no personal media. The base64 form is shared by browser, Android
and iOS tests, which verify byte-preserving import/export and playback metadata.
