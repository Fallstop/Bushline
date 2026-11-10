"""Paths, bounded HTTP, hashing and Web Mercator math shared by the national coverage pipeline."""
import contextlib
import fcntl
import hashlib
import importlib.util
import json
import math
import os
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
STATE = Path(os.environ.get('BUSHLINE_COVERAGE_DIR', Path.home() / '.local/share/bushline/coverage'))
LOCKS = REPO / 'tooling/coverage/lock'
# Where `assemble` writes: a trial publish points this at a copy. Pruned cells resolve only against LIVE_TILES,
# so objects that exist only in a trial store are never recorded or relied on.
TILES = Path(os.environ.get('BUSHLINE_DATA_DIR', Path.home() / '.local/share/bushline/tiles'))
LIVE_TILES = Path(os.environ.get('BUSHLINE_LIVE_STORE', Path.home() / '.local/share/bushline/tiles'))
SOURCES = Path(os.environ.get('BUSHLINE_SOURCES_DIR', Path.home() / '.local/share/bushline/sources'))
S3 = 'https://nz-imagery.s3.ap-southeast-2.amazonaws.com/'
BASEMAPS = 'https://raw.githubusercontent.com/linz/basemaps-config/{commit}/config/tileset/aerial.json'
USER_AGENT = 'bushline-coverage/1 (+https://github.com/fallstop; bulk COG access per registry.opendata.aws/nz-imagery)'

R = 6378137.0
SHIFT = math.pi * R
TILE_PX = 512
CELL_ZOOM = 12
MAX_ZOOM = 18


def native_imagery(name):
    """A tooling/native-imagery module by path, without putting that directory (whose render.py
    shadows ours) on sys.path, which forkserver children would inherit."""
    spec = importlib.util.spec_from_file_location(f'ni_{name}', REPO / f'tooling/native-imagery/{name}.py')
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


_ni = native_imagery('common')
# The user's graded schedule (2026-11-01); anything coarser than z12 uses the z12 quality.
QUALITY_BY_ZOOM = {z: _ni.QUALITY_BY_ZOOM.get(z, _ni.QUALITY_BY_ZOOM[12]) for z in range(0, MAX_ZOOM + 1)}
AVIF_OPTIONS = dict(_ni.OPTIONS)


def avif_options(z):
    return dict(AVIF_OPTIONS, quality=QUALITY_BY_ZOOM[z])


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as f:
        for b in iter(lambda: f.read(8 << 20), b''):
            h.update(b)
    return h.hexdigest()


def multihash_sha256(value):
    """STAC file:checksum is a hex multihash; LINZ uses sha2-256 (0x12, length 0x20)."""
    if not value.startswith('1220') or len(value) != 68:
        raise ValueError(f'Unsupported multihash {value[:8]}…')
    return value[4:]


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False).encode()


def cell_file(rec):
    """A built cell's archive: its build file, or once that is pruned, the store object publishing made from it.
    The object holds the same tiles (prune_cells.py checks), and assembling from it reproduces it byte for byte."""
    path = rec.get('path')
    if path and os.path.isfile(path) and os.path.getsize(path) == rec['bytes']:
        return Path(path)
    if rec.get('object'):
        obj = LIVE_TILES / 'objects' / f"{rec['object']}.pmtiles"
        if obj.is_file() and obj.stat().st_size == rec['objectBytes']:
            return obj
    return None


@contextlib.contextmanager
def publish_lock(wait=True):
    """Held by a publish for its whole run and by a prune, so a prune never deletes files an assemble is reading."""
    path = STATE / 'control/publish.lock'
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open('a') as f:
        try:
            fcntl.flock(f, fcntl.LOCK_EX | (0 if wait else fcntl.LOCK_NB))
        except BlockingIOError:
            raise SystemExit('a publish or prune is running') from None
        yield


def save_json(path, value, indent=1):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f'{path.name}.{os.getpid()}.{threading.get_ident()}.tmp')  # threads share STATE files
    with tmp.open('w') as f:
        f.write(json.dumps(value, indent=indent, ensure_ascii=False) + '\n')
        f.flush()
        os.fsync(f.fileno())
    tmp.replace(path)
    fsync_dir(path.parent)


def fsync_dir(path):
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def get(url, limit=64 << 20, headers=None, attempts=5):
    """GET with retries/backoff and a hard body bound; returns bytes."""
    for attempt in range(attempts):
        req = urllib.request.Request(url, headers={'User-Agent': USER_AGENT, **(headers or {})})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                body = r.read(limit + 1)
            if len(body) > limit:
                raise RuntimeError(f'{url}: body exceeds {limit} bytes')
            return body
        except urllib.error.HTTPError as e:
            if e.code not in (429, 500, 502, 503, 504) or attempt == attempts - 1:
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            if attempt == attempts - 1:
                raise
        time.sleep(min(60, 2 ** attempt * 2))


def cached(url, expect_sha256=None, limit=64 << 20):
    """Metadata fetch cached by URL under STATE/meta; verified against a pinned hash when known."""
    path = STATE / 'meta' / (sha256(url.encode()) + '.json')
    if path.exists():
        body = path.read_bytes()
        if expect_sha256 is None or sha256(body) == expect_sha256:
            return body
    body = get(url, limit)
    if expect_sha256 is not None and sha256(body) != expect_sha256:
        raise RuntimeError(f'{url}: SHA-256 {sha256(body)} does not match pinned {expect_sha256}')
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + f'.{os.getpid()}.tmp')
    tmp.write_bytes(body)
    tmp.replace(path)
    return body


def tile_bounds(z, x, y):
    """EPSG:3857 (left, bottom, right, top); y counts down from the north."""
    size = 2 * SHIFT / (1 << z)
    left, top = -SHIFT + x * size, SHIFT - y * size
    return left, top - size, left + size, top


def tile_lonlat_bounds(z, x, y):
    left, bottom, right, top = tile_bounds(z, x, y)
    w, s = merc_to_lonlat(left, bottom)
    e, n = merc_to_lonlat(right, top)
    return w, s, e, n


def merc_to_lonlat(mx, my):
    return math.degrees(mx / R), math.degrees(2 * math.atan(math.exp(my / R)) - math.pi / 2)


def lonlat_to_tile(lon, lat, z):
    mx = R * math.radians(lon)
    my = R * math.log(math.tan(math.pi / 4 + math.radians(lat) / 2))
    size = 2 * SHIFT / (1 << z)
    return int((mx + SHIFT) // size), int((SHIFT - my) // size)


def ground_m_per_px(z, lat):
    return 2 * SHIFT / (1 << z) / TILE_PX * math.cos(math.radians(lat))


def nominal_max_zoom(resolution_m):
    """Strict ladder: 0.25 m reaches z18, each halving of detail drops one zoom. Coarser stays coarse.

    z18 at NZ latitudes is 0.20-0.245 m, so 0.25 m sources are resampled up to 1.23x there — the
    user-accepted fixture precedent. A 0.3 m survey stops at z17 rather than being upsampled ~1.4x."""
    return min(MAX_ZOOM, MAX_ZOOM - math.ceil(math.log2(resolution_m / 0.25) - 1e-9))


def hilbert(x, y, order=CELL_ZOOM):
    """Hilbert curve index of a cell, so neighbouring cells (and their shared source COGs) run together."""
    n = 1 << order
    d, s = 0, n >> 1
    while s > 0:
        rx, ry = int(x & s > 0), int(y & s > 0)
        d += s * s * ((3 * rx) ^ ry)
        if ry == 0:
            if rx == 1:
                x, y = n - 1 - x, n - 1 - y
            x, y = y, x
        s >>= 1
    return d
