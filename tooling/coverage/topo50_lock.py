"""Pin every current NZ Topo50 GeoTIFF sheet (outside the Chatham Islands) into a committed lock.

  topo50_lock.py NAME [--downloads N] [--first CODE,...]   writes tooling/coverage/lock/NAME.json

1. LINZ's Topo50 map chooser index (the JSON behind linz.govt.nz's map chooser; no key) lists every
   sheet with its footprint. Its SHA-256 is recorded.
2. Each sheet's current edition is the newest GeoTIFF on the bulk channel, found by HEAD probes from
   the newest candidate down. (The sheet pages name it too, but linz.govt.nz's firewall blocks a
   crawl of 445 pages.)
3. Each GeoTIFF is downloaded once into SOURCES/topo50 (not in the repo) for its SHA-256 and raster
   geometry. Re-runs reuse verified files.
"""
import argparse
import datetime as dt
import email.utils
import json
import re
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
import rasterio
from rasterio.warp import transform
import base as b
import stac
import topo50

INDEX = 'https://www.linz.govt.nz/api/charts/topo?_format=json&type=853'
SITE = 'https://www.linz.govt.nz'
BULK = 'https://static.topo.linz.govt.nz/maps/topo50/geotiff/'
MAJORS, MINORS = (3, 2, 1), 16  # edition vM-mm search window, newest first; widened past a hit at its top
# Chatham Islands sheets (CI01-CI06) lie across the antimeridian, which Bushline's NZ bounds and
# planning do not handle yet; they are left out and listed in the lock.
CHATHAM = re.compile(r'^CI\d{2}$')
PROBES = 8  # concurrent HEAD requests to the bulk channel
SRC = b.SOURCES / 'topo50'


def head(url, attempts=6):
    """(status, headers) of a HEAD request; 403/404 mean absent (the bucket denies listing)."""
    for attempt in range(attempts):
        req = urllib.request.Request(url, method='HEAD', headers={'User-Agent': b.USER_AGENT})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.status, r.headers
        except urllib.error.HTTPError as e:
            if e.code in (403, 404):
                return e.code, e.headers
            if e.code not in (429, 500, 502, 503, 504) or attempt == attempts - 1:
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
            if attempt == attempts - 1:
                raise
        time.sleep(min(60, 2 ** attempt * 2))


def footprint(entry):
    """NZTM ring (integer metres) of the index's lon/lat polygon; sheet corners are whole metres."""
    g = entry['geodata']
    polys = g['coordinates'] if g['type'] == 'MultiPolygon' else [g['coordinates']]
    if len(polys) != 1 or len(polys[0]) != 1:
        raise SystemExit(f"{entry['code']}: expected one ring, got {g['type']}")
    ring = polys[0][0]
    xs, ys = transform('EPSG:4326', 'EPSG:2193', [p[0] for p in ring], [p[1] for p in ring])
    out = [[round(x), round(y)] for x, y in zip(xs, ys)]
    if max(max(abs(x - r[0]), abs(y - r[1])) for x, y, r in zip(xs, ys, out)) > 1:
        raise SystemExit(f"{entry['code']}: footprint corners are not whole NZTM metres")
    if any(a[0] != c[0] and a[1] != c[1] for a, c in zip(out, out[1:])):
        raise SystemExit(f"{entry['code']}: footprint edges are not NZTM grid-aligned")
    return out


def name(code, major, minor):
    return f'{code}_GeoTifv{major}-{minor:02d}.tif'


def newest(code):
    """(major, minor, headers) of the newest edition on the bulk channel. Superseded editions are
    sometimes kept, so the search runs from the top of the window down and stops at the first hit."""
    for major in MAJORS:
        for minor in range(MINORS - 1, -1, -1):
            status, h = head(BULK + name(code, major, minor))
            if status == 200:
                break
        else:
            continue
        if major == MAJORS[0]:
            raise SystemExit(f'{code}: edition v{major}-{minor:02d} is at the top of the search; widen MAJORS')
        m, misses = minor, 0 if minor == MINORS - 1 else 4
        while misses < 4:  # a hit at the window's top: keep looking upwards
            m += 1
            st, hh = head(BULK + name(code, major, m))
            minor, h, misses = (m, hh, 0) if st == 200 else (minor, h, misses + 1)
        return major, minor, h
    raise SystemExit(f'{code}: no GeoTIFF edition v1-00..v{MAJORS[0]}-{MINORS - 1:02d} on the bulk channel')


