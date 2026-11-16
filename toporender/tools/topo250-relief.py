"""Convert LDS's Topo250 terrain relief export (layer 50766) to what the
renderer reads: one single-band GeoTIFF per sheet, `<sheet>_reliefshade.tiff`.

    python3 -I tools/topo250-relief.py EXPORT_DIR OUT_DIR

The export is RGBA with a faint green cast (red equals blue); the red channel
is the shade, on the same scale as the Topo50 relief. Georeferencing comes
from each sheet's world file, which gives the centre of the first pixel.
"""
import pathlib
import sys

import numpy as np
from PIL import Image, TiffImagePlugin

Image.MAX_IMAGE_PIXELS = None
src, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
for tif in sorted(src.glob('*_hs.tif')):
    a, _, _, e, x, y = (float(v) for v in tif.with_suffix('.tfw').read_text().split())
    assert a == -e and a > 0, f'{tif}: pixels are not square'
    shade = np.asarray(Image.open(tif))[..., 0]
    info = TiffImagePlugin.ImageFileDirectory_v2()
    info[33550] = (a, a, 0.0)  # ModelPixelScale
    info[33922] = (0.0, 0.0, 0.0, x - a / 2, y + a / 2, 0.0)  # ModelTiepoint: the first pixel's corner
    info.tagtype[33550] = info.tagtype[33922] = 12  # DOUBLE
    dest = out / f'{tif.stem.removesuffix("_hs")}_reliefshade.tiff'
    tmp = dest.with_suffix('.part')
    Image.fromarray(shade, 'L').save(tmp, format='TIFF', compression='tiff_deflate', tiffinfo=info)
    tmp.replace(dest)
    print(dest.name, shade.shape, int(shade.min()), int(shade.max()))
