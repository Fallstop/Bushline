"""Offline tests for storing aerial once: PMTiles directory reading, cell_file fallback and prune decisions."""
import json
import os
import pathlib
import random
import sqlite3
import tempfile
import time
import unittest
from unittest import mock
from pmtiles.tile import Compression, TileType, tileid_to_zxy, zxy_to_tileid
from pmtiles.writer import Writer
import base as b
import pmdir
import prune_cells
import worker


def archive(path, tiles):
    with open(path, 'wb') as f:
        w = Writer(f)
        for (z, x, y), data in sorted(tiles.items(), key=lambda t: zxy_to_tileid(*t[0])):
            w.write_tile(zxy_to_tileid(z, x, y), data)
        w.finalize({'tile_type': TileType.WEBP, 'tile_compression': Compression.NONE, 'min_zoom': 12, 'max_zoom': 13,
                    'min_lon_e7': 0, 'min_lat_e7': 0, 'max_lon_e7': 0, 'max_lat_e7': 0, 'center_zoom': 12,
                    'center_lon_e7': 0, 'center_lat_e7': 0}, {})


class Directory(unittest.TestCase):
    def test_tile_ids_round_trip_like_the_pmtiles_library(self):
        random.seed(1)
        for _ in range(500):
            z = random.randrange(0, 19)
            tid = zxy_to_tileid(z, random.randrange(1 << z), random.randrange(1 << z))
            self.assertEqual(pmdir.zxy(tid), tileid_to_zxy(tid))

    def test_reads_tiles_and_signature_ignores_layout(self):
        tiles = {(12, 4016, 2559): b'a' * 10, (13, 8032, 5118): b'b' * 20, (13, 8033, 5118): b'b' * 20}
        with tempfile.TemporaryDirectory() as d:
            archive(f'{d}/a.pmtiles', tiles)
            got = {pmdir.zxy(t)[0:]: data for _, t, data in pmdir.tiles(f'{d}/a.pmtiles')}
            self.assertEqual(got, tiles)
            self.assertEqual([z for z, _, _ in pmdir.tiles(f'{d}/a.pmtiles', 12)], [12])
            sig = pmdir.signature(f'{d}/a.pmtiles')
            self.assertEqual(sorted(sig.values()), [10, 20, 20])


