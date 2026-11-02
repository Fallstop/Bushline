"""Offline tests for the national Topo50 layer (synthetic sheets; no network)."""
import io
import json
import pathlib
import tempfile
import unittest
from unittest import mock
import numpy as np
from PIL import Image
from shapely.geometry import Polygon, box as poly
import base as b
import cell
import golden
import render as r
import stac
import topo50
import topo50_render as tr


def ring(code):
    return [list(p) for p in poly(*stac.sheet_bounds(code)).exterior.coords]


class Claims(unittest.TestCase):
    def test_home_sheets_win_over_extensions_and_claims_partition_the_union(self):
        bm, bn = stac.sheet_bounds('BM25'), stac.sheet_bounds('BN25')
        ext = [list(p) for p in poly(bm[0], bn[3] - 12000, bm[2], bm[3]).exterior.coords]  # BM25 + 12 km of BN25
        sheets = [{'code': 'BN25', 'footprintNztm': ring('BN25')}, {'code': 'BM25ptBN25', 'footprintNztm': ext}]
        got = topo50.claims(sheets)
        self.assertTrue(got['BN25'].equals(poly(*bn)), 'the regular sheet keeps its whole square')
        self.assertTrue(got['BM25ptBN25'].equals(poly(*bm)), 'the extension loses the overlap')
        self.assertEqual(got['BN25'].intersection(got['BM25ptBN25']).area, 0)
        self.assertEqual(got['BN25'].union(got['BM25ptBN25']).area, Polygon(ext).union(poly(*bn)).area)

    def test_home_squares_come_from_the_code_before_pt(self):
        self.assertEqual(len(topo50.home_squares('CJ07CK07')), 2)
        self.assertTrue(topo50.home_squares('AZ36ptsAZ35BA35BA36')[0].equals(poly(*stac.sheet_bounds('AZ36'))))


class Rendering(unittest.TestCase):
    def test_sheet_joins_are_seamless_frame_free_and_opaque_only_inside_the_union(self):
        with tempfile.TemporaryDirectory() as t:
            c, sources = golden.topo_plan_cell(pathlib.Path(t))
            sheets = [(code, f.wkt, cl.wkt, sources[s['items'][0]['sha256']])
                      for (code, f, cl), s in zip(topo50.shapes(c), c['surveys'])]
            (bx, by), tiles, stats, drew, (rgb, alpha), holes, _ = tr.block_job((cell.TOPO50, (4036, 2564), sheets))
        self.assertEqual(drew, {'AA01', 'AA02', 'AA03ptAA02'})
        self.assertEqual(holes, 0)
        self.assertEqual(sorted(z for z, _, _ in tiles), [12, 13, 13])
        union = poly(*golden.TOPO_ORIGIN, golden.TOPO_ORIGIN[0] + 2400, golden.TOPO_ORIGIN[1] - 1800)
        union = union.union(poly(golden.TOPO_ORIGIN[0] + 1800, golden.TOPO_ORIGIN[1] - 2600,
                                 golden.TOPO_ORIGIN[0] + 2400, golden.TOPO_ORIGIN[1] - 1200))
        left, _, _, top = b.tile_bounds(12, bx, by)
        step = (b.tile_bounds(12, bx, by)[2] - left) / b.TILE_PX
        from affine import Affine
        expect = tr.full_support(union, Affine(step, 0, left, 0, -step, top), b.TILE_PX)
        self.assertTrue(np.array_equal(alpha, expect), 'opaque exactly where wholly inside the union')
        from rasterio.warp import transform
        rows, cols = np.nonzero(alpha)
        ex, ey = transform('EPSG:3857', 'EPSG:2193', left + (cols + 0.5) * step, top - (rows + 0.5) * step)
        err = np.abs(rgb[rows, cols].T - np.stack(golden.ground(np.array(ex), np.array(ey))))
        self.assertLess(err.max(), 8, 'colour continues across joins (only the replaced neat line deviates)')
        self.assertGreater(rgb[rows, cols, 0].min(), 95, 'no neat-line colour (red 0) survives')
        self.assertTrue((r.composite([('t', rgb, alpha)])[0][~alpha] == 0).all(), 'black under alpha 0')

    def test_golden_cell_bytes_match_the_render_version(self):
        # If this hash changes, Topo50 bytes changed: bump topo50.RENDER_VERSION and update the hash.
        expected = {'topo50-1': 'd1db3bea95b8f2075e030700700352f1a93bb9291b1b0d6398f81f3969d16267',
                    'topo50-2': '8fb8ad087f57249e6278bc874674fa9c151ebd04f4a3f26799bb16ebf36095f8'}  # 4:2:0
        if 'aom [enc]:v3.12.1' not in cell._avif.codec_versions():
            self.skipTest('golden bytes are pinned to aom v3.12.1 (the tooling/maps lock)')
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            c, sources = golden.topo_plan_cell(t)
            rec = cell.build(c, sources, t / 'work', t / 'out', 2, cell.TOPO50)
            self.assertTrue((t / 'out' / f"{rec['sha256']}.npz").exists(), 'overview input saved')
        self.assertEqual((rec['sourceIds'], rec['holesPx']), (['AA01', 'AA02', 'AA03ptAA02'], 0))
        self.assertEqual(sorted(rec['perZoom']), ['10', '11', '12', '13'])
        self.assertEqual(rec['sha256'], expected[topo50.RENDER_VERSION])


