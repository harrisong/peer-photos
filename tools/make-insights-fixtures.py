#!/usr/bin/env python3
"""Create EXIF test originals from scikit-image's public-domain NASA sample.

Usage: python3 tools/make-insights-fixtures.py /path/to/astronaut.png
Source: https://github.com/scikit-image/scikit-image/blob/v0.22.0/skimage/data/astronaut.png
The EXIF location below is synthetic test data, not the subject's location.
"""
from PIL import Image
from PIL.TiffImagePlugin import IFDRational
from pathlib import Path
import sys

destination = Path(__file__).resolve().parents[1] / 'protocol/fixtures'
gps = {1: 'N', 2: (IFDRational(37), IFDRational(46), IFDRational(2964, 100)),
       3: 'W', 4: (IFDRational(122), IFDRational(25), IFDRational(984, 100)),
       5: 0, 6: IFDRational(15)}
for name, rotated in [('face-gps.jpg', False), ('face-gps-rotated.jpg', True)]:
    image = Image.open(sys.argv[1]).convert('RGB')
    if rotated:
        image = image.transpose(Image.Transpose.ROTATE_90)
    exif = Image.Exif()
    exif[34853] = gps
    exif[274] = 6 if rotated else 1
    exif[306] = '2026:12:14 12:00:00'
    image.save(destination / name, 'JPEG', quality=90, exif=exif)
exif = Image.Exif()
exif[34853] = {1: 'N', 2: (IFDRational(0),) * 3, 3: 'E', 4: (IFDRational(0),) * 3}
Image.new('RGB', (32, 32), '#6090b0').save(destination / 'zero-gps.jpg', 'JPEG', exif=exif)
