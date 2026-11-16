"""Convert LDS's Topo250 terrain relief export (layer 50766) to what the
renderer reads: one single-band GeoTIFF per sheet, `<sheet>_reliefshade.tiff`.

    python3 -I tools/topo250-relief.py EXPORT_DIR OUT_DIR [CHATHAM_TIF]

The export is RGBA with a faint green cast (red equals blue); the red channel
is the shade, on the same scale as the Topo50 relief. Georeferencing comes
from each sheet's world file, which gives the centre of the first pixel.
"""
import math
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


def krueger(n):
    alpha = (n / 2 - 2 * n ** 2 / 3 + 5 * n ** 3 / 16 + 41 * n ** 4 / 180, 13 * n ** 2 / 48 - 3 * n ** 3 / 5 + 557 * n ** 4 / 1440,
             61 * n ** 3 / 240 - 103 * n ** 4 / 140, 49561 * n ** 4 / 161280)
    beta = (n / 2 - 2 * n ** 2 / 3 + 37 * n ** 3 / 96 - n ** 4 / 360, n ** 2 / 48 + n ** 3 / 15 - 437 * n ** 4 / 1440,
            17 * n ** 3 / 480 - 37 * n ** 4 / 840, 4397 * n ** 4 / 161280)
    delta = (2 * n - 2 * n ** 2 / 3 - 2 * n ** 3 + 116 * n ** 4 / 45, 7 * n ** 2 / 3 - 8 * n ** 3 / 5 - 227 * n ** 4 / 45,
             56 * n ** 3 / 15 - 136 * n ** 4 / 35, 4279 * n ** 4 / 630)
    return alpha, beta, delta


A_GRS80, F_GRS80 = 6378137.0, 1 / 298.257222101
N = F_GRS80 / (2 - F_GRS80)
BIG_A = A_GRS80 / (1 + N) * (1 + N ** 2 / 4 + N ** 4 / 64)
ALPHA, BETA, DELTA = krueger(N)
NZTM = (173.0, 0.9996, 1600000.0, 10000000.0)
CITM = (-176.5, 1.0, 3500000.0, 10000000.0)


def forward(lon, lat, tm):
    """Longitude and latitude (degrees, arrays) to a transverse Mercator."""
    lon0, k0, fe, fn = tm
    lam = np.radians((lon - lon0 + 180) % 360 - 180)
    phi = np.radians(lat)
    e = 2 * math.sqrt(N) / (1 + N)
    t = np.sinh(np.arctanh(np.sin(phi)) - e * np.arctanh(e * np.sin(phi)))
    xi1, eta1 = np.arctan2(t, np.cos(lam)), np.arctanh(np.sin(lam) / np.sqrt(1 + t * t))
    xi = xi1 + sum(a * np.sin(2 * j * xi1) * np.cosh(2 * j * eta1) for j, a in enumerate(ALPHA, 1))
    eta = eta1 + sum(a * np.cos(2 * j * xi1) * np.sinh(2 * j * eta1) for j, a in enumerate(ALPHA, 1))
    return fe + k0 * BIG_A * eta, fn + k0 * BIG_A * xi


def inverse(x, y, tm):
    """A transverse Mercator to longitude and latitude (degrees, arrays)."""
    lon0, k0, fe, fn = tm
    xi, eta = (y - fn) / (k0 * BIG_A), (x - fe) / (k0 * BIG_A)
    xi1 = xi - sum(b * np.sin(2 * j * xi) * np.cosh(2 * j * eta) for j, b in enumerate(BETA, 1))
    eta1 = eta - sum(b * np.cos(2 * j * xi) * np.sinh(2 * j * eta) for j, b in enumerate(BETA, 1))
    chi = np.arcsin(np.sin(xi1) / np.cosh(eta1))
    lat = chi + sum(d * np.sin(2 * j * chi) for j, d in enumerate(DELTA, 1))
    return np.degrees(np.arctan2(np.sinh(eta1), np.cos(xi1))) + lon0, np.degrees(lat)


if len(sys.argv) > 3:
    tif = pathlib.Path(sys.argv[3])
    a, _, _, e, cx, cy = (float(v) for v in tif.with_suffix('.tfw').read_text().split())
    src = np.asarray(Image.open(tif).convert('RGBA'))[..., 0].astype(np.float64)
    # The NZTM box the source covers, on the 50 m grid.
    h, w = src.shape
    ex, ey = np.meshgrid(cx + a * np.array([0, w - 1]), cy + e * np.array([0, h - 1]))
    bx, by = forward(*inverse(ex.ravel(), ey.ravel(), CITM), NZTM)
    x0, x1 = math.floor(bx.min() / a) * a, math.ceil(bx.max() / a) * a
    y0, y1 = math.floor(by.min() / a) * a, math.ceil(by.max() / a) * a
    xs, ys = np.meshgrid(x0 + a * (np.arange(int((x1 - x0) / a)) + 0.5), y1 - a * (np.arange(int((y1 - y0) / a)) + 0.5))
    sx, sy = forward(*inverse(xs, ys, NZTM), CITM)
    col, row = (sx - cx) / a, (cy - sy) / a
    c0, r0 = np.floor(col).astype(int), np.floor(row).astype(int)
    fc, fr = col - c0, row - r0
    ok = (c0 >= 0) & (r0 >= 0) & (c0 + 1 < w) & (r0 + 1 < h)
    c0, r0 = np.where(ok, c0, 0), np.where(ok, r0, 0)
    v = (src[r0, c0] * (1 - fc) * (1 - fr) + src[r0, c0 + 1] * fc * (1 - fr) + src[r0 + 1, c0] * (1 - fc) * fr + src[r0 + 1, c0 + 1] * fc * fr)
    shade = np.where(ok, np.rint(v), 255).astype(np.uint8)
    info = TiffImagePlugin.ImageFileDirectory_v2()
    info[33550] = (a, a, 0.0)
    info[33922] = (0.0, 0.0, 0.0, x0, y1, 0.0)
    info.tagtype[33550] = info.tagtype[33922] = 12
    dest = out / 'chatham_reliefshade.tiff'
    Image.fromarray(shade, 'L').save(dest.with_suffix('.part'), format='TIFF', compression='tiff_deflate', tiffinfo=info)
    dest.with_suffix('.part').replace(dest)
    print(dest.name, shade.shape, f'NZTM {x0:.0f},{y0:.0f} .. {x1:.0f},{y1:.0f}')
