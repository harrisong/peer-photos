"""Generate the local, original PeerPhotos app icon. Requires Pillow."""
from pathlib import Path
from PIL import Image, ImageDraw

image = Image.new("RGB", (1024, 1024), "#f7f7fc")
draw = ImageDraw.Draw(image)
for box, color in [
    ((240, 240, 492, 492), "#5364de"),
    ((532, 240, 784, 492), "#f3b664"),
    ((240, 532, 492, 784), "#66b69c"),
    ((532, 532, 784, 784), "#d78096"),
]:
    draw.rounded_rectangle(box, radius=64, fill=color)

destination = Path(__file__).resolve().parents[1] / "ios/PeerPhotos/Assets.xcassets/AppIcon.appiconset/AppIcon.png"
image.save(destination, optimize=True)
print(destination)
store_icon = Path(__file__).resolve().parents[1] / "fastlane/metadata/android/en-US/images/icon.png"
store_icon.parent.mkdir(parents=True, exist_ok=True)
image.resize((512, 512), Image.Resampling.LANCZOS).save(store_icon, optimize=True)
print(store_icon)
web_icons = Path(__file__).resolve().parents[1] / "web/public"
web_icons.mkdir(parents=True, exist_ok=True)
for size in (192, 512):
    target = web_icons / f"icon-{size}.png"
    image.resize((size, size), Image.Resampling.LANCZOS).save(target, optimize=True)
    print(target)
