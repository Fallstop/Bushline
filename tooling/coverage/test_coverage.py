"""Offline tests for the national coverage pipeline (no network, no source imagery)."""
import io
import pathlib
import struct
import tempfile
import unittest
import xml.etree.ElementTree as ET
from unittest import mock
import numpy as np
import base as b
import cell
import fetch
import golden
import plan
import render as r


def plan_cell(**over):
    s = {'id': 'a', 'priority': 5, 'minZoom': 12, 'maxZoom': 18, 'top': 18, 'level': -1,
         'items': [{'sha256': '0' * 64}]}
    s.update(over)
    return {'x': 4016, 'y': 2559, 'surveys': [s]}


class Ladder(unittest.TestCase):
    def test_nominal_zoom_never_exceeds_the_accepted_quarter_metre_step(self):
        self.assertEqual([b.nominal_max_zoom(m) for m in (0.075, 0.25, 0.3, 0.5, 0.75, 1, 2, 10)],
                         [18, 18, 17, 17, 16, 16, 15, 12])
        for res in (0.25, 0.3, 0.5, 1.0):
            z = b.nominal_max_zoom(res)
            self.assertLessEqual(res / b.ground_m_per_px(z, -47.3), 1.25, 'worst-case resample stays within 1.25x')

    def test_read_level_picks_the_coarsest_level_still_finer_than_target(self):
        self.assertEqual(plan.read_level(0.25, 18, -41.0), -1)
        self.assertEqual(plan.read_level(0.075, 18, -41.0), 0)  # 0.15 m ≤ 0.225 m < 0.3 m
        self.assertEqual(plan.read_level(0.075, 16, -41.0), 2)  # 0.6 m ≤ 0.9 m
        self.assertEqual(plan.read_level(0.3, 17, -41.0), -1)

    def test_basemaps_min_zoom_is_shifted_for_512_px_tiles(self):
        self.assertEqual(plan.active_range({'basemapsMinZoom': 14, 'resolutionMetres': 0.075}), (13, 18))
        self.assertEqual(plan.active_range({'basemapsMinZoom': 0, 'resolutionMetres': 0.3}), (12, 17))


class Composite(unittest.TestCase):
    def test_top_survey_claims_even_where_it_cannot_draw(self):
        alpha = np.zeros((4, 4), bool)
        alpha[:, :2] = True
        under = np.full((4, 4, 3), 50, np.uint8)
        out, drew = r.composite([('top', None, alpha), ('under', under, np.ones((4, 4), bool))])
        self.assertTrue((out[:, :2, 3] == 0).all(), 'claimed but undrawable pixels stay transparent')
        self.assertTrue((out[:, 2:, 3] == 255).all() and (out[:, 2:, :3] == 50).all())
        self.assertEqual(drew, ['under'])

    def test_box_average_is_exact_and_any_missing_child_hides_the_parent(self):
        rgb = np.arange(16 * 3, dtype=np.float32).reshape(4, 4, 3)
        alpha = np.ones((4, 4), bool)
        alpha[0, 0] = False
        out, a = r.box(rgb, alpha)
        self.assertEqual(out.shape, (2, 2, 3))
        np.testing.assert_allclose(out[1, 1], rgb[2:, 2:].reshape(-1, 3).mean(axis=0))
        self.assertEqual(a.tolist(), [[False, True], [True, True]])

    def test_upsampled_claims_are_masks_only(self):
        self.assertEqual(r.upsample_alpha(np.array([[True, False]]), 2).shape, (2, 4))


class Keys(unittest.TestCase):
    def test_build_key_changes_with_inputs_quality_and_layer_but_not_labels(self):
        base_key = cell.build_key(plan_cell())
        self.assertEqual(base_key, cell.build_key({**plan_cell(), 'label': 'renamed'}))
        self.assertNotEqual(base_key, cell.build_key(plan_cell(items=[{'sha256': '1' * 64}])))
        self.assertNotEqual(base_key, cell.build_key(plan_cell(level=0)))
        self.assertNotEqual(base_key, cell.build_key(plan_cell(), cell.SATELLITE))
        with mock.patch.dict(b.QUALITY_BY_ZOOM, {18: 40}):
            self.assertNotEqual(base_key, cell.build_key(plan_cell()))
        with mock.patch.object(cell, 'RENDER_VERSION', 'raster-x'):
            self.assertNotEqual(base_key, cell.build_key(plan_cell()))


