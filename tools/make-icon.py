"""Generate all app icons from the original SVGs. Requires Pillow and CairoSVG."""
from io import BytesIO
from pathlib import Path
import xml.etree.ElementTree as ET
import cairosvg
from PIL import Image

root = Path(__file__).resolve().parents[1]
source = root / "assets/peerphotos-icon.svg"
svg = source.read_bytes()
tree = ET.fromstring(svg)
background = tree.find("{*}rect[@id='background']").get("fill")
rendered = Image.open(BytesIO(cairosvg.svg2png(bytestring=svg, output_width=2048, output_height=2048))).convert("RGBA")
# iOS and maskable PWA icons need a full-bleed, opaque square; the OS adds its mask.
image = Image.new("RGB", rendered.size, background)
image.paste(rendered, mask=rendered.getchannel("A"))

for relative, size in [
    ("ios/PeerPhotos/Assets.xcassets/AppIcon.appiconset/AppIcon.png", 1024),
    ("fastlane/metadata/android/en-US/images/icon.png", 512),
    ("web/public/icon-192.png", 192),
    ("web/public/icon-512.png", 512),
]:
    target = root / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    output = image
    if relative == "web/public/icon-512.png":
        # This asset is also maskable: preserve the mark inside the central 80% circle.
        output = Image.new("RGB", image.size, background)
        inset = image.resize((1920, 1920), Image.Resampling.LANCZOS)
        output.paste(inset, (64, 64))
    output.resize((size, size), Image.Resampling.LANCZOS).save(target, optimize=True)
    print(relative)

for relative in ["web/public/icon.svg", "invite/icon.svg"]:
    (root / relative).write_bytes(svg)

android = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", android)
def attr(name): return f"{{{android}}}{name}"

def android_vector(svg_tree, destination):
    vector = ET.Element("vector", {attr("width"): "108dp", attr("height"): "108dp", attr("viewportWidth"): "128", attr("viewportHeight"): "128"})
    # Keep the entire mark inside Android's adaptive-icon safe circle.
    group = ET.SubElement(vector, "group", {attr("pivotX"): "64", attr("pivotY"): "64", attr("scaleX"): "0.72", attr("scaleY"): "0.72"})
    for path in svg_tree.find("{*}g[@id='mark']"):
        values = {attr("pathData"): path.get("d"), attr("fillColor"): path.get("fill") if path.get("fill") != "none" else "#00000000"}
        for svg_name, android_name in [("stroke", "strokeColor"), ("stroke-width", "strokeWidth"), ("stroke-linecap", "strokeLineCap"), ("stroke-linejoin", "strokeLineJoin")]:
            if path.get(svg_name): values[attr(android_name)] = path.get(svg_name)
        if path.get("fill-rule") == "evenodd": values[attr("fillType")] = "evenOdd"
        ET.SubElement(group, "path", values)
    ET.indent(vector, space="    ")
    (root / destination).write_text(ET.tostring(vector, encoding="unicode") + "\n")

android_vector(tree, "android/app/src/main/res/drawable/ic_peerphotos_foreground.xml")
android_vector(ET.parse(root / "assets/peerphotos-monochrome.svg").getroot(), "android/app/src/main/res/drawable/ic_peerphotos_monochrome.xml")
(root / "android/app/src/main/res/values/colors.xml").write_text(f'<resources><color name="icon_background">{background}</color></resources>\n')
