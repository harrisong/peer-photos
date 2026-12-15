#!/usr/bin/env python3
"""Build the GitHub update index from the actual packaged APK metadata."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

folder = Path(sys.argv[1])
aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0/aapt"
artifacts = []
for name, expected in [("PeerPhotos.apk", "app.peerphotos"), ("PeerPhotos-Sync-Test.apk", "app.peerphotos.synctest")]:
    apk = folder / name
    badging = subprocess.check_output([aapt, "dump", "badging", apk], text=True)
    package = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
    assert package and package[1] == expected, f"Unexpected package in {name}"
    manifest = subprocess.check_output([aapt, "dump", "xmltree", apk, "AndroidManifest.xml"], text=True)
    metadata = re.search(r'app\.peerphotos\.GITHUB_BUILD[^\n]*\n\s*A: android:value[^=]*=\(type 0x10\)(0x[0-9a-fA-F]+)', manifest)
    assert metadata, f"Missing integer build metadata in {name}"
    build = int(metadata[1], 16)
    assert build == int(os.environ["GITHUB_RUN_NUMBER"]), f"Build mismatch in {name}"
    artifacts.append(dict(packageName=package[1], versionCode=int(package[2]), versionName=package[3],
                          buildNumber=build, fileName=name, sha256=hashlib.sha256(apk.read_bytes()).hexdigest(), size=apk.stat().st_size))
(folder / "updates.json").write_text(json.dumps(dict(format=1, artifacts=artifacts), indent=2) + "\n")