class Golden(unittest.TestCase):
    # Synthetic two-survey cell. If this hash changes, rendered bytes changed: bump cell.RENDER_VERSION
    # (so existing cells rebuild) and update the hash in the same commit.
    EXPECTED = {'raster-1': '54a53fad344d8753156f07484cea5482a4a7fa7656ca9dabdbb8fa4a04cf1e09',
                'raster-2': 'a17d708e93a30129b14005b016ccd18ac8568d1418003e4ee4287655499d8407'}  # full-support alpha at mosaic edges and gaps

    def test_rendered_bytes_match_the_render_version(self):
        if 'aom [enc]:v3.12.1' not in cell._avif.codec_versions():
            self.skipTest('golden bytes are pinned to aom v3.12.1 (the tooling/maps lock)')
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            c, sources = golden.plan_cell(t)
            rec = cell.build(c, sources, t / 'work', t / 'out', 2)
        self.assertEqual(rec['sourceIds'], ['fine', 'coarse'])
        self.assertEqual(rec['sha256'], self.EXPECTED[cell.RENDER_VERSION])

    def test_quality_schedule_is_the_user_decision(self):
        self.assertEqual({z: b.QUALITY_BY_ZOOM[z] for z in range(12, 19)},
                         {12: 80, 13: 80, 14: 80, 15: 80, 16: 65, 17: 50, 18: 35})
        self.assertEqual(b.QUALITY_BY_ZOOM[11], 80)


class Tiff(unittest.TestCase):
    def test_parses_classic_tiff_ifd_chain_with_out_of_line_arrays(self):
        def ifd(entries, next_off, at):
            body = struct.pack('<H', len(entries))
            extra, extra_at = b'', at + 2 + 12 * len(entries) + 4
            for tag, values in entries:
                if len(values) == 1:
                    body += struct.pack('<HHII', tag, 4, 1, values[0])
                else:
                    body += struct.pack('<HHII', tag, 4, len(values), extra_at + len(extra))
                    extra += struct.pack(f'<{len(values)}I', *values)
            return body + struct.pack('<I', next_off) + extra
        first = ifd([(256, [1024]), (324, [5000, 6000]), (325, [10, 20])], 200, 8)
        second = ifd([(254, [1]), (256, [512]), (324, [4000]), (325, [30])], 0, 200)
        blob = io.BytesIO(b'II*\x00' + struct.pack('<I', 8) + first + b'\0' * (200 - 8 - len(first)) + second)
        ifds = fetch._ifds(lambda o, n: (blob.seek(o), blob.read(n))[1])
        self.assertEqual([d[256] for d in ifds], [[1024], [512]])
        self.assertEqual(ifds[0][324], [5000, 6000])
        self.assertEqual(ifds[1][254], [1])


class Sheets(unittest.TestCase):
    def test_sheet_grid_matches_linz_item_footprints(self):
        import stac
        self.assertEqual(stac.sheet_bounds('CG04'), (1084000, 4830000, 1108000.0, 4866000))  # STAC CG04
        # Bounds of the real COG (all 54 Abel Tasman COGs matched exactly on 2026-11-01).
        self.assertEqual(stac.sheet_bounds('BN25_5000_0804'), (1595200.0, 5485200.0, 1597600.0, 5488800.0))
        fine, parent = stac.sheet_bounds('BN25_1000_3616'), stac.sheet_bounds('BN25_5000_0804')
        self.assertEqual((fine[2] - fine[0], fine[3] - fine[1]), (480.0, 720.0))
        self.assertTrue(parent[0] <= fine[0] and fine[2] <= parent[2] and parent[1] <= fine[1] and fine[3] <= parent[3])
        self.assertIsNone(stac.sheet_bounds('CI04'))
        self.assertIsNone(stac.sheet_bounds('BP25_3000_0101'))


