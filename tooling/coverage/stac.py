"""Verified STAC access: collection, capture area and items, each checked against its pinned hash."""
import json
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from functools import lru_cache
import shapely
from shapely.geometry import shape
import base as b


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


def items(survey, within=None, threads=8):
    """Items of a survey (optionally only those whose STAC geometry meets `within`), checksum-verified.

    Item geometry is only known after fetching, so every item of an intersecting collection is fetched
    once; bodies are cached under STATE/meta and re-verified against the collection's link checksum."""
    c = collection(survey)
    links = [l for l in c['links'] if l['rel'] == 'item']

    def one(link):
        url = urllib.parse.urljoin(survey['collection'], link['href'])
        item = json.loads(b.cached(url, b.multihash_sha256(link['file:checksum'])))
        assets = [a for a in item['assets'].values() if a.get('type', '').startswith('image/tiff')]
        if len(assets) != 1:
            raise RuntimeError(f'{url}: expected one TIFF asset, found {len(assets)}')
        a = assets[0]
        return {
            'survey': survey['id'],
            'id': item['id'],
            'url': urllib.parse.urljoin(url, a['href']),
            'sha256': b.multihash_sha256(a['file:checksum']),
            'geometry': shape(item['geometry']),
        }

    with ThreadPoolExecutor(threads) as pool:
        out = list(pool.map(one, links))
    if within is not None:
        out = [i for i in out if i['geometry'].intersects(within)]
    return sorted(out, key=lambda i: i['id'])
