"""Stop storing aerial twice: drop build files the live tile store already holds, and builds no plan uses.

  prune_cells.py record RELEASE   note each published cell's store object in its record (publish does this)
  prune_cells.py prune [--dry-run]

A cell's record keeps its build key and provenance; base.cell_file then reads the live store's object instead,
and the worker counts the cell as done while that object exists. Only aerial records get objects: the other
layers build overviews from their cells' side files, so they keep those files and lose only builds no plan uses.
Pruning needs the worker's pause switch on, and holds the publish lock.
"""
import argparse
import json
import time
import sqlite3
import sys
import base as b
import pmdir
import publish

REPLACEABLE = {'aerial'}
SETTLE_S = 3600  # a build file younger than this may belong to a cell that just finished


def record_objects(con, layer, release):
    """After a publish: each planned aerial cell's object, once it is in the live store and its tile list matches
    the build's. A trial publish's new objects are not live, so they are skipped."""
    if layer not in REPLACEABLE:
        return
    index = b.TILES / 'releases' / release / 'layers' / layer / 'cells.json'
    published = {(c['x'], c['y']): c for c in json.loads(index.read_text())['cells']}
    noted = skipped = 0
    for xy, key in publish.planned_cells(layer).items():
        row = con.execute('SELECT record FROM cells WHERE key = ?', (key,)).fetchone()
        pub = published.get(xy)
        rec = json.loads(row[0]) if row else {}
        if not rec.get('sha256') or pub is None or rec.get('object') == pub['sha256']:
            continue
        built = b.cell_file(rec)
        obj = b.LIVE_TILES / 'objects' / f"{pub['sha256']}.pmtiles"
        if not obj.is_file():
            skipped += 1
            continue
        if built is None or pmdir.signature(built) != pmdir.signature(obj):
            skipped += 1
            print(f'{layer} {xy}: object not recorded, its tiles could not be matched to the build', file=sys.stderr)
            continue
        con.execute("UPDATE cells SET record = json_set(record, '$.object', ?, '$.objectBytes', ?) WHERE key = ?",
                    (pub['sha256'], pub['bytes'], key))
        noted += 1
    con.commit()
    print(f'{layer}: {noted} objects recorded, {skipped} skipped', file=sys.stderr)


def live_objects():
    current = json.loads((b.LIVE_TILES / 'current.json').read_text())
    out = set()
    for release in [current['release'], *current.get('retained', [])]:
        for meta in (b.LIVE_TILES / 'releases' / release / 'layers').glob('*.json'):
            cells = meta.with_suffix('') / 'cells.json'
            if cells.is_file():
                out.update(c['sha256'] for c in json.loads(cells.read_text())['cells'])
    return out


def plan_prune(con):
    """[(path, bytes, reason)] to delete."""
    live = live_objects()
    young = time.time() - SETTLE_S
    out = []
    for folder in sorted(p for p in (b.STATE / 'cells').iterdir() if p.is_dir()):
        layer = folder.name
        planned = set(publish.planned_cells(layer).values()) if layer in publish.cell.SPECS else set()
        recs = [json.loads(r) for k, r in con.execute('SELECT key, record FROM cells WHERE layer = ?', (layer,)) if k in planned]
        by_stem = {r['sha256']: r for r in recs if r.get('sha256')}
        overviews = {s for s, in con.execute('SELECT sha256 FROM overviews WHERE layer = ?', (layer,))}
        for f in sorted(folder.iterdir()):
            stem, _, ext = f.name.partition('.')
            if ext not in ('pmtiles', 'npz') or stem in overviews:
                continue
            rec = by_stem.get(stem)
            if rec is None:
                if f.stat().st_mtime < young:
                    out.append((f, f.stat().st_size, 'orphan'))
            elif layer in REPLACEABLE and ext == 'pmtiles' and rec.get('object') in live:
                obj = b.LIVE_TILES / 'objects' / f"{rec['object']}.pmtiles"
                if obj.is_file() and obj.stat().st_size == rec['objectBytes']:
                    out.append((f, f.stat().st_size, 'in store'))
    return out


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest='cmd', required=True)
    sub.add_parser('record').add_argument('release')
    sub.add_parser('prune').add_argument('--dry-run', action='store_true')
    args = ap.parse_args()
    con = sqlite3.connect(b.STATE / 'state.db')
    if args.cmd == 'record':
        for layer in publish.LAYERS:
            if (b.TILES / 'releases' / args.release / 'layers' / layer / 'cells.json').is_file():
                record_objects(con, layer, args.release)
        return
    state = json.loads((b.STATE / 'status.json').read_text()).get('state')
    if not (b.STATE / 'control/pause').exists() or state not in ('idle', 'paused'):
        raise SystemExit(f'worker is {state}; run ctl.sh pause and wait for it to stop before pruning')
    with b.publish_lock(wait=False):
        prune(con, args.dry_run)


def prune(con, dry_run):
    doomed = plan_prune(con)
    for reason in ('in store', 'orphan'):
        sel = [d for d in doomed if d[2] == reason]
        print(f'{reason}: {len(sel)} files, {sum(d[1] for d in sel) / 1e9:.1f} GB')
    if not dry_run:
        for f, _, _ in doomed:
            f.unlink()
        print('deleted')


if __name__ == '__main__':
    main()
