"""Acquire exact DOC geometry and enumerate intersecting LINZ source objects."""
import json
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from shapely.geometry import shape, mapping
from shapely.ops import unary_union
from rasterio.warp import transform_geom
from common import DATA, fetch, save

DOC = 'https://services1.arcgis.com/3JjYDyG3oajxU6HO/arcgis/rest/services/DOC_Public_Conservation_Land_FHV/FeatureServer/0'
COL = 'https://nz-imagery.s3.ap-southeast-2.amazonaws.com/tasman/tasman_2024-2025_0.25m/rgb/2193/collection.json'


def query(**kw):
    return DOC + '/query?' + urllib.parse.urlencode(kw)


def main():
    layer = fetch(DOC + '?f=pjson', 'current-doc-layer.json')
    item = fetch('https://www.arcgis.com/sharing/rest/content/items/' + layer['serviceItemId'] + '?f=json', 'current-doc-item.json')
    where = "Name = 'Abel Tasman National Park' AND Type = 'NATIONAL_PARK'"
    ids = fetch(query(f='json', where=where, returnIdsOnly='true'), 'current-doc-ids.json')['objectIds']
    features = []
    for offset in range(0, len(ids), 100):
        page = fetch(query(f='geojson', where=where, outFields='*', outSR=2193,
                           orderByFields='OBJECTID', resultOffset=offset,
                           resultRecordCount=100), f'current-doc-page-{offset}.json')
        features.extend(page['features'])
    assert {f['properties']['OBJECTID'] for f in features} == set(ids)
    geom = unary_union([shape(f['geometry']) for f in features])
    assert geom.is_valid
    save(DATA / 'provenance/boundary-nztm.geojson', dict(type='FeatureCollection',
         crs=dict(type='name', properties=dict(name='EPSG:2193')), features=features))
    save(DATA / 'provenance/boundary.json', dict(source=DOC, owner=item.get('owner'),
         service_item=layer['serviceItemId'], exact_name='Abel Tasman National Park',
         feature_ids=ids, area_m2=geom.area, bounds=geom.bounds, buffer_m=0,
         components=len(geom.geoms), holes=sum(len(g.interiors) for g in geom.geoms),
         license='CC-BY-4.0', attribution='Crown Copyright: Department of Conservation Te Papa Atawhai 2026'))
    collection = fetch(COL, 'collection.json')
    fetch(collection['links'][0]['href'], 'stac-root.json')
    capture = fetch(urllib.parse.urljoin(COL, collection['assets']['capture_area']['href']),
                    'capture-area.json', collection['assets']['capture_area']['file:checksum'])
    capture_geom = unary_union([shape(transform_geom('EPSG:4326','EPSG:2193',f['geometry'])) for f in capture.get('features', [capture])])
    def inspect(link):
        url = urllib.parse.urljoin(COL, link['href'])
        it = fetch(url, 'items/' + url.rsplit('/',1)[-1], link.get('file:checksum'))
        geometry = shape(transform_geom('EPSG:4326', 'EPSG:2193', it['geometry']))
        if not geometry.intersects(geom):
            return None
        asset = it['assets']['visual']
        href = urllib.parse.urljoin(url, asset['href'])
        with urllib.request.urlopen(urllib.request.Request(href, method='HEAD'), timeout=120) as r:
            size, etag = int(r.headers['Content-Length']), r.headers['ETag']
        return dict(id=it['id'], url=href, bytes=size, etag=etag,
                    sha256=asset['file:checksum'][4:], geometry=mapping(geometry),
                    capture_start=it['properties']['start_datetime'], capture_end=it['properties']['end_datetime'])
    links = [x for x in collection['links'] if x['rel']=='item']
    with ThreadPoolExecutor(max_workers=4) as pool:
        selected = [x for x in pool.map(inspect,links) if x]
    result = dict(collection=COL, license=collection['license'], providers=collection['providers'],
                  resolution_m=0.25, sources=selected, planned_source_bytes=sum(x['bytes'] for x in selected),
                  park_area_m2=geom.area, simplified_capture_intersection_m2=geom.intersection(capture_geom).area,
                  coverage_authority='Native source alpha is measured during encoding; capture polygon is only discovery evidence.')
    save(DATA / 'provenance/selection.json', result)
    print(json.dumps({k:v for k,v in result.items() if k!='sources'}, indent=2), flush=True)

if __name__ == '__main__':
    main()