class Encoding(unittest.TestCase):
    def test_tiles_are_q75_420_and_alpha_only_where_needed(self):
        self.assertEqual({k: topo50.OPTIONS[k] for k in ('quality', 'subsampling', 'speed', 'max_threads', 'range')},
                         {'quality': 75, 'subsampling': '4:2:0', 'speed': 8, 'max_threads': 1, 'range': 'full'})
        rgba = np.zeros((512, 512, 4), np.uint8)
        rgba[..., 0] = np.arange(512)[None] // 2
        rgba[..., 3] = 255
        opaque = topo50.encode(rgba, 13)
        self.assertEqual(topo50.av1c(opaque), (0, 1, 1), 'AV1 profile 0, 4:2:0 (what Android 16 decodes)')
        with Image.open(io.BytesIO(opaque)) as im:
            self.assertEqual(im.mode, 'RGB')
        rgba[:, :10] = 0
        with Image.open(io.BytesIO(topo50.encode(rgba, 13))) as im:
            self.assertEqual(im.mode, 'RGBA')
            self.assertTrue((np.asarray(im)[:, :10, 3] == 0).all())


class Keys(unittest.TestCase):
    def cell(self, **over):
        s = {'id': 'BQ31', 'level': -1, 'edition': 'v2-04', 'footprint': poly(0, 0, 1, 1).wkt,
             'claim': poly(0, 0, 1, 1).wkt, 'items': [{'sha256': 'a' * 64}]}
        s.update(over)
        other = {**s, 'id': 'BQ32', 'items': [{'sha256': 'b' * 64}]}
        return {'x': 1009, 'y': 641, 'surveys': [s, other]}

    def test_key_covers_sheets_claims_and_encoding_but_not_order(self):
        k = cell.build_key(self.cell(), cell.TOPO50)
        c = self.cell()
        self.assertEqual(k, cell.build_key({**c, 'surveys': c['surveys'][::-1], 'label': 'x'}, cell.TOPO50))
        self.assertNotEqual(k, cell.build_key(self.cell(items=[{'sha256': 'c' * 64}]), cell.TOPO50))
        self.assertNotEqual(k, cell.build_key(self.cell(claim=poly(0, 0, 1, 0.5).wkt), cell.TOPO50))
        with mock.patch.dict(topo50.OPTIONS, quality=80):
            self.assertNotEqual(k, cell.build_key(self.cell(), cell.TOPO50))
        with mock.patch.object(topo50, 'RENDER_VERSION', 'topo50-x'):
            self.assertNotEqual(k, cell.build_key(self.cell(), cell.TOPO50))


