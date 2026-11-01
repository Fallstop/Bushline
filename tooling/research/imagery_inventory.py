"""Inventory public COG sizes; fetch metadata only, never image objects."""
import hashlib
import gzip
import json
import re
import time
import threading
from concurrent.futures import ThreadPoolExecutor, as_completed
import unicodedata
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

BASE = 'https://nz-imagery.s3.ap-southeast-2.amazonaws.com/'
CONFIG = 'https://raw.githubusercontent.com/linz/basemaps-config/master/config/tileset/aerial.json'
ROOT = Path(__file__).resolve().parents[2]
NS = {'s': 'http://s3.amazonaws.com/doc/2006-03-01/'}
LIMIT = 300 * 1024 * 1024
transferred = 0
requests = 0
reserved = 0
lock = threading.Lock()
CACHE = Path('/tmp/bushline-size-metadata-20261101')


def fetch(url):
    global transferred, requests, reserved
    CACHE.mkdir(exist_ok=True)
    cache = CACHE / (hashlib.sha256(url.encode()).hexdigest() + '.gz')
    if cache.exists():
        return gzip.decompress(cache.read_bytes())
    bound = 2 * 1024 * 1024
    with lock:
        if requests >= 1000 or transferred + reserved + bound > LIMIT:
            raise RuntimeError('Metadata budget exhausted')
        requests += 1
        reserved += bound
    with urllib.request.urlopen(url, timeout=20) as response:
        data = response.read(bound + 1)
    with lock:
        transferred += len(data)
        reserved -= bound
    if len(data) > bound:
        raise RuntimeError('Metadata response exceeds bound')
    cache.write_bytes(gzip.compress(data))
    return data


def normal(value):
    value = unicodedata.normalize('NFKD', value).encode('ascii', 'ignore').decode()
    return re.sub('[^a-z0-9]', '', value.lower())


def inventory(prefix):
    token = None
    count = size = pages = 0
    digest = hashlib.sha256()
    while True:
        query = {'list-type': '2', 'max-keys': '1000', 'prefix': prefix}
        if token:
            query['continuation-token'] = token
        body = fetch(BASE + '?' + urllib.parse.urlencode(query))
        digest.update(body)
        root = ET.fromstring(body)
        pages += 1
        for item in root.findall('s:Contents', NS):
            key = item.findtext('s:Key', namespaces=NS)
            if key.lower().endswith(('.tif', '.tiff')):
                count += 1
                size += int(item.findtext('s:Size', namespaces=NS))
        if root.findtext('s:IsTruncated', namespaces=NS) == 'false':
            break
        next_token = root.findtext('s:NextContinuationToken', namespaces=NS)
        if not next_token or next_token == token:
            raise RuntimeError('Invalid pagination')
        token = next_token
    return {'objects': count, 'bytes': size, 'pages': pages, 'listingSha256': digest.hexdigest()}


def main():
    config_bytes = fetch(CONFIG)
    catalogue_bytes = fetch(BASE + 'catalog.json')
    layers = json.loads(config_bytes)['layers']
    collections = [x for x in json.loads(catalogue_bytes)['links']
                   if x['rel'] == 'child' and '/rgb/2193/' in x['href']]
    by_slug = {normal(x['href'].split('/')[-4]): x for x in collections}
    by_title = {normal(x.get('title', '')): x for x in collections}
    rows, unmatched, excluded, selected = [], [], [], []
    prefixes = set()
    for layer in layers:
        if layer.get('category') == 'Bathymetry' or 'geographx' in layer['name']:
            excluded.append(layer['name'])
            continue
        match = by_slug.get(normal(layer['name'])) or by_title.get(normal(layer['title']))
        if not match:
            unmatched.append({'name': layer['name'], 'title': layer['title']})
            continue
        url = urllib.parse.urljoin(BASE + 'catalog.json', match['href'])
        prefix = urllib.parse.urlparse(url).path.lstrip('/').removesuffix('collection.json')
        if prefix in prefixes:
            continue
        prefixes.add(prefix)
        selected.append((layer, url, prefix))
    def measure(selected):
        layer, url, prefix = selected
        return {'name': layer['name'], 'title': layer['title'], 'source': url,
                'category': layer.get('category'), **inventory(prefix)}
    with ThreadPoolExecutor(max_workers=4) as pool:
        for future in as_completed([pool.submit(measure, x) for x in selected]):
            row = future.result()
            rows.append(row)
            (CACHE / 'completed.json').write_text(json.dumps(rows, indent=2))
            print(f"{len(rows)}/{len(selected)} {row['bytes'] / 1e9:.3f} GB {row['name']}", flush=True)
    rows.sort(key=lambda x: x['name'])
    report = {
        'observedAtUtc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
        'scope': 'RGB NZTM COGs matching current aerial composite layers; includes overlap, excludes unmatched layers, bathymetry and hillshade',
        'configUrl': CONFIG, 'configSha256': hashlib.sha256(config_bytes).hexdigest(),
        'catalogueSha256': hashlib.sha256(catalogue_bytes).hexdigest(),
        'bytes': sum(x['bytes'] for x in rows), 'objects': sum(x['objects'] for x in rows),
        'metadataBodyBytes': transferred, 'metadataRequests': requests,
        'unmatched': unmatched, 'excluded': excluded, 'collections': rows,
    }
    out = ROOT / 'docs/nz-imagery-inventory.json'
    out.write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({k: v for k, v in report.items() if k != 'collections'}, indent=2))


if __name__ == '__main__':
    main()