class Acquisition(unittest.TestCase):
    def test_failed_ranges_cancel_queued_work_and_wait_for_running_writers(self):
        import threading
        import time
        from concurrent.futures import ThreadPoolExecutor
        release, finished = threading.Event(), []

        def slow():
            release.wait(5)
            time.sleep(0.05)
            finished.append('slow')

        def boom():
            raise RuntimeError('range failed')
        with ThreadPoolExecutor(2) as pool:
            futures = [pool.submit(slow), pool.submit(boom), pool.submit(finished.append, 'queued')]
            threading.Timer(0.1, release.set).start()
            with self.assertRaises(RuntimeError):
                fetch.gather(futures)
            self.assertIn('slow', finished, 'a running writer must finish before its descriptor closes')

    def test_scratch_paths_are_content_addressed(self):
        import worker
        s = {'id': 'survey', 'level': -1}
        a = worker.source_path(s, {'id': 'BP25_5000_0101', 'sha256': 'a' * 64})
        self.assertNotEqual(a, worker.source_path(s, {'id': 'BP25_5000_0101', 'sha256': 'b' * 64}))


class Support(unittest.TestCase):
    def test_partially_supported_output_pixels_are_transparent(self):
        import rasterio
        from rasterio.transform import from_origin
        z, x, y = 16, 64289, 40940
        left, bottom, right, top = b.tile_bounds(z, x, y)
        step = (right - left) / 1024  # source at twice the output resolution
        data = np.full((4, 1024, 1024), 200, np.uint8)
        data[3] = 255
        data[3, :, 0] = 0  # first source column missing: output column 0 has only half support
        with tempfile.TemporaryDirectory() as t:
            path = pathlib.Path(t) / 'src.tif'
            with rasterio.open(path, 'w', driver='GTiff', width=1024, height=1024, count=4, dtype='uint8',
                               crs='EPSG:3857', transform=from_origin(left, top, step, step)) as d:
                d.write(data)
            with rasterio.open(path) as d:
                out = r.warp(d, z, x, y, 1, 0.01, -41.0)
        self.assertTrue((out[:, 0, 3] == 0).all(), 'half-supported pixels must not be opaque')
        self.assertTrue((out[:, 1:, 3] == 255).all())
        self.assertTrue((out[:, 0, :3] == 0).all())


class PixelGrid(unittest.TestCase):
    def mosaic(self, t, shift):
        import rasterio
        from rasterio.transform import from_origin
        paths = []
        for i, (left, top) in enumerate(((1928320.0, 5616960.0), (1928330.0, 5616960.0 + shift))):
            paths.append(t / f'{i}.tif')
            with rasterio.open(paths[-1], 'w', driver='GTiff', width=100, height=100, count=4, dtype='uint8',
                               crs='EPSG:2193', transform=from_origin(left, top, 0.1, 0.1)) as d:
                d.write(np.full((4, 100, 100), 200, dtype=np.uint8))
        return r.survey_vrt(paths, -1, t / 'm.vrt')

    def test_survey_origin_jitter_snaps_but_a_real_offset_is_refused(self):
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            self.assertEqual(self.mosaic(t, 0.00025), 0.1)  # measured: Hawke's Bay 2024-25
            rects = {(e.get('xOff'), e.get('yOff')) for e in ET.parse(t / 'm.vrt').iter('DstRect')}
            self.assertEqual(rects, {(str(r.PAD), str(r.PAD)), (str(100 + r.PAD), str(r.PAD))})
            self.mosaic(t, 0.0009)
            for shift in (0.0011, 0.03):
                with self.assertRaises(RuntimeError):
                    self.mosaic(t, shift)


class Edges(unittest.TestCase):
    def test_opaque_pixels_lie_wholly_inside_the_source_mosaic(self):
        import rasterio
        from rasterio.warp import transform
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            item = golden.raster(t / 'edge.tif', 0.1, 600, 400, 3)
            with rasterio.open(t / 'edge.tif') as d:
                bounds = d.bounds
            res = r.survey_vrt([t / 'edge.tif'], -1, t / 'edge.vrt')
            lon, lat = (item['bounds'][0] + item['bounds'][2]) / 2, (item['bounds'][1] + item['bounds'][3]) / 2
            x, y = b.lonlat_to_tile(lon, lat, 17)
            with rasterio.open(t / 'edge.vrt', OVERVIEW_LEVEL='NONE') as ds:
                out = r.warp(ds, 17, x, y, 1, res, lat)
        rows, cols = np.nonzero(out[:, :, 3])
        self.assertGreater(len(rows), 1000)
        left, _, right, top = b.tile_bounds(17, x, y)
        step = (right - left) / b.TILE_PX
        for dx, dy in ((0, 0), (1, 0), (0, 1), (1, 1)):  # every corner of every opaque pixel
            ex, ny = transform('EPSG:3857', 'EPSG:2193', left + (cols + dx) * step, top - (rows + dy) * step)
            ex, ny = np.array(ex), np.array(ny)
            inside = (ex >= bounds.left + 600 * 0.1 / 8) & (ex <= bounds.right) & (ny >= bounds.bottom) & (ny <= bounds.top)
            self.assertTrue(inside.all(), 'an opaque pixel overhangs the source or its missing strip')


