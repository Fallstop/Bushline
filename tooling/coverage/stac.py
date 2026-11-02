"""Verified STAC access: collection, capture area and items, each checked against its pinned hash."""
import json
import re
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from functools import lru_cache
import shapely
from rasterio.warp import transform_geom
from shapely.geometry import box, mapping, shape
import base as b

# LINZ NZTopo50 sheet grid (verified against 1,044 item footprints, 2026-11-01): 24 x 36 km sheets,
# columns east from 988,000 E, letter-pair rows (no I/O) south from 6,810,000 N; NAME_SCALE_RRCC tiles
# divide a sheet into 50000/SCALE rows and columns.
LETTERS = 'ABCDEFGHJKLMNPQRSTUVWXYZ'
TOPO50_RES_M = 25.4 / 300 * 50  # Topo50 GeoTIFFs: 300 dpi at 1:50,000 = 4.2333 m pixels
SHEET = re.compile(r'^([A-HJ-NP-Z]{2})(\d{2})(?:_(\d+)_(\d+))?$')


def sheet_bounds(name):
    """NZTM (left, bottom, right, top) of a LINZ tile name, or None if it is not on the sheet grid."""
    m = SHEET.match(name)
    if not m:
        return None
    letters, col, scale, idx = m.groups()
    left = 988000 + int(col) * 24000
    top = 6810000 - (LETTERS.index(letters[0]) * 24 + LETTERS.index(letters[1])) * 36000
    w, h = 24000.0, 36000.0
    if scale:
        f = 50000 // int(scale)
        if f * int(scale) != 50000 or len(idx) % 2:
            return None
        w, h = w / f, h / f
        k = len(idx) // 2
        left += (int(idx[k:]) - 1) * w
        top -= (int(idx[:k]) - 1) * h
    return left, top - h, left + w, top


def lonlat(bounds_nztm):
    """Lon/lat polygon of an NZTM rectangle, densified so curved edges stay within metres."""
    ring = shapely.segmentize(box(*bounds_nztm), 200)
    return shape(transform_geom('EPSG:2193', 'EPSG:4326', mapping(ring), precision=-1))


def load_lock(name):
    return json.loads((b.LOCKS / f'{name}.json').read_text())


def collection(survey):
    return json.loads(b.cached(survey['collection'], survey['collectionSha256']))


@lru_cache(maxsize=256)
def _capture(url, digest):
    geo = json.loads(b.cached(url, digest))
    geoms = [shape(f['geometry']) for f in geo['features']] if 'features' in geo else [shape(geo)]
    return shapely.make_valid(shapely.union_all(geoms))


def capture_area(survey):
    """Lon/lat (NZGD2000 ≈ WGS84) footprint of captured imagery."""
    return _capture(survey['captureArea'], survey['captureAreaSha256'])


@lru_cache(maxsize=256)
def _footprints(collection_url, collection_sha):
    """(links, footprints, STRtree) for one collection, computed once per process."""
    c = json.loads(b.cached(collection_url, collection_sha))
    links = [l for l in c['links'] if l['rel'] == 'item']

    def footprint(link):
        name = link['href'].rsplit('/', 1)[-1].removesuffix('.json')
        nztm = sheet_bounds(name)
        return lonlat(nztm) if nztm else shape(_fetch(collection_url, link)[1]['geometry'])

    with ThreadPoolExecutor(8) as pool:
        feet = list(pool.map(footprint, links))
    return links, feet, shapely.STRtree(feet)


def _fetch(collection_url, link):
    url = urllib.parse.urljoin(collection_url, link['href'])
    return url, json.loads(b.cached(url, b.multihash_sha256(link['file:checksum'])))


def items(survey, within=None, threads=16):
    """Items of a survey (optionally only those whose footprint meets `within`), checksum-verified.

    Footprints come from the sheet grid where the item name allows it, so only items that survive the
    spatial filter are fetched; other names fall back to fetching the item for its geometry."""
    links, feet, tree = _footprints(survey['collection'], survey['collectionSha256'])
    hits = range(len(links)) if within is None else sorted(tree.query(within, predicate='intersects'))

    def one(i):
        url, item = _fetch(survey['collection'], links[i])
        assets = [a for a in item['assets'].values() if a.get('type', '').startswith('image/tiff')]
        if len(assets) != 1:
            raise RuntimeError(f'{url}: expected one TIFF asset, found {len(assets)}')
        a = assets[0]
        return {'survey': survey['id'], 'id': item['id'], 'url': urllib.parse.urljoin(url, a['href']),
                'sha256': b.multihash_sha256(a['file:checksum']), 'geometry': feet[i]}

    with ThreadPoolExecutor(threads) as pool:
        out = list(pool.map(one, hits))
    return sorted(out, key=lambda i: i['id'])
