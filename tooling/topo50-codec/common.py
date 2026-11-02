"""Sheets, modes, paths and codec calls for the Topo50 codec comparison."""
import io
import json
import os
import sys
import time
from pathlib import Path

import numpy as np
from PIL import Image

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'tooling/coverage'))
from base import AVIF_OPTIONS, TILE_PX, ground_m_per_px, sha256_file, tile_bounds  # noqa: E402,F401 (re-exported)

OUT = Path(os.environ.get('TOPO50_CODEC_DIR', Path.home() / '.local/share/bushline/topo50-codec'))
RAW, REFS, ENC, COMPARE = OUT / 'raw', OUT / 'refs', OUT / 'encoded', OUT / 'compare'
BASE_URL = 'https://static.topo.linz.govt.nz/maps/topo50/geotiff/'
SOURCE_RES_M = 25.4 / 300 * 50  # 300 dpi at 1:50,000 = 4.2333 m, matching the GeoTIFF transform
ZOOMS = (13, 12)

SHEETS = {
    'BQ31': dict(file='BQ31_GeoTifv2-04.tif', edition='v2-04', role='urban: Wellington, many small labels'),
    'BX15': dict(file='BX15_GeoTifv1-09.tif', edition='v1-09', role='alpine: Aoraki / Mount Cook, steep contours, ice'),
    'BH34': dict(file='BH34_GeoTifv1-06.tif', edition='v1-06', role='mixed hiking: Tongariro / Ruapehu'),
}

_AVIF = dict(AVIF_OPTIONS)
_AVIF.pop('advanced', None)  # a:lossless only affects alpha; these tiles are opaque RGB
MODES = {
    'png': dict(fmt='PNG', opts=dict(optimize=True), lossless=True, label='PNG lossless (reference)'),
    'avif-q75-420': dict(fmt='AVIF', opts=dict(_AVIF, quality=75, subsampling='4:2:0'), label='AVIF q75 4:2:0'),
    'avif-q75-444': dict(fmt='AVIF', opts=dict(_AVIF, quality=75, subsampling='4:4:4'), label='AVIF q75 4:4:4'),
    'avif-q85-444': dict(fmt='AVIF', opts=dict(_AVIF, quality=85, subsampling='4:4:4'), label='AVIF q85 4:4:4'),
    'avif-q90-444': dict(fmt='AVIF', opts=dict(_AVIF, quality=90, subsampling='4:4:4'), label='AVIF q90 4:4:4'),
    'webp-ll': dict(fmt='WEBP', opts=dict(lossless=True, quality=100, method=6, exact=True), lossless=True,
                    label='WebP lossless m6'),
}
EXT = {'PNG': 'png', 'AVIF': 'avif', 'WEBP': 'webp'}


def ref_path(z, sheet, x, y):
    return REFS / f'z{z}' / sheet / f'{x}_{y}.png'


def enc_path(mode, z, sheet, x, y):
    return ENC / mode / f'z{z}' / sheet / f"{x}_{y}.{EXT[MODES[mode]['fmt']]}"


def load_rgb(path):
    with Image.open(path) as im:
        assert im.mode == 'RGB' and im.size == (TILE_PX, TILE_PX), (path, im.mode, im.size)
        return np.asarray(im)


def encode(mode, rgb):
    m = MODES[mode]
    t = time.perf_counter()
    buf = io.BytesIO()
    Image.fromarray(rgb, 'RGB').save(buf, m['fmt'], **m['opts'])
    data = buf.getvalue()
    return data, time.perf_counter() - t


def decode(data):
    t = time.perf_counter()
    with Image.open(io.BytesIO(data)) as im:
        im.load()
        elapsed = time.perf_counter() - t
        size, mode = im.size, im.mode
        rgb = np.asarray(im.convert('RGB'))
    return rgb, elapsed, size, mode


def av1c_chroma(data):
    """(seq_profile, subsampling_x, subsampling_y, high_bitdepth) from the av1C box of an AVIF."""
    i = data.find(b'av1C')
    if i < 0:
        return None
    b1, b2 = data[i + 5], data[i + 6]
    return dict(profile=b1 >> 5, ssx=(b2 >> 3) & 1, ssy=(b2 >> 2) & 1, highBitdepth=(b2 >> 6) & 1)


def save_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + '.tmp')
    tmp.write_text(json.dumps(value, indent=1, ensure_ascii=False) + '\n')
    tmp.replace(path)


def load_json(path):
    return json.loads(Path(path).read_text())

