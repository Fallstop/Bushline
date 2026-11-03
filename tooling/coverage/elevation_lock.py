"""Write the elevation lock: basemaps-config elevation.json order plus each DEM collection's SHA-256.

  elevation_lock.py NAME --commit SHA   writes tooling/coverage/lock/NAME.json

Same shape as the aerial lock (lock.py), so planning, fetching and provenance reuse its code. Vertical
datums are recorded per source from what LINZ states, never assumed.
"""
import argparse
import json
import sys
import time
from concurrent.futures import ThreadPoolExecutor
import base as b
import lock as aerial_lock

CONFIG = 'https://raw.githubusercontent.com/linz/basemaps-config/{commit}/config/tileset/elevation.json'
S3_ELEVATION = 'https://nz-elevation.s3.ap-southeast-2.amazonaws.com/'
LIDAR_LAYER = 'https://data.linz.govt.nz/layer/121859-new-zealand-lidar-1m-dem/'
CONTOUR_LAYER = 'https://data.linz.govt.nz/layer/51768-nz-8m-digital-elevation-model-2012/'
# Checked 2026-11-03 on the LDS layer pages and their ISO 19115 metadata.
DATUMS = {
    'dem_1m': {'verticalDatum': 'NZVD2016', 'verticalDatumScope': 'national-layer',
               'verticalDatumEvidence': f'{LIDAR_LAYER}: "Vertical datum is NZVD2016." LINZ states this for its '
                                        'national LiDAR 1m DEM, assembled from these surveys; the survey '
                                        'collections do not restate it.'},
    'dem_8m': {'verticalDatum': 'unverified', 'verticalDatumScope': 'none-stated',
               'verticalDatumEvidence': f'{CONTOUR_LAYER}: no vertical datum stated (only EPSG:2193 and '
                                        '"within ±10 metres vertically"; interpolated from Topo50 20 m contours).'},
}


def https(s3_prefix):
    if not s3_prefix.startswith('s3://nz-elevation/'):
        raise SystemExit(f'{s3_prefix}: not in s3://nz-elevation')
    return S3_ELEVATION + s3_prefix.removeprefix('s3://nz-elevation/') + 'collection.json'


def survey(priority, layer):
    url = https(layer['2193'])
    s = aerial_lock.survey(priority, layer, url)
    product = layer['2193'].rstrip('/').split('/')[-2]
    if product not in DATUMS:
        raise SystemExit(f"{layer['name']}: unexpected product {product}")
    return {**s, 'product': product, **DATUMS[product]}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('name')
    ap.add_argument('--commit', required=True, help='linz/basemaps-config commit')
    args = ap.parse_args()
    config_url = CONFIG.format(commit=args.commit)
    config = b.get(config_url)
    catalogue = b.get(S3_ELEVATION + 'catalog.json')
    layers = json.loads(config)['layers']
    with ThreadPoolExecutor(8) as pool:
        surveys = list(pool.map(lambda t: survey(*t), enumerate(layers)))
    lock = {
        'schemaVersion': 1,
        'name': args.name,
        'layer': 'elevation',
        'createdUtc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
        'basemapsConfig': {'commit': args.commit, 'url': config_url, 'sha256': b.sha256(config),
                           'order': 'later layers draw on top'},
        'catalogueSha256': b.sha256(catalogue),
        'unmatched': [],
        'excluded': [],
        'surveys': surveys,
    }
    b.save_json(b.LOCKS / f'{args.name}.json', lock)
    print(f'{len(surveys)} DEM sources pinned', file=sys.stderr)


if __name__ == '__main__':
    main()