class LowTop(unittest.TestCase):
    def test_survey_visible_only_below_the_block_zoom_renders_without_error(self):
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            c, sources = golden.plan_cell(t)
            c['surveys'][1].update(top=12, maxZoom=17)  # coarse survey hidden from z13 up
            rec = cell.build(c, sources, t / 'work', t / 'out', 2)
        self.assertGreater(rec['tiles'], 0)


class Publish(unittest.TestCase):
    def test_publishes_exactly_the_planned_builds(self):
        import json as j
        import sqlite3
        import publish
        con = sqlite3.connect(':memory:')
        con.execute('CREATE TABLE cells(key, layer, x, y, plan, sha256, bytes, record, finished)')
        rows = [('empty', None, '2026-11-01'), ('full', 'a' * 64, '2026-11-02'), ('other', 'b' * 64, '2026-11-03')]
        for key, sha, at in rows:
            rec = {'x': 1, 'y': 2, 'sourceIds': ['s'] if sha else [], **({'sha256': sha} if sha else {})}
            con.execute('INSERT INTO cells VALUES (?,?,1,2,?,?,1,?,?)', (key, 'aerial', 'p', sha, j.dumps(rec), at))
        self.assertEqual(publish.select(con, {(1, 2): 'empty'}), {}, 'a restored empty plan retires newer imagery')
        self.assertEqual(publish.select(con, {(1, 2): 'full'})[(1, 2)]['sha256'], 'a' * 64, 'not the newest build')
        self.assertEqual(publish.select(con, {(1, 2): 'unbuilt'}), {})


class Pinning(unittest.TestCase):
    def test_sparse_reads_need_a_matching_multihash_and_version(self):
        item = {'id': 'X', 'url': 'https://example.invalid/x.tiff', 'sha256': 'c' * 64}

        def check(multihash, version):
            with mock.patch.object(fetch, 'head', return_value=(10, '"e"', version, multihash, None)):
                return fetch.pinned(item, True)
        self.assertTrue(check('1220' + 'c' * 64, 'v1')[2].endswith('?versionId=v1'))
        for bad in [(None, 'v1'), ('1220' + 'c' * 64, None)]:
            with self.assertRaises(fetch.Unverifiable):  # caller falls back to a verified whole file
                check(*bad)
        with self.assertRaises(RuntimeError):
            check('1220' + 'd' * 64, 'v1')

    def test_low_top_surveys_read_a_level_fine_enough_for_the_block_zoom(self):
        from shapely.geometry import box as poly
        x, y = 4016, 2559
        w, s, e, n = b.tile_lonlat_bounds(12, x, y)
        everywhere = poly(w - 0.1, s - 0.1, e + 0.1, n + 0.1)
        rural = {'id': 'rural', 'priority': 1, 'basemapsMinZoom': 0, 'resolutionMetres': 0.3, 'bbox': list(everywhere.bounds)}
        urban = {'id': 'urban', 'priority': 9, 'basemapsMinZoom': 14, 'resolutionMetres': 0.075, 'bbox': list(everywhere.bounds)}
        item = {'id': 'I', 'url': 'u', 'sha256': 'f' * 64, 'geometry': everywhere}
        areas = {'rural': everywhere, 'urban': everywhere.buffer(0.05)}  # urban fully covers rural
        with mock.patch.object(plan.stac, 'capture_area', side_effect=lambda sv: areas[sv['id']]), \
                mock.patch.object(plan.stac, 'items', return_value=[item]):
            got = {sv['id']: sv for sv in plan.plan_cell(x, y, {'tier': 0}, [rural, urban])['surveys']}
        self.assertEqual(got['rural']['top'], 12, 'hidden from z13 by the urban survey')
        self.assertEqual(got['rural']['level'], plan.read_level(0.3, cell.AERIAL.block_zoom, s))
        self.assertLess(got['rural']['level'], plan.read_level(0.3, 12, s), 'not the coarse z12 level')


