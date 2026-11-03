"""Offline tests for the elevation layer (synthetic DEMs; no network)."""
import io
import pathlib
import tempfile
import unittest
import numpy as np
import rasterio
from PIL import Image, features
from rasterio.transform import from_origin
from rasterio.warp import transform_bounds
import base as b
import cell
import elevation
import elevation_render as er

ORIGIN = (1748000.0, 5428000.0)  # NZTM, Wellington: inside z10 cell 1009/641


def dem(path, res, width, height, offset=(0.0, 0.0), sea_cols=0, level=0.0):
    """Float32 DEM: a smooth surface (the same function in every file) with optional no-data columns."""
    left, top = ORIGIN[0] + offset[0], ORIGIN[1] - offset[1]
    xs = left + (np.arange(width) + 0.5) * res
    ys = top - (np.arange(height) + 0.5) * res
    gx, gy = np.meshgrid(xs, ys)
    h = (400 + 300 * np.sin(gx / 700) * np.cos(gy / 900) + level).astype(np.float32)
    h[:, :sea_cols] = er.NODATA
    with rasterio.open(path, 'w', driver='GTiff', width=width, height=height, count=1, dtype='float32',
                       crs='EPSG:2193', transform=from_origin(left, top, res, res), nodata=er.NODATA,
                       tiled=True, blockxsize=256, blockysize=256) as d:
        d.write(h, 1)
    w, s, e, n = transform_bounds('EPSG:2193', 'EPSG:4326', left, top - height * res, left + width * res, top)
    return {'id': path.stem, 'sha256': b.sha256_file(path), 'bounds': [w, s, e, n]}


def plan_cell(t):
    # LiDAR sits 5 m above the base, so the composite shows which source each pixel came from.
    lidar = dem(t / 'lidar.tif', 4.0, 500, 500, offset=(1000.0, 1000.0), level=5.0)
    base = dem(t / 'base.tif', 8.0, 750, 750, sea_cols=100)
    c = {'x': 1009, 'y': 641, 'surveys': [
        {'id': 'lidar', 'priority': 9, 'level': -1, 'resolutionMetres': 4.0, 'items': [lidar]},
        {'id': 'base', 'priority': 0, 'level': -1, 'resolutionMetres': 8.0, 'items': [base]}]}
    return c, {lidar['sha256']: str(t / 'lidar.tif'), base['sha256']: str(t / 'base.tif')}


class Encoding(unittest.TestCase):
    def test_terrain_rgb_round_trips_within_half_a_step_and_marks_no_data(self):
        h = np.array([[-12.34, 0.0, 3724.0, np.nan]], np.float32)
        rgba = er.terrain_rgb(h)
        self.assertEqual(tuple(rgba[0, 3]), (1, 134, 160, 0), 'no data is the 0 m colour with alpha 0')
        back = er.decode_height(rgba)
        self.assertTrue(np.all(np.abs(back[0, :3] - h[0, :3]) <= er.INTERVAL / 2 + 1e-4))
        self.assertTrue(np.isnan(back[0, 3]))

    def test_webp_is_lossless_including_colour_under_alpha_0(self):
        rng = np.random.default_rng(3)
        h = (rng.random((512, 512)) * 2000).astype(np.float32)
        h[:, :40] = np.nan
        rgba = er.terrain_rgb(h)
        data = er.encode(rgba, 13)
        with Image.open(io.BytesIO(data)) as im:
            self.assertEqual(im.format, 'WEBP')
            self.assertTrue(np.array_equal(np.asarray(im.convert('RGBA')), rgba))