def metadata(code):
    major, minor, h = newest(code)
    modified = email.utils.parsedate_to_datetime(h['Last-Modified']).astimezone(dt.timezone.utc)
    return {'edition': f'v{major}-{minor:02d}', 'major': major, 'minor': minor, 'file': name(code, major, minor),
            'url': BULK + name(code, major, minor), 'bytes': int(h['Content-Length']), 'etag': h['ETag'],
            'lastModified': modified.strftime('%Y-%m-%dT%H:%M:%SZ')}


def download(sheet):
    """Stream once into SRC (resuming a .part), pinned to the probed ETag; returns SHA-256."""
    dest, side = SRC / sheet['file'], SRC / (sheet['file'] + '.json')
    if dest.exists() and side.exists():
        meta = json.loads(side.read_text())
        st = dest.stat()
        if (meta['etag'], meta['bytes'], meta['mtimeNs']) == (sheet['etag'], st.st_size, st.st_mtime_ns):
            return meta['sha256']
    part = dest.with_name(dest.name + '.part')
    SRC.mkdir(parents=True, exist_ok=True)
    # A partial is resumed only for the ETag it was started with; appending another version's suffix
    # would hash and lock a hybrid file.
    owner = part.with_name(part.name + '.etag')
    if part.exists() and (not owner.exists() or owner.read_text() != sheet['etag']):
        part.unlink()
    if not part.exists():
        owner.write_text(sheet['etag'])
    got, t0 = 0, time.perf_counter()
    for attempt in range(8):
        have = part.stat().st_size if part.exists() else 0
        if have >= sheet['bytes']:
            break
        headers = {'User-Agent': b.USER_AGENT, 'If-Match': sheet['etag'], 'Range': f'bytes={have}-'}
        try:
            with urllib.request.urlopen(urllib.request.Request(BULK + sheet['file'], headers=headers), timeout=120) as r, \
                    part.open('ab') as f:
                if r.status != 206:
                    raise RuntimeError(f"{sheet['file']}: expected 206, got {r.status}")
                for chunk in iter(lambda: r.read(1 << 20), b''):
                    f.write(chunk)
                    got += len(chunk)
        except urllib.error.HTTPError as e:
            if e.code == 412:
                raise SystemExit(f"{sheet['file']}: changed during locking (ETag); re-run") from e
            if e.code not in (429, 500, 502, 503, 504):
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
            pass
        time.sleep(min(60, 2 ** attempt * 2) if part.stat().st_size < sheet['bytes'] else 0)
    if part.stat().st_size != sheet['bytes']:
        raise SystemExit(f"{sheet['file']}: got {part.stat().st_size} of {sheet['bytes']} bytes")
    digest = b.sha256_file(part)
    part.replace(dest)
    owner.unlink(missing_ok=True)
    st = dest.stat()
    b.save_json(side, {'sha256': digest, 'etag': sheet['etag'], 'bytes': st.st_size, 'mtimeNs': st.st_mtime_ns,
                       'downloadedBytes': got, 'downloadSeconds': round(time.perf_counter() - t0, 1)})  # this run only
    return digest


