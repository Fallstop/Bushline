"""Hiking-priority tiers for aerial cells from DOC open data (CC BY 4.0, used for ordering only).

  tier 1: national parks (S4_NATIONAL_PARK) and 2 km around "Great walk/easy tramping track" tracks
  tier 2: all other public conservation land
  tier 3: everything else with imagery

  tiers.py SNAPSHOT   fetch DOC layers into STATE/doc/SNAPSHOT (cached; pass a dated name to refresh)
"""
import json
import sys
import urllib.parse
import shapely
from shapely.geometry import shape
import base as b

DOC = 'https://services1.arcgis.com/3JjYDyG3oajxU6HO/arcgis/rest/services'
LAYERS = {
    'national-parks': ('DOC_Public_Conservation_Land_FHV', "Section = 'S4_NATIONAL_PARK'"),
    'conservation-land': ('DOC_Public_Conservation_Land_FHV', '1=1'),
    'easy-tracks': ('DOC_Tracks_Open_Data', "CharValue3 = 'Great walk/easy tramping track'"),
}
TRACK_BUFFER_DEG = 0.025  # ~2 km at NZ latitudes; only orders cells, never clips imagery


def fetch(snapshot, name):
    """Paginated GeoJSON, generalised to ~100 m: enough to intersect 7 km cells."""
    path = b.STATE / 'doc' / snapshot / f'{name}.geojson'
    if path.exists():
        return json.loads(path.read_text())
    service, where = LAYERS[name]
    features, offset = [], 0
    while True:
        q = urllib.parse.urlencode({'where': where, 'outFields': 'OBJECTID', 'outSR': 4326, 'f': 'geojson',
                                    'maxAllowableOffset': 0.001, 'geometryPrecision': 4,
                                    'resultOffset': offset, 'resultRecordCount': 1000, 'orderByFields': 'OBJECTID'})
        page = json.loads(b.get(f'{DOC}/{service}/FeatureServer/0/query?{q}', 256 << 20))
        features += page['features']
        if not page.get('properties', {}).get('exceededTransferLimit') and len(page['features']) < 1000:
            break
        offset += len(page['features'])
    out = {'type': 'FeatureCollection', 'source': f'{DOC}/{service}', 'where': where, 'features': features}
    b.save_json(path, out, indent=None)
    return out


def geometry(snapshot, name):
    # Generalised, 4-decimal geometry can be invalid: repair, keep same-dimension parts, union on that grid.
    geoms = []
    for f in fetch(snapshot, name)['features']:
        if not f.get('geometry'):
            continue
        g = shape(f['geometry'])
        polygonal = g.geom_type in ('Polygon', 'MultiPolygon')
        fixed = shapely.make_valid(g, method='structure', keep_collapsed=False) if polygonal else shapely.make_valid(g)
        parts = shapely.get_parts(fixed)
        keep = 'Polygon' if polygonal else 'LineString'
        geoms += [p for p in parts if p.geom_type == keep and not p.is_empty]
    return shapely.union_all(geoms, grid_size=1e-4) if geoms else shapely.GeometryCollection()


def tier_areas(snapshot):
    parks = geometry(snapshot, 'national-parks')
    tracks = geometry(snapshot, 'easy-tracks').buffer(TRACK_BUFFER_DEG)
    return {1: shapely.union_all([parks, tracks]), 2: geometry(snapshot, 'conservation-land')}


def tier(cell_poly, areas):
    for t in (1, 2):
        if areas[t].intersects(cell_poly):
            return t
    return 3


if __name__ == '__main__':
    areas = tier_areas(sys.argv[1])
    print({t: round(a.area, 2) for t, a in areas.items()}, 'deg²', file=sys.stderr)
