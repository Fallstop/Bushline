"""Write raster cell manifests and layer configs from state.db, then assemble a release.

  publish.py RELEASE [--retain R ...] [--dataset CONFIG ...] [--dry-run]

OSM comes from tileserver/releases/dev-nz/osm.json (input in the sources dir). Topo50 comes from its
national cells when any are built, otherwise from the Anchorage fixture as in tileserver/scripts/dev-release.sh.
"""
import argparse
import datetime as dt
import json
import os
import sqlite3
import subprocess
from zoneinfo import ZoneInfo
import base as b
import cell
import elevation_render as er
import overview
import stac
import topo50

NZ = ZoneInfo('Pacific/Auckland')
SOURCES_DIR = str(b.SOURCES)


def nz_date(utc):
    return dt.datetime.fromisoformat(utc.replace('Z', '+00:00')).astimezone(NZ).date().isoformat()


DEM_MODIFICATIONS = ('Reprojected from NZTM to Web Mercator 512 px tiles. LiDAR (read at its 4 m overview) is '
                     'area-averaged to z13; the 8 m base is bilinear-resampled at z13, whose 6.5-7.9 m pixels are '
                     'up to 1.23x finer (the same ladder step as 0.25 m imagery at z18). Each coarser zoom is the '
                     'unweighted mean of its valid children, level by level, so coastal pixels lean towards partly '
                     'covered children. Heights are quantised to 0.1 m in lossless Terrain-RGB WebP; no data is '
                     'alpha 0.')


def source_entry(s, lock_name):
    licensors = s['licensors'] or ['Toitū Te Whenua Land Information New Zealand']
    if 'product' in s:  # elevation lock
        return {**_entry(s, lock_name, licensors), 'modifications': DEM_MODIFICATIONS, 'product': s['product'],
                'maxZoom': cell.ELEVATION.max_zoom,
                **{k: s[k] for k in ('verticalDatum', 'verticalDatumScope', 'verticalDatumEvidence')}}
    return _entry(s, lock_name, licensors)


def _entry(s, lock_name, licensors):
    return {
        'id': s['id'], 'title': s['title'], 'licensors': licensors, 'producers': s['producers'],
        'licence': s['licence'], 'licenceUrl': s['licenceUrl'],
        'captureStart': nz_date(s['captureStartUtc']), 'captureEnd': nz_date(s['captureEndUtc']),
        'resolutionMetres': s['resolutionMetres'],
        'captureUtc': [s['captureStartUtc'], s['captureEndUtc']],
        'maxZoom': b.nominal_max_zoom(s['resolutionMetres']),
        'hosts': s['hosts'], 'collection': s['collection'], 'collectionSha256': s['collectionSha256'],
        'lock': lock_name,
        # LINZ's required form for imagery it hosts but does not own (linz.govt.nz "Attributing elevation or
        # aerial imagery data"); producers and LINZ are not copyright holders.
        'attribution': f"Sourced from the LINZ Data Service{LDS_URLS.get(s['id'], '')} and licensed by "
                       f"{', '.join(licensors)} for reuse under CC BY 4.0",
        'attributionGuide': LINZ_GUIDE,
        'modifications': 'Reprojected from NZTM to Web Mercator 512 px tiles, lossy AVIF RGB graded by zoom, '
                         'lossless binary alpha; coarser zooms area-averaged from source, never upsampled '
                         'beyond the 0.25 m→z18 step.',
    }


LINZ_GUIDE = 'https://www.linz.govt.nz/data/licensing-and-using-data/attributing-elevation-or-aerial-imagery-data'
LDS_URLS = {  # LINZ Data Service layer pages, where known (CC BY 4.0 asks for a link to the material)
    'new-zealand-2025-2026-10m': ' (https://data.linz.govt.nz/layer/125334-new-zealand-10m-satellite-imagery-2025-2026/)',
    'new-zealand_2012_dem_8m': ' (https://data.linz.govt.nz/layer/51768-nz-8m-digital-elevation-model-2012/)',
}

LAYERS = {
    'aerial': {'name': 'Aerial imagery', 'prefix': 'Aerial imagery',
               'description': '{n} z12 cells from the national pipeline; the satellite base shows where no survey exists. Historic aerial photos, '
                              'not current conditions; per-cell sourceIds name the contributing surveys.'},
    'satellite': {'name': 'Satellite imagery 10 m (2025–2026)', 'prefix': 'Satellite imagery',
                  # LINZ: copyright is Planet's; the mosaic is Sentinel-2, whose legal notice says the
                  # "Contains modified Copernicus Sentinel data" wording shall accompany adapted data.
                  'note': ' © Planet. Contains modified Copernicus Sentinel data 2025–2026.',
                  'description': 'National 10 m base drawn beneath aerial imagery ({n} z8 cells plus overview). '
                                 'Coarse satellite mosaic, not current conditions.'},
    'elevation': {'name': 'Elevation (DEM)', 'prefix': 'Elevation',
                  'description': 'Terrain-RGB heights for hillshade and profiles ({n} z10 cells plus a z5-z9 overview). '
                                 '1 m LiDAR (read at 4 m) over the 8 m contour DEM; vertical datum per source.'},
    'topo50': {'name': 'NZ Topo50 maps (1:50,000)',
               'description': 'National Topo50 sheets ({n} z10 cells plus a z8-z9 overview); Chatham Islands not '
                              'included. Per-sheet editions are in sources; per-cell sourceIds name the sheets.'},
}
# LINZ's wording for adapted LINZ-owned data (linz.govt.nz "Attributing LINZ data").
TOPO50_ATTRIBUTION = ('Topo50 maps: contains data sourced from the LINZ Data Service '
                      f'({topo50.LAYER_URL}) licensed for reuse under CC BY 4.0 '
                      '(https://creativecommons.org/licenses/by/4.0/); reprojected and re-encoded by Bushline.')


