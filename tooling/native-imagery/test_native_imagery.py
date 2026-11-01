"""Offline regression tests for the native imagery pack tooling (no source reads needed)."""
import io
import tempfile
import unittest
from pathlib import Path
import numpy as np
from pmtiles.reader import MemorySource, Reader, all_tiles
from pmtiles.tile import TileType
import build
import common as c
import pmtiles_out
import registration as reg
import render
import sources


class TileMath(unittest.TestCase):
    def test_lonlat_tile_and_mercator_round_trip(self):
        for lon, lat in [(173.0577, -40.9569), (173.04, -40.968), (173.07, -40.945)]:
            z, x, y = (18, *c.lonlat_to_tile(lon, lat, 18))
            left, bottom, right, top = c.tile_bounds(z, x, y)
            mx, my = c.lonlat_to_merc(lon, lat)
            self.assertTrue(left <= mx < right and bottom < my <= top)
            back = c.merc_to_lonlat(mx, my)
            self.assertAlmostEqual(back[0], lon, places=10)
            self.assertAlmostEqual(back[1], lat, places=10)

    def test_tiles_cover_bbox_corners_at_every_zoom(self):
        w, s, e, n = c.BBOX
        for z in range(c.MIN_ZOOM, c.MAX_ZOOM + 1):
            ts = set(c.tiles_for(c.BBOX, z))
            for lon, lat in [(w, s), (w, n), (e, s), (e, n)]:
                self.assertIn((z, *c.lonlat_to_tile(lon, lat, z)), ts)

    def test_bbox_mask_uses_pixel_centres(self):
        z, x, y = (18, *c.lonlat_to_tile(173.07, -40.95, 18))
        lon, _ = render.pixel_centres(z, x, y)
        m = render.bbox_mask(z, x, y)
        inside = lon <= 173.07
        self.assertTrue(inside.any() and (~inside).any())
        self.assertTrue(np.array_equal(m.any(axis=0), inside))

    def test_z18_resolution_is_finer_than_source_and_labelled(self):
        self.assertLess(c.ground_m_per_px(18, -40.9565), c.SOURCE_RES_M)
        self.assertGreater(c.ground_m_per_px(17, -40.9565), c.SOURCE_RES_M)


class Transparency(unittest.TestCase):
    def test_avif_alpha_is_exact_and_hidden_rgb_stays_near_black(self):
        a = np.zeros((128, 128, 4), np.uint8)
        a[..., :3] = np.random.default_rng(2).integers(0, 255, (128, 128, 3))
        keep = np.zeros((128, 128), bool)
        keep[10:90, 7:101] = True
        a[..., 3] = np.where(keep, 255, 0)
        a[~keep, :3] = 0
        for z in sorted(c.QUALITY_BY_ZOOM):
            with self.subTest(z=z):
                d = build.decode(build.encode(a, z))
                self.assertTrue(np.array_equal(d[..., 3], a[..., 3]))
                # A decoder that does not premultiply shows this colour at the edge; lossy coding keeps it small.
                self.assertLess(float(d[~keep, :3].mean()), 12)

    def test_every_zoom_has_a_quality(self):
        self.assertEqual(set(c.QUALITY_BY_ZOOM), set(range(c.MIN_ZOOM, c.MAX_ZOOM + 1)))


class Archive(unittest.TestCase):
    def test_deterministic_and_readable(self):
        tiles = {(18, 257088, 163817): b'abc', (17, 128544, 81908): b'de', (18, 257089, 163817): b'abc'}
        outs = []
        with tempfile.TemporaryDirectory(dir=c.WORK if c.WORK.exists() else None) as d:
            for i in range(2):
                p = Path(d) / f'{i}.pmtiles'
                pmtiles_out.write(p, tiles, c.BBOX, (173.05, -40.95, 16), {'name': 't'})
                outs.append(p.read_bytes())
        self.assertEqual(outs[0], outs[1])
        src = MemorySource(outs[0])
        h = Reader(src).header()
        self.assertEqual(h['tile_type'], TileType.AVIF)
        self.assertEqual((h['min_zoom'], h['max_zoom']), (17, 18))
        self.assertEqual(h['tile_contents_count'], 2)
        self.assertEqual({tuple(k): bytes(v) for k, v in all_tiles(src)}, tiles)
        self.assertLessEqual(h['min_lon_e7'], int(c.BBOX[0] * 1e7))
        self.assertGreaterEqual(h['max_lat_e7'], int(c.BBOX[3] * 1e7))


class Registration(unittest.TestCase):
    def test_least_squares_shift_recovers_known_subpixel_shift(self):
        img = np.random.default_rng(3).normal(size=(128, 128)).cumsum(0).cumsum(1)
        moved = reg.fourier_shift(img, 0.3, -0.2)
        dx, dy = reg.shift(moved, img, margin=16)
        self.assertAlmostEqual(dx, 0.3, delta=0.011)
        self.assertAlmostEqual(dy, -0.2, delta=0.011)

    def test_shift_beyond_search_bound_is_refused(self):
        img = np.random.default_rng(4).normal(size=(96, 96)).cumsum(0).cumsum(1)
        with self.assertRaises(ValueError):
            reg.shift(reg.fourier_shift(img, 3.0, 0.0), img, margin=8)


class Sources(unittest.TestCase):
    def test_missing_or_changed_source_fails_closed(self):
        fake = dict(id='NOPE', bytes=1, sha256='0' * 64, url='', etag='', capture_start='', capture_end='')
        with self.assertRaises(SystemExit):
            sources.verify([fake])

    def test_bbox_selects_the_four_anchorage_sheets(self):
        self.assertEqual([s['id'] for s in sources.selected()],
                         ['BP25_5000_0307', 'BP25_5000_0308', 'BP25_5000_0407', 'BP25_5000_0408'])


if __name__ == '__main__':
    unittest.main()