class Budget(unittest.TestCase):
    def test_over_budget_prefetch_never_blocks_the_current_cells_downloads(self):
        import sqlite3
        import worker
        con = sqlite3.connect(':memory:')
        con.execute('CREATE TABLE seeds(key, sha256)')
        survey = {'id': 's', 'level': -1, 'items': [{'id': 'A', 'sha256': 'a' * 64}]}
        ahead = {'id': 's', 'level': -1, 'items': [{'id': 'B', 'sha256': 'b' * 64}]}
        with tempfile.TemporaryDirectory() as t, \
                mock.patch.object(worker, 'SCRATCH', pathlib.Path(t)), mock.patch.object(worker, 'DOWNLOADS', 1), \
                mock.patch.object(worker, 'scratch_bytes', return_value=10 ** 15), \
                mock.patch.object(worker, 'guard'), mock.patch.object(worker, 'write_status'), \
                mock.patch.object(worker, 'log'), \
                mock.patch.object(worker.fetch, 'whole', side_effect=lambda item, dest: (
                    dest.parent.mkdir(parents=True, exist_ok=True), dest.write_bytes(b'x'), dest)[2]):
            src = worker.Sources(con)
            prefetch = src.request({'surveys': [ahead]})
            with self.assertRaises(worker.Deferred):
                prefetch['b' * 64].result(timeout=5)
            current = src.request({'surveys': [survey]}, current=True)
            self.assertTrue(str(current['a' * 64].result(timeout=5)).endswith('.tiff'))
            src.pool.shutdown()


class SharedFallback(unittest.TestCase):
    def test_concurrent_whole_file_requests_for_one_destination_run_once(self):
        import threading
        calls, gate = [], threading.Barrier(2)

        def fake(item, dest):
            calls.append(dest)
            if dest.exists():
                return dest
            dest.write_bytes(b'ok')
            return dest
        with tempfile.TemporaryDirectory() as t, mock.patch.object(fetch, '_whole', side_effect=fake):
            dest = pathlib.Path(t) / 'x.tiff'
            out = []
            threads = [threading.Thread(target=lambda: (gate.wait(), out.append(fetch.whole({}, dest)))) for _ in range(2)]
            [th.start() for th in threads]
            [th.join() for th in threads]
        self.assertEqual(out, [dest, dest])
        self.assertEqual(len(calls), 2)  # serialised: the second call sees the finished file


class Eviction(unittest.TestCase):
    def test_whole_file_fallbacks_of_sparse_items_survive_while_needed(self):
        import worker
        with tempfile.TemporaryDirectory() as t, mock.patch.object(worker, 'SCRATCH', pathlib.Path(t)):
            s = {'id': 'urban', 'level': 0, 'items': [{'id': 'BP25_1000_0101', 'sha256': 'e' * 64}]}
            fallback = worker.source_path({**s, 'level': -1}, s['items'][0])
            orphan = pathlib.Path(t) / 'urban' / 'gone.tiff'
            fallback.parent.mkdir(parents=True)
            for p in (fallback, fallback.with_name(fallback.name + '.part'), orphan):
                p.write_bytes(b'x')
            worker.evict([{'surveys': [s]}])
            self.assertTrue(fallback.exists() and fallback.with_name(fallback.name + '.part').exists())
            self.assertFalse(orphan.exists())


class Order(unittest.TestCase):
    def test_hilbert_visits_every_cell_once_with_unit_steps(self):
        pts = sorted((b.hilbert(x, y, 4), (x, y)) for x in range(16) for y in range(16))
        self.assertEqual(len({d for d, _ in pts}), 256)
        self.assertTrue(all(abs(p[1][0] - q[1][0]) + abs(p[1][1] - q[1][1]) == 1 for p, q in zip(pts, pts[1:])))


if __name__ == '__main__':
    unittest.main()