def attribution(layer, sources):
    licensors = []
    for s in sources:
        for n in s['licensors']:
            if n not in licensors:
                licensors.append(n)
    t = LAYERS[layer]
    return (f"{t['prefix']}: contains data sourced from the LINZ Data Service, licensed by {', '.join(licensors)} "
            f"for reuse under CC BY 4.0; reprojected and re-encoded by Bushline.{t.get('note', '')} "
            'Dates and resolution vary by survey; see sources.')


def lock_of(rec, checked):
    """Name of the lock a cell was built with, refusing a lock edited since; locks are immutable once used."""
    name, digest = rec.get('lock'), rec.get('lockSha256')
    if not name or not digest:
        raise SystemExit(f"cell {rec['x']}/{rec['y']} has no lock provenance")
    if name not in checked:
        checked[name] = b.sha256_file(b.LOCKS / f'{name}.json')
    if checked[name] != digest:
        raise SystemExit(f'lock {name} changed after cells were built with it; add a new lock instead')
    return name


def provenance(records):
    """Survey metadata from the exact locks each cell was built with."""
    out, checked = {}, {}
    for rec in records:
        name = lock_of(rec, checked)
        for s in stac.load_lock(name)['surveys']:
            if s['id'] in rec['sourceIds']:
                prev = out.get(s['id'])
                if prev and prev[0]['collectionSha256'] != s['collectionSha256']:
                    raise SystemExit(f"survey {s['id']} differs between locks {prev[1]} and {name}")
                out[s['id']] = (s, name)
    return out


def planned_cells(layer):
    """{(x, y): build key} for the layer's cells in the queued plans, later plans winning. A release
    publishes exactly these builds, so a cell dropped from planning or rebuilt under different
    inputs never resurfaces from history."""
    queue = b.STATE / 'control/queue'
    if not queue.exists():
        raise SystemExit('no plan queue: a release publishes exactly the queued plans')
    out = {}
    spec = cell.SPECS[layer]
    for name in filter(None, (l.strip() for l in queue.read_text().splitlines())):
        plan = json.loads((b.STATE / 'plans' / f'{name}.json').read_text())
        if plan.get('layer', 'aerial') == layer:
            out.update({(c['x'], c['y']): cell.build_key(c, spec) for c in plan['cells']})
    return out


def archive(rec):
    path = b.cell_file(rec)
    if path is None:
        raise SystemExit(f"cell {rec['x']}/{rec['y']}: neither its build file nor its store object exists; rebuild it")
    return path


def select(con, planned):
    """Completed, non-empty records for exactly the planned build keys; unbuilt cells are omitted."""
    by_cell = {}
    for xy, key in planned.items():
        row = con.execute('SELECT record FROM cells WHERE key = ?', (key,)).fetchone()
        rec = json.loads(row[0]) if row else None
        if rec and rec.get('sha256'):
            by_cell[xy] = rec
    return by_cell


def sheet_sources(records):
    """One source per sheet that drew pixels, from the lock each cell was built with. A new lock that
    changes some sheets rebuilds only the cells using them, so a layer can span locks; build keys pin
    each sheet's SHA-256, so cells naming one sheet can disagree only if something is inconsistent."""
    out, checked, locks = {}, {}, {}
    for rec in records:
        name = lock_of(rec, checked)
        if name not in locks:
            locks[name] = topo50.load_lock(name)
        lock = locks[name]
        for s in lock['sheets']:
            if s['code'] not in rec['sourceIds']:
                continue
            prev = out.get(s['code'])
            if prev and prev[0]['sha256'] != s['sha256']:
                raise SystemExit(f"sheet {s['code']} differs between locks {prev[2]} and {name}")
            out[s['code']] = (s, lock, name)
    return [{'id': s['code'], 'title': f"NZ Topo50 {s['title']}", 'licensors': [lock['licensor']], 'producers': [],
             'licence': lock['licence'], 'licenceUrl': lock['licenceUrl'], 'edition': s['edition'],
             'url': s['url'], 'lastModified': s['lastModified'], 'sha256': s['sha256']}
            for _, (s, lock, _) in sorted(out.items())]