class Pixels(unittest.TestCase):
    def test_box_averages_valid_children_and_keeps_all_no_data_parents_empty(self):
        h = np.array([[1, 3, np.nan, np.nan], [5, 7, np.nan, 8]], np.float32)
        out = er.box(h)
        self.assertEqual(out[0, 0], 4.0)
        self.assertEqual(out[0, 1], 8.0, 'a coastal parent keeps its land height')
        self.assertTrue(np.isnan(er.box(np.full((2, 2), np.nan, np.float32))[0, 0]))

    def test_take_fills_only_gaps_left_by_higher_priority_sources(self):
        into = np.array([[1.0, np.nan]], np.float32)
        self.assertTrue(er.take(into, np.array([[9.0, 2.0]], np.float32), np.array([[True, True]])))
        self.assertEqual(into.tolist(), [[1.0, 2.0]])

    def test_pixels_reaching_past_a_survey_edge_are_not_valid(self):
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            item = dem(t / 'a.tif', 4.0, 300, 300, sea_cols=50)
            vrt = t / 'a.vrt'
            res = er.dem_vrt([str(t / 'a.tif')], -1, vrt)
            x, y = b.lonlat_to_tile(item['bounds'][0], item['bounds'][3], 13)
            with rasterio.open(vrt) as ds:
                h, valid = er.warp(ds, 13, x, y, 2, res, -41.3)
            left, _, _, top = b.tile_bounds(13, x, y)
            step = (b.tile_bounds(13, x, y)[2] - left) / b.TILE_PX
            from rasterio.warp import transform
            ys, xs = np.nonzero(valid)
            mx, my = left + (xs + 0.5) * step, top - (ys + 0.5) * step
            ex, _ = transform('EPSG:3857', 'EPSG:2193', mx.tolist(), my.tolist())
            # Every valid pixel's west edge (half a ground pixel west of its centre) lies inside the
            # valid source, east of the 50 no-data columns; 1 m allows for GDAL's overlap threshold.
            half = step * np.cos(np.radians(41.3)) / 2
            self.assertGreaterEqual(min(ex) - half, ORIGIN[0] + 50 * 4.0 - 1.0)
            self.assertLess(min(ex) - half, ORIGIN[0] + 50 * 4.0 + 2 * half, 'and the valid area reaches the edge')
            self.assertTrue(np.isnan(h[~valid]).all())


class Cells(unittest.TestCase):
    def test_golden_cell_bytes_match_the_render_version(self):
        # If either hash changes, elevation bytes changed: bump elevation.RENDER_VERSION and update both.
        # The overview is pinned too, because overview_key reuses a cached overview until the version changes.
        expected = {'dem-1': ('f022614ce6eb847fb88068e74e95670af61225266f3f5130810eea562b05e37b',
                              'fc741ca70f89af1d56a2dde4c465b80193f04573ec0704da98129d811bce139b')}
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            c, sources = plan_cell(t)
            rec = cell.build(c, sources, t / 'work', t / 'out', 2, cell.ELEVATION)
            self.assertTrue((t / 'out' / f"{rec['sha256']}.npz").exists(), 'overview input saved')
            with open(rec['path'], 'rb') as fh:
                self.assertEqual(fh.read(127)[99], 4, 'PMTiles tile type is WebP')
            ov = elevation.build_overview(cell.ELEVATION, [rec], t / 'out')
        self.assertEqual(rec['sourceIds'], ['lidar', 'base'])
        self.assertEqual(sorted(rec['perZoom'], key=int), ['10', '11', '12', '13'])
        self.assertEqual(sorted(ov[2], key=int), ['5', '6', '7', '8', '9'])
        if features.version('webp') != '1.6.0':
            self.skipTest('golden bytes are pinned to libwebp 1.6.0 (the tooling/maps lock)')
        self.assertEqual((rec['sha256'], ov[1]), expected[elevation.RENDER_VERSION])

    def test_key_covers_sources_levels_and_encoding(self):
        c = {'x': 1, 'y': 2, 'surveys': [{'id': 'a', 'priority': 3, 'level': 1, 'items': [{'sha256': 'f' * 64}]}]}
        k = cell.build_key(c, cell.ELEVATION)
        self.assertNotEqual(k, cell.build_key({**c, 'surveys': [{**c['surveys'][0], 'level': 0}]}, cell.ELEVATION))
        self.assertNotEqual(k, elevation.build_key(
            {**c, 'surveys': [{**c['surveys'][0], 'items': [{'sha256': 'e' * 64}]}]}, cell.ELEVATION))
        er.WEBP['method'] += 1
        try:
            self.assertNotEqual(k, cell.build_key(c, cell.ELEVATION))
        finally:
            er.WEBP['method'] -= 1


if __name__ == '__main__':
    unittest.main()