class Lock(unittest.TestCase):
    def test_footprints_are_whole_metre_grid_aligned_rings(self):
        import topo50_lock
        ll = stac.lonlat(stac.sheet_bounds('BQ31'))
        corners = [(1732000, 5406000), (1756000, 5406000), (1756000, 5442000), (1732000, 5442000), (1732000, 5406000)]
        from rasterio.warp import transform
        lon, lat = transform('EPSG:2193', 'EPSG:4326', *zip(*corners))
        entry = {'code': 'BQ31', 'geodata': {'type': 'MultiPolygon', 'coordinates': [[list(map(list, zip(lon, lat)))]]}}
        self.assertEqual(topo50_lock.footprint(entry), [list(c) for c in corners])
        self.assertGreater(ll.area, 0)

    def test_committed_lock_publishes_within_the_layer_size_limit(self):
        import publish
        locks = sorted(b.LOCKS.glob('topo50-*.json'))
        if not locks:
            self.skipTest('no Topo50 lock committed yet')
        lock = json.loads(locks[-1].read_text())
        self.assertNotIn('CI01', {s['code'] for s in lock['sheets']}, 'Chatham Islands are excluded')
        import shapely
        owned = topo50.claims(lock['sheets'])
        feet = {s['code']: Polygon(s['footprintNztm']) for s in lock['sheets']}
        self.assertEqual(sum(g.area for g in owned.values()), shapely.union_all(list(feet.values())).area)
        self.assertTrue(all(g.difference(feet[c]).area == 0 for c, g in owned.items()))
        digest = b.sha256_file(locks[-1])
        rec = {'x': 0, 'y': 0, 'lock': locks[-1].stem, 'lockSha256': digest,
               'sourceIds': [s['code'] for s in lock['sheets']]}
        sources = publish.sheet_sources([rec])
        self.assertEqual(len(sources), len(lock['sheets']))
        self.assertTrue(all(s['edition'].startswith('v') for s in sources))
        layer = {'attribution': publish.TOPO50_ATTRIBUTION, 'bushline': {'sources': sources,
                 'encoding': publish.encoding('topo50', cell.TOPO50)}}
        size = len(json.dumps(layer, separators=(',', ':'), ensure_ascii=False).encode())
        self.assertLess(size, 240 * 1024, 'leaves room for the rest of the layer JSON under 256 KiB')

    def test_a_partial_from_another_etag_is_discarded_not_resumed(self):
        import topo50_lock
        new = b'NEW!new!'
        sheet = {'file': 'AA01_GeoTifv1-00.tif', 'etag': '"new"', 'bytes': len(new)}

        def serve(req, timeout):
            start = int(req.get_header('Range').split('=')[1].rstrip('-'))
            resp = io.BytesIO(new[start:])
            resp.status = 206
            resp.__enter__ = lambda: resp
            return mock.MagicMock(__enter__=lambda _: resp, __exit__=lambda *a: None)

        with tempfile.TemporaryDirectory() as d, mock.patch.object(topo50_lock, 'SRC', pathlib.Path(d)), \
                mock.patch('urllib.request.urlopen', serve):
            (pathlib.Path(d) / (sheet['file'] + '.part')).write_bytes(b'OLD!')
            digest = topo50_lock.download(sheet)
            self.assertEqual((pathlib.Path(d) / sheet['file']).read_bytes(), new)
            self.assertEqual(digest, b.sha256(new))
            # A partial started for the same ETag is resumed.
            (pathlib.Path(d) / sheet['file']).unlink()
            (pathlib.Path(d) / (sheet['file'] + '.json')).unlink()
            (pathlib.Path(d) / (sheet['file'] + '.part')).write_bytes(new[:4])
            (pathlib.Path(d) / (sheet['file'] + '.part.etag')).write_text('"new"')
            self.assertEqual(topo50_lock.download(sheet), b.sha256(new))
    def test_a_layer_spanning_two_locks_publishes_unless_a_shared_sheet_differs(self):
        import publish
        sheet = lambda code, sha: {'code': code, 'title': code, 'edition': 'v1-00', 'url': f'u/{code}',
                                   'lastModified': 't', 'sha256': sha}
        common = {'licensor': 'LINZ', 'licence': 'CC BY 4.0', 'licenceUrl': 'l'}
        with tempfile.TemporaryDirectory() as d, mock.patch.object(b, 'LOCKS', pathlib.Path(d)):
            def lock(name, *sheets):
                path = pathlib.Path(d) / f'{name}.json'
                path.write_text(json.dumps({**common, 'sheets': list(sheets)}))
                return b.sha256_file(path)
            old = lock('topo50-old', sheet('AA01', 'a'), sheet('AA02', 'b'))
            new = lock('topo50-new', sheet('AA01', 'a'), sheet('AA02', 'c'))
            kept = {'x': 0, 'y': 0, 'lock': 'topo50-old', 'lockSha256': old, 'sourceIds': ['AA01']}
            rebuilt = {'x': 1, 'y': 0, 'lock': 'topo50-new', 'lockSha256': new, 'sourceIds': ['AA01', 'AA02']}
            got = publish.sheet_sources([kept, rebuilt])
            self.assertEqual([(s['id'], s['sha256']) for s in got], [('AA01', 'a'), ('AA02', 'c')])
            stale = {'x': 2, 'y': 0, 'lock': 'topo50-old', 'lockSha256': old, 'sourceIds': ['AA02']}
            with self.assertRaises(SystemExit):
                publish.sheet_sources([kept, rebuilt, stale])

if __name__ == '__main__':
    unittest.main()
