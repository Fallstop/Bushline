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
        'modifications': 'Reprojected from NZTM to Web Mercator 512 px tiles, lossy AVIF RGB graded by zoom, '
                         'lossless binary alpha; coarser zooms area-averaged from source, never upsampled '
                         'beyond the 0.25 m→z18 step.',
    }


def attribution(sources):
    names = []
    for s in sources:
        for n in s['licensors'] + s['producers']:
            if n not in names:
                names.append(n)
    return ('Aerial imagery: © ' + '; '.join(names) + '; Toitū Te Whenua LINZ, CC BY 4.0. '
            'Dates and resolution vary by survey; see sources.')


def aerial_config(con, work):
    rows = [json.loads(r) for (r,) in con.execute("SELECT record FROM cells WHERE layer='aerial' AND sha256 IS NOT NULL")]
    by_cell = {}
    for r in rows:  # several plans may build the same cell; the newest record wins
        by_cell[(r['x'], r['y'])] = r
    used = sorted({sid for r in by_cell.values() for sid in r['sourceIds']})
    lock_names = sorted({json.loads((b.STATE / 'plans' / f'{p}.json').read_text())['lock']
                         for (p,) in con.execute("SELECT DISTINCT plan FROM cells WHERE layer='aerial'")})
    surveys = {s['id']: (s, n) for n in lock_names for s in stac.load_lock(n)['surveys']}
    sources = [source_entry(*surveys[sid]) for sid in used]
    manifest = {'overview': None, 'cells': [
        {'x': x, 'y': y, 'path': r['path'], 'sourceIds': r['sourceIds']} for (x, y), r in sorted(by_cell.items())]}
    b.save_json(work / 'aerial-cells.json', manifest)
    config = {
        'id': 'aerial', 'name': 'Aerial imagery — partial national build (development)',
        'cells': str(work / 'aerial-cells.json'), 'cellZoom': b.CELL_ZOOM, 'tileSize': b.TILE_PX,
        'attribution': attribution(sources), 'sources': sources, 'schema': None,
        'encoding': {**b.AVIF_OPTIONS, 'bitDepth': 8, 'alpha': 'lossless, binary 0/255',
                     'inputRange': 'full-range 8-bit RGB', 'qualityByZoom': {str(z): b.QUALITY_BY_ZOOM[z]
                                                                            for z in range(12, 19)}},
        'description': f'Partial coverage: {len(by_cell)} z12 cells from the national pipeline. Historic aerial '
                       'photos, not current conditions; per-cell sourceIds name the contributing surveys.',
    }
    b.save_json(work / 'aerial.json', config)
    return len(by_cell), used


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('release')
    ap.add_argument('--retain', action='append', default=[])
    ap.add_argument('--dry-run', action='store_true')
    args = ap.parse_args()
    work = b.STATE / 'publish' / args.release
    work.mkdir(parents=True, exist_ok=True)
    con = sqlite3.connect(b.STATE / 'state.db')
    cells, used = aerial_config(con, work)
    osm = json.loads((b.REPO / 'tileserver/releases/dev-nz/osm.json').read_text())
    osm['input'] = os.path.join(SOURCES_DIR, osm['input'])
    b.save_json(work / 'osm.json', osm)
    topo = json.loads((b.REPO / 'tileserver/fixtures/topo50.json').read_text())
    topo['input'] = os.path.join(os.environ.get('BUSHLINE_FIXTURE_ROOT', str(b.REPO)), topo['input'])
    b.save_json(work / 'topo50.json', topo)
    print(f'aerial: {cells} cells, sources {used}; configs in {work}')
    if args.dry_run:
        return
    published = dt.datetime.now(dt.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
    cmd = ['cargo', 'run', '--locked', '--release', '--manifest-path', str(b.REPO / 'tileserver/Cargo.toml'), '--',
           'assemble', '--release', args.release, '--published', published,
           *[a for n in ('osm', 'topo50', 'aerial') for a in ('--config', str(work / f'{n}.json'))],
           *[a for r in args.retain for a in ('--retain', r)]]
    subprocess.run(cmd, check=True)


if __name__ == '__main__':
    main()
