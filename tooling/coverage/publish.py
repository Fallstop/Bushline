"""Write the aerial cells manifest and layer config from state.db, then assemble a release.

  publish.py RELEASE [--retain R ...] [--dry-run]

Other layers come from tileserver/releases/dev-nz/osm.json (input in the sources dir) and the
Topo50 fixture, exactly as tileserver/scripts/dev-release.sh builds them.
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
import overview
import stac

NZ = ZoneInfo('Pacific/Auckland')
SOURCES_DIR = os.environ.get('BUSHLINE_SOURCES_DIR', os.path.expanduser('~/.local/share/bushline/sources'))


def nz_date(utc):
    return dt.datetime.fromisoformat(utc.replace('Z', '+00:00')).astimezone(NZ).date().isoformat()


def source_entry(s, lock_name):
    licensors = s['licensors'] or ['Toitū Te Whenua Land Information New Zealand']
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
}

LAYERS = {
    'aerial': {'name': 'Aerial imagery — partial national build (development)', 'prefix': 'Aerial imagery',
               'description': 'Partial coverage: {n} z12 cells from the national pipeline. Historic aerial photos, '
                              'not current conditions; per-cell sourceIds name the contributing surveys.'},
    'satellite': {'name': 'Satellite imagery 10 m (2025–2026)', 'prefix': 'Satellite imagery',
                  # LINZ: copyright is Planet's; the mosaic is Sentinel-2, whose legal notice says the
                  # "Contains modified Copernicus Sentinel data" wording shall accompany adapted data.
                  'note': ' © Planet. Contains modified Copernicus Sentinel data 2025–2026.',
                  'description': 'National 10 m base drawn beneath aerial imagery ({n} z8 cells plus overview). '
                                 'Coarse satellite mosaic, not current conditions.'},
}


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


def provenance(records):
    """Survey metadata from the exact locks each cell was built with; locks are immutable once used."""
    out, checked = {}, {}
    for rec in records:
        name, digest = rec.get('lock'), rec.get('lockSha256')
        if not name or not digest:
            raise SystemExit(f"cell {rec['x']}/{rec['y']} has no lock provenance")
        if name not in checked:
            checked[name] = b.sha256_file(b.LOCKS / f'{name}.json')
        if checked[name] != digest:
            raise SystemExit(f'lock {name} changed after cells were built with it; add a new lock instead')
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


def select(con, planned):
    """Completed, non-empty records for exactly the planned build keys; unbuilt cells are omitted."""
    by_cell = {}
    for xy, key in planned.items():
        row = con.execute('SELECT record FROM cells WHERE key = ?', (key,)).fetchone()
        rec = json.loads(row[0]) if row else None
        if rec and rec.get('sha256'):
            by_cell[xy] = rec
    return by_cell


def layer_config(con, work, layer):
    spec = cell.SPECS[layer]
    by_cell = select(con, planned_cells(layer))
    if not by_cell:
        return None
    used = sorted({sid for r in by_cell.values() for sid in r['sourceIds']})
    surveys = provenance(by_cell.values())
    sources = [source_entry(*surveys[sid]) for sid in used]
    records = [r for _, r in sorted(by_cell.items())]
    ov = overview.ensure(con, spec, records) if spec.min_zoom < spec.cell_zoom else None
    manifest = {'overview': ov, 'cells': [
        {'x': r['x'], 'y': r['y'], 'path': r['path'], 'sourceIds': r['sourceIds']} for r in records]}
    b.save_json(work / f'{layer}-cells.json', manifest)
    t = LAYERS[layer]
    config = {
        'id': layer, 'name': t['name'],
        'cells': str(work / f'{layer}-cells.json'), 'cellZoom': spec.cell_zoom, 'tileSize': b.TILE_PX,
        'attribution': attribution(layer, sources), 'sources': sources, 'schema': None,
        'encoding': {**b.AVIF_OPTIONS, 'bitDepth': 8, 'alpha': 'lossless, binary 0/255',
                     'inputRange': 'full-range 8-bit RGB',
                     'qualityByZoom': {str(z): b.QUALITY_BY_ZOOM[z] for z in range(spec.min_zoom, spec.max_zoom + 1)}},
        'description': t['description'].format(n=len(by_cell)),
    }
    b.save_json(work / f'{layer}.json', config)
    print(f'{layer}: {len(by_cell)} cells, overview {ov is not None}, sources {used}')
    return layer


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('release')
    ap.add_argument('--retain', action='append', default=[])
    ap.add_argument('--dry-run', action='store_true')
    args = ap.parse_args()
    work = b.STATE / 'publish' / args.release
    work.mkdir(parents=True, exist_ok=True)
    con = sqlite3.connect(b.STATE / 'state.db')
    rasters = [n for n in (layer_config(con, work, layer) for layer in LAYERS) if n]
    osm = json.loads((b.REPO / 'tileserver/releases/dev-nz/osm.json').read_text())
    osm['input'] = os.path.join(SOURCES_DIR, osm['input'])
    b.save_json(work / 'osm.json', osm)
    topo = json.loads((b.REPO / 'tileserver/fixtures/topo50.json').read_text())
    topo['input'] = os.path.join(os.environ.get('BUSHLINE_FIXTURE_ROOT', str(b.REPO)), topo['input'])
    b.save_json(work / 'topo50.json', topo)
    print(f'configs in {work}')
    if args.dry_run:
        return
    published = dt.datetime.now(dt.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
    cmd = ['cargo', 'run', '--locked', '--release', '--manifest-path', str(b.REPO / 'tileserver/Cargo.toml'), '--',
           'assemble', '--release', args.release, '--published', published,
           *[a for n in ('osm', 'topo50', *rasters) for a in ('--config', str(work / f'{n}.json'))],
           *[a for r in args.retain for a in ('--retain', r)]]
    subprocess.run(cmd, check=True)


if __name__ == '__main__':
    main()