def raster(sheet):
    """Geometry of the downloaded GeoTIFF; reading its last row checks the file is complete."""
    with rasterio.open(SRC / sheet['file']) as d:
        if d.count != 3 or set(d.dtypes) != {'uint8'}:
            raise SystemExit(f"{sheet['file']}: expected 3-band uint8, got {d.count} {d.dtypes}")
        if abs(d.res[0] - stac.TOPO50_RES_M) > 1e-6 or abs(d.res[1] - stac.TOPO50_RES_M) > 1e-6:
            raise SystemExit(f"{sheet['file']}: pixel size {d.res}, not 300 dpi at 1:50,000")
        d.read(1, window=((d.height - 1, d.height), (0, d.width)))
        bounds = [round(v, 4) for v in d.bounds]
        size = [d.width, d.height]
    fx = [p[0] for p in sheet['footprintNztm']]
    fy = [p[1] for p in sheet['footprintNztm']]
    if min(fx) < bounds[0] or max(fx) > bounds[2] or min(fy) < bounds[1] or max(fy) > bounds[3]:
        raise SystemExit(f"{sheet['file']}: footprint extends beyond the raster {bounds}")
    return {'rasterBoundsNztm': bounds, 'rasterSize': size}


def crawl():
    """Index plus each sheet's newest edition and its HEAD metadata."""
    body = b.get(INDEX, 8 << 20)
    index = json.loads(body)
    entries = sorted((e for e in index if not CHATHAM.match(e['code'])), key=lambda e: e['code'])
    if len({e['code'] for e in entries}) != len(entries):
        raise SystemExit('duplicate sheet codes in the index')
    with ThreadPoolExecutor(PROBES) as pool:
        found = list(pool.map(metadata, [e['code'] for e in entries]))
    sheets = [{'code': e['code'], 'title': e['title'].removeprefix('Topo50 map: '), 'page': SITE + e['path'],
               **f, 'footprintNztm': footprint(e), 'onGrid': stac.sheet_bounds(e['code']) is not None}
              for e, f in zip(entries, found)]
    return {'started': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()), 'index': body.decode(),
            'excluded': sorted(e['code'] for e in index if CHATHAM.match(e['code'])), 'entries': len(index),
            'sheets': sheets}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('name')
    ap.add_argument('--downloads', type=int, default=6)
    ap.add_argument('--first', default='', help='comma-separated sheet codes to download first')
    args = ap.parse_args()
    pending = SRC / f'{args.name}.crawl.json'
    if pending.exists():  # a resumed run reuses its crawl instead of fetching every LINZ page again
        state = json.loads(pending.read_text())
    else:
        state = crawl()
        b.save_json(pending, state)
    sheets = state['sheets']
    print(f"{len(sheets)} sheets, {sum(s['bytes'] for s in sheets) / 1e9:.2f} GB to verify", file=sys.stderr, flush=True)
    t0 = time.perf_counter()
    first = args.first.split(',')
    order = sorted(sheets, key=lambda s: (s['code'] not in first, s['code']))
    with ThreadPoolExecutor(args.downloads) as pool:
        for s, digest in zip(order, pool.map(download, order)):
            s['sha256'] = digest
            s.update(raster(s))
            print(f"{time.strftime('%H:%M:%S')} {s['file']} {digest[:12]}", file=sys.stderr, flush=True)
    for s in sheets:
        for k in ('major', 'minor', 'file'):
            s.pop(k)
    lock = {
        'schemaVersion': 1, 'name': args.name, 'layer': 'topo50', 'createdUtc': state['started'],
        'index': {'url': INDEX, 'sha256': b.sha256(state['index'].encode()), 'entries': state['entries'],
                  'excluded': state['excluded'], 'excludedReason': 'Chatham Islands: across the antimeridian'},
        'licence': 'CC-BY-4.0', 'licenceUrl': 'https://creativecommons.org/licenses/by/4.0/',
        'licensor': 'Toitū Te Whenua Land Information New Zealand', 'layerUrl': topo50.LAYER_URL,
        'resolutionMetres': stac.TOPO50_RES_M,
        'totalBytes': sum(s['bytes'] for s in sheets),
        'editionSource': f'newest vM-mm on {BULK} by HEAD, M {MAJORS[-1]}-{MAJORS[0]}, mm from 00 (window '
                         f'{MINORS}, widened past a hit at its top)',
        'sheets': sheets,
    }
    b.save_json(b.LOCKS / f'{args.name}.json', lock)
    print(f"{len(sheets)} sheets, {lock['totalBytes']:,} bytes; downloads {time.perf_counter() - t0:.0f} s wall", file=sys.stderr)


if __name__ == '__main__':
    main()