class Fallback(unittest.TestCase):
    def test_build_file_then_store_object_then_nothing(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(b, 'LIVE_TILES', pathlib.Path(d) / 'tiles'):
            (b.LIVE_TILES / 'objects').mkdir(parents=True)
            build = pathlib.Path(d) / 'cell.pmtiles'
            build.write_bytes(b'x' * 5)
            (b.LIVE_TILES / 'objects' / 'o.pmtiles').write_bytes(b'y' * 7)
            rec = {'path': str(build), 'bytes': 5, 'object': 'o', 'objectBytes': 7}
            self.assertEqual(b.cell_file(rec), build)
            build.unlink()
            self.assertEqual(b.cell_file(rec), b.LIVE_TILES / 'objects' / 'o.pmtiles')
            self.assertIsNone(b.cell_file({**rec, 'objectBytes': 8}), 'a truncated object is not the cell')
            self.assertIsNone(b.cell_file({'path': str(build), 'bytes': 5}))


class Prune(unittest.TestCase):
    def test_only_verified_live_aerial_builds_and_orphans_go(self):
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            with mock.patch.object(b, 'STATE', root / 'state'), mock.patch.object(b, 'LIVE_TILES', root / 'tiles'):
                for p in ('state/cells/aerial', 'state/cells/topo50', 'tiles/objects', 'tiles/releases/r1/layers/aerial'):
                    (root / p).mkdir(parents=True)
                (b.LIVE_TILES / 'current.json').write_text(json.dumps({'release': 'r1', 'retained': []}))
                (b.LIVE_TILES / 'releases/r1/layers/aerial.json').write_text('{}')
                (b.LIVE_TILES / 'releases/r1/layers/aerial/cells.json').write_text(json.dumps({'cells': [{'sha256': 'live'}]}))
                (b.LIVE_TILES / 'objects/live.pmtiles').write_bytes(b'o' * 4)
                con = sqlite3.connect(':memory:')
                con.execute('CREATE TABLE cells(key TEXT, layer TEXT, record TEXT)')
                con.execute('CREATE TABLE overviews(layer TEXT, sha256 TEXT)')
                cells = b.STATE / 'cells'
                rows = {'k1': ('aerial', {'sha256': 'stored', 'object': 'live', 'objectBytes': 4}),
                        'k2': ('aerial', {'sha256': 'unpublished'}),
                        'k3': ('aerial', {'sha256': 'stale', 'object': 'gone', 'objectBytes': 4}),
                        'k4': ('topo50', {'sha256': 'topo', 'object': 'live', 'objectBytes': 4})}
                for key, (layer, rec) in rows.items():
                    con.execute('INSERT INTO cells VALUES (?,?,?)', (key, layer, json.dumps(rec)))
                    (cells / layer / f"{rec['sha256']}.pmtiles").write_bytes(b'c')
                (cells / 'topo50/topo.npz').write_bytes(b'n')
                for stem in ('orphan', 'ov'):
                    (cells / 'topo50' / f'{stem}.pmtiles').write_bytes(b'c')
                (cells / 'topo50/orphan.npz').write_bytes(b'n')
                (cells / 'aerial/fresh.pmtiles').write_bytes(b'c')  # a cell that may have just finished
                old = time.time() - 2 * prune_cells.SETTLE_S
                for f in cells.rglob('*'):
                    if f.name != 'fresh.pmtiles':
                        os.utime(f, (old, old))
                con.execute("INSERT INTO overviews VALUES ('topo50', 'ov')")
                planned = {'aerial': {(1, 1): 'k1', (1, 2): 'k2', (1, 3): 'k3'}, 'topo50': {(2, 2): 'k4'}}
                with mock.patch.object(prune_cells.publish, 'planned_cells', side_effect=lambda layer: planned.get(layer, {})):
                    doomed = {(f.parent.name, f.name): why for f, _, why in prune_cells.plan_prune(con)}
        self.assertEqual(doomed, {('aerial', 'stored.pmtiles'): 'in store', ('topo50', 'orphan.pmtiles'): 'orphan',
                                  ('topo50', 'orphan.npz'): 'orphan'})



class Record(unittest.TestCase):
    def test_only_live_aerial_objects_are_recorded(self):
        tiles = {(12, 4016, 2559): b'a' * 10}
        with tempfile.TemporaryDirectory() as d:
            root = pathlib.Path(d)
            live, trial = root / 'live', root / 'trial'
            for store in (live, trial):
                (store / 'objects').mkdir(parents=True)
                for layer in ('aerial', 'topo50'):
                    (store / 'releases/r2/layers' / layer).mkdir(parents=True)
            build = root / 'build.pmtiles'
            archive(build, tiles)
            for name in ('in-live', 'only-trial'):
                archive(trial / 'objects' / f'{name}.pmtiles', tiles)
            archive(live / 'objects/in-live.pmtiles', tiles)
            rec = {'sha256': 's', 'path': str(build), 'bytes': build.stat().st_size}
            con = sqlite3.connect(':memory:')
            con.execute('CREATE TABLE cells(key TEXT, layer TEXT, record TEXT)')
            for key in ('a1', 'a2', 't1'):
                con.execute('INSERT INTO cells VALUES (?,?,?)', (key, 'x', json.dumps(rec)))
            def index(layer, cells):
                (trial / 'releases/r2/layers' / layer / 'cells.json').write_text(json.dumps({'cells': cells}))
            index('aerial', [{'x': 1, 'y': 1, 'sha256': 'in-live', 'bytes': 1}, {'x': 1, 'y': 2, 'sha256': 'only-trial', 'bytes': 1}])
            index('topo50', [{'x': 2, 'y': 2, 'sha256': 'in-live', 'bytes': 1}])
            planned = {'aerial': {(1, 1): 'a1', (1, 2): 'a2'}, 'topo50': {(2, 2): 't1'}}
            with mock.patch.object(b, 'TILES', trial), mock.patch.object(b, 'LIVE_TILES', live), \
                    mock.patch.object(prune_cells.publish, 'planned_cells', side_effect=lambda layer: planned[layer]):
                for layer in planned:
                    prune_cells.record_objects(con, layer, 'r2')
            got = {k: json.loads(r).get('object') for k, r in con.execute('SELECT key, record FROM cells')}
        self.assertEqual(got, {'a1': 'in-live', 'a2': None, 't1': None})


class Winners(unittest.TestCase):
    def test_worker_builds_exactly_the_cells_publish_would_choose(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(b, 'STATE', pathlib.Path(d)), \
                mock.patch.object(worker.cell, 'build_key', side_effect=lambda c, spec=None: c['k']), \
                mock.patch.object(prune_cells.publish.cell, 'build_key', side_effect=lambda c, spec=None: c['k']):
            (b.STATE / 'plans').mkdir(); (b.STATE / 'control').mkdir()
            plans = {'tier': [{'x': 1, 'y': 1, 'k': 'old'}, {'x': 1, 'y': 2, 'k': 'kept'}], 'extra': [{'x': 1, 'y': 1, 'k': 'new'}]}
            for name, cells in plans.items():
                (b.STATE / 'plans' / f'{name}.json').write_text(json.dumps({'layer': 'aerial', 'cells': cells}))
            (b.STATE / 'control/queue').write_text('tier\nextra\n')
            win = worker.winners(['tier', 'extra'])
            self.assertEqual(win, {('aerial', 1, 1): 'new', ('aerial', 1, 2): 'kept'})
            self.assertEqual({(x, y): k for (_, x, y), k in win.items()}, prune_cells.publish.planned_cells('aerial'))


if __name__ == '__main__':
    unittest.main()