def encoding(layer, spec):
    if layer == 'elevation':
        return {'format': 'webp', 'lossless': True, 'webp': er.WEBP, 'tileType': 'raster-dem',
                'heightStepMetres': er.INTERVAL, 'resampling': 'GDAL average NZTM to Web Mercator at z13 for LiDAR, bilinear for the '
                'coarser 8 m base; full-support priority composite; mean of valid children below',
                'nodata': 'alpha 0 over the 0 m colour', 'sourceReadMetres': {'dem_1m': 4.0, 'dem_8m': 8.0}}
    if layer == 'topo50':
        return {**topo50.OPTIONS, 'bitDepth': 8, 'inputRange': 'full-range 8-bit RGB',
                'alpha': 'lossless, binary 0/255; only tiles at the edge of the sheet union have alpha',
                'qualityByZoom': {str(z): topo50.OPTIONS['quality'] for z in range(spec.min_zoom, spec.max_zoom + 1)},
                'resampling': 'GDAL average NZTM to Web Mercator at z13; 2x2 box averages below; never upsampled',
                'sourceResolutionMetres': stac.TOPO50_RES_M, 'neatLineReplacedMetres': topo50.FRAME_M}
    return {**b.AVIF_OPTIONS, 'bitDepth': 8, 'alpha': 'lossless, binary 0/255', 'inputRange': 'full-range 8-bit RGB',
            'qualityByZoom': {str(z): b.QUALITY_BY_ZOOM[z] for z in range(spec.min_zoom, spec.max_zoom + 1)}}


def layer_config(con, work, layer):
    spec = cell.SPECS[layer]
    by_cell = select(con, planned_cells(layer))
    if not by_cell:
        return None
    records = [r for _, r in sorted(by_cell.items())]
    if layer == 'topo50':
        sources = sheet_sources(records)
        credit = TOPO50_ATTRIBUTION
    else:
        surveys = provenance(by_cell.values())
        sources = [source_entry(*surveys[sid]) for sid in sorted({s for r in records for s in r['sourceIds']})]
        credit = attribution(layer, sources)
    used = [s['id'] for s in sources]
    ov = overview.ensure(con, spec, records) if spec.min_zoom < spec.cell_zoom else None
    manifest = {'overview': ov, 'cells': [
        {'x': r['x'], 'y': r['y'], 'path': str(archive(r)), 'sourceIds': r['sourceIds']} for r in records]}
    b.save_json(work / f'{layer}-cells.json', manifest)
    t = LAYERS[layer]
    config = {
        'id': layer, 'name': t['name'],
        'cells': str(work / f'{layer}-cells.json'), 'cellZoom': spec.cell_zoom, 'tileSize': b.TILE_PX,
        'attribution': credit, 'sources': sources, 'schema': None, 'encoding': encoding(layer, spec),
        'description': t['description'].format(n=len(by_cell)),
    }
    if layer == 'elevation':
        config['dem'] = {'encoding': 'mapbox', 'baseShift': er.BASE_SHIFT, 'interval': er.INTERVAL, 'nodata': 'alpha0',
                         'unit': 'metre', 'verticalDatum': 'per source (sources[].verticalDatum)'}
    b.save_json(work / f'{layer}.json', config)
    print(f'{layer}: {len(by_cell)} cells, overview {ov is not None}, {len(used)} sources: {used[:20]}')
    return layer


def main():
    with b.publish_lock():
        run()


def run():
    ap = argparse.ArgumentParser()
    ap.add_argument('release')
    ap.add_argument('--retain', action='append', default=[])
    ap.add_argument('--dataset', action='append', default=[], help='assemble --dataset config, e.g. the DOC snapshot')
    ap.add_argument('--dry-run', action='store_true')
    args = ap.parse_args()
    work = b.STATE / 'publish' / args.release
    work.mkdir(parents=True, exist_ok=True)
    con = sqlite3.connect(b.STATE / 'state.db')
    rasters = [n for n in (layer_config(con, work, layer) for layer in LAYERS) if n]
    osm = json.loads((b.REPO / 'tileserver/releases/dev-nz/osm.json').read_text())
    osm['input'] = os.path.join(SOURCES_DIR, osm['input'])
    b.save_json(work / 'osm.json', osm)
    if 'topo50' not in rasters:  # the fixture stands in until national Topo50 cells exist
        topo = json.loads((b.REPO / 'tileserver/fixtures/topo50.json').read_text())
        topo['input'] = os.path.join(os.environ.get('BUSHLINE_FIXTURE_ROOT', str(b.REPO)), topo['input'])
        b.save_json(work / 'topo50.json', topo)
    print(f'configs in {work}')
    if args.dry_run:
        return
    published = dt.datetime.now(dt.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
    built = subprocess.run([b.REPO / 'tileserver/scripts/build.sh'], check=True, stdout=subprocess.PIPE, text=True)
    cmd = [built.stdout.strip(), 'assemble', '--release', args.release, '--published', published,
           *[a for n in ('osm', *({'topo50'} - set(rasters)), *rasters) for a in ('--config', str(work / f'{n}.json'))],
           *[a for r in args.retain for a in ('--retain', r)],
           *[a for d in args.dataset for a in ('--dataset', os.path.abspath(d))]]
    subprocess.run(cmd, check=True)
    import prune_cells
    for layer in rasters:
        prune_cells.record_objects(con, layer, args.release)


if __name__ == '__main__':
    main()
