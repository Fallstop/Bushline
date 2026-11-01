"""Write the committed input lock: pinned basemaps-config order plus each matched STAC collection's SHA-256.

Collection links carry each item's file:checksum and items carry each COG's, so a pinned collection
transitively pins every source byte without listing 224k files here.

  lock.py NAME [--commit SHA]   writes tooling/coverage/lock/NAME.json
"""
import argparse
import json
import re
import sys
import time
import unicodedata
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
import base as b

# Basemaps layer names that differ from their STAC collection slug (checked against catalog.json).
ALIASES = {
    'canterbury-waitaki-2021-0.3m': './canterbury/waitaki_2021_0.3m/rgb/2193/collection.json',
    'canterbury-mackenzie-2021-0.3m': './canterbury/mackenzie_2021_0.3m/rgb/2193/collection.json',
    'nz-nearshore-islands-satellite-2010-2021-0.5m': './new-zealand/nearshore-islands_2010-2021_0.5m/rgb/2193/collection.json',
}
LICENCES = {'CC-BY-4.0': 'https://creativecommons.org/licenses/by/4.0/'}


def normal(value):
    value = unicodedata.normalize('NFKD', value).encode('ascii', 'ignore').decode()
    return re.sub('[^a-z0-9]', '', value.lower())


def resolution(collection, name):
    gsd = collection.get('gsd')
    if isinstance(gsd, (int, float)) and gsd > 0:
        return float(gsd)
    m = re.search(r'-(\d+(?:\.\d+)?)m$', name)
    if not m:
        raise SystemExit(f'{name}: no resolution in STAC gsd or name')
    return float(m.group(1))


def survey(priority, layer, url):
    body = b.get(url, 64 << 20)
    c = json.loads(body)
    roles = lambda role: [p['name'] for p in c.get('providers', []) if role in p.get('roles', [])]
    licence = c.get('license')
    if licence not in LICENCES:
        raise SystemExit(f"{layer['name']}: licence {licence!r} is not an approved redistribution licence")
    (start, end), = c['extent']['temporal']['interval']
    area = c.get('assets', {}).get('capture_area')
    if not area or 'file:checksum' not in area:
        raise SystemExit(f"{layer['name']}: collection has no checksummed capture_area")
    return {
        'id': layer['name'],
        'priority': priority,
        'title': c.get('title') or layer['title'],
        'category': layer.get('category'),
        'basemapsMinZoom': layer.get('minZoom', 0),
        'collection': url,
        'collectionSha256': b.sha256(body),
        'captureArea': urllib.parse.urljoin(url, area['href']),
        'captureAreaSha256': b.multihash_sha256(area['file:checksum']),
        'resolutionMetres': resolution(c, layer['name']),
        'captureStartUtc': start,
        'captureEndUtc': end,
        'licence': licence,
        'licenceUrl': LICENCES[licence],
        'licensors': roles('licensor'),
        'producers': roles('producer'),
        'hosts': roles('host'),
        'bbox': c['extent']['spatial']['bbox'][0],
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('name')
    ap.add_argument('--commit', help='linz/basemaps-config commit; defaults to the current master head')
    args = ap.parse_args()
    commit = args.commit or json.loads(b.get('https://api.github.com/repos/linz/basemaps-config/commits/master'))['sha']
    config_url = b.BASEMAPS.format(commit=commit)
    config = b.get(config_url)
    catalogue = b.get(b.S3 + 'catalog.json')
    children = [x for x in json.loads(catalogue)['links'] if x['rel'] == 'child' and '/rgb/2193/' in x['href']]
    by_slug = {normal(x['href'].split('/')[-4]): x for x in children}
    by_title = {normal(x.get('title', '')): x for x in children}
    chosen, unmatched, excluded, seen = [], [], [], set()
    for priority, layer in enumerate(json.loads(config)['layers']):
        if layer.get('category') in ('Bathymetry', 'Elevation') or 'geographx' in layer['name']:
            excluded.append(layer['name'])
            continue
        alias = ALIASES.get(layer['name'])
        match = ({'href': alias} if alias else None) or by_slug.get(normal(layer['name'])) or by_title.get(normal(layer['title']))
        if not match:
            unmatched.append(layer['name'])
            continue
        url = urllib.parse.urljoin(b.S3 + 'catalog.json', match['href'])
        if url not in seen:
            seen.add(url)
            chosen.append((priority, layer, url))
    with ThreadPoolExecutor(8) as pool:
        surveys = list(pool.map(lambda t: survey(*t), chosen))
    lock = {
        'schemaVersion': 1,
        'name': args.name,
        'createdUtc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
        'basemapsConfig': {'commit': commit, 'url': config_url, 'sha256': b.sha256(config),
                           'order': 'later layers draw on top'},
        'catalogueSha256': b.sha256(catalogue),
        'unmatched': unmatched,
        'excluded': excluded,
        'surveys': surveys,
    }
    b.save_json(b.LOCKS / f'{args.name}.json', lock)
    print(f'{len(surveys)} surveys pinned, {len(unmatched)} unmatched, {len(excluded)} excluded', file=sys.stderr)


if __name__ == '__main__':
    main()
