"""Pin collections, selected STAC records and original evidence by SHA-256."""
import json
from urllib.parse import urljoin
from shapely.geometry import shape, box
from common import DATA, BBOX, dump, fetch, get_json, sha
from discover import BASES


def main():
    selected = {}
    for kind, base in BASES.items():
        collection = json.loads((DATA / f'raw/{kind}-collection.json').read_text())
        capture = collection['assets']['capture_area']
        fetch(urljoin(base, capture['href']), kind+'-capture.geojson', capture['file:size'], expected=capture['file:checksum'][4:])
        items = []
        for link in collection['links']:
            if link['rel'] != 'item':
                continue
            # BP25 contains the entire requested rectangle; all DEM items are inspected.
            if kind == 'imagery' and 'BP25_' not in link['href']:
                continue
            name = kind + '/' + link['href'].split('/')[-1]
            item = get_json(urljoin(base, link['href']), name, 65536, expected=link['file:checksum'][4:])
            if shape(item['geometry']).intersects(box(*BBOX)):
                asset = item['assets']['visual']
                items.append({'id': item['id'], 'metadata': name, 'url': urljoin(base, asset['href']),
                              'metadataSha256': link['file:checksum'][4:],
                              'advertisedWholeCogSha256': asset['file:checksum'][4:], 'properties': item['properties']})
        selected[kind] = items
        print(kind, [i['id'] for i in items], flush=True)
    out = DATA / 'provenance/selection.json'
    if out.exists():
        assert json.loads(out.read_text()) == selected, 'Selection changed; new revision required'
    else:
        dump(out, selected)


if __name__ == '__main__':
    main()
