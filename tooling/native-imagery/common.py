"""Paths, pinned encoding and Web Mercator tile math for the native imagery pack."""
import hashlib
import json
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE_DIR = ROOT / 'data/abel-tasman-avif/sources'
SELECTION = ROOT / 'data/abel-tasman-avif/provenance/selection.json'
LICENSES = ROOT / 'data/abel-tasman-avif/provenance/licenses.json'
OUT = ROOT / 'data/native-imagery'
WORK = OUT / 'work'
OBJECTS = OUT / 'objects'
MANIFEST = OUT / 'manifest.json'

PACK_ID = 'nz-abel-anchorage-aerial'
REVISION = 'anchorage-aerial-2026.11.01.2'
# lon/lat (NZGD2000 numerically; GDAL's NZGD2000->WGS84 step is the null EPSG:1565 transform).
BBOX = (173.040, -40.968, 173.070, -40.945)
MIN_ZOOM, MAX_ZOOM = 12, 18
TILE_PX = 512  # @2x tiles: the style declares tileSize 256, so z18 is used at display zoom 16.5+.
SOURCE_RES_M = 0.25

# The user-selected encoding (docs/imagery-lab.md): AOM speed 8, 8-bit 4:2:0, lossless alpha.
OPTIONS = dict(speed=8, subsampling='4:2:0', max_threads=1, codec='aom', range='full',
               advanced={'a:lossless': '1'}, autotiling=False, tile_rows=0, tile_cols=0)
# Graded by zoom (user decision 2026-11-01): q35 smears zoomed-out tiles, where each pixel averages
# many source pixels; higher levels cost little because each has a quarter of the pixels.
QUALITY_BY_ZOOM = {18: 35, 17: 50, 16: 65, 15: 80, 14: 80, 13: 80, 12: 80}


def options(z):
    return dict(OPTIONS, quality=QUALITY_BY_ZOOM[z])
ATTRIBUTION = ('Aerial imagery: © Tasman District Council; Aerial Surveys; Toitū Te Whenua LINZ, CC BY 4.0. '
               'Tasman 0.25 m Rural Aerial Photos (2024–2025), captured 6 December 2024 – 27 March 2025.')

R = 6378137.0
SHIFT = math.pi * R


def sha(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as f:
        for b in iter(lambda: f.read(4 << 20), b''):
            h.update(b)
    return h.hexdigest()


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + '.tmp')
    tmp.write_text(json.dumps(value, indent=1, ensure_ascii=False) + '\n')
    tmp.replace(path)


def tile_bounds(z, x, y):
    """EPSG:3857 (left, bottom, right, top) of XYZ tile; y counts down from the north."""
    size = 2 * SHIFT / (1 << z)
    left, top = -SHIFT + x * size, SHIFT - y * size
    return left, top - size, left + size, top


def merc_to_lonlat(mx, my):
    return math.degrees(mx / R), math.degrees(2 * math.atan(math.exp(my / R)) - math.pi / 2)


def lonlat_to_merc(lon, lat):
    return R * math.radians(lon), R * math.log(math.tan(math.pi / 4 + math.radians(lat) / 2))


def lonlat_to_tile(lon, lat, z):
    mx, my = lonlat_to_merc(lon, lat)
    size = 2 * SHIFT / (1 << z)
    return int((mx + SHIFT) // size), int((SHIFT - my) // size)


def tiles_for(bbox, z):
    w, s, e, n = bbox
    x0, y0 = lonlat_to_tile(w, n, z)
    x1, y1 = lonlat_to_tile(e, s, z)
    return [(z, x, y) for x in range(x0, x1 + 1) for y in range(y0, y1 + 1)]


def ground_m_per_px(z, lat):
    """Nominal ground size of one 512 px tile pixel at latitude (Web Mercator scale is 1/cos)."""
    return 2 * SHIFT / (1 << z) / TILE_PX * math.cos(math.radians(lat))
