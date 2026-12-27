"""Tests for the watch's grid packs and heights blocks (no tiles or network)."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import numpy as np

import gridpack
import watch_heights as heights

GOLDEN = Path(__file__).resolve().parents[2] / "pebble/test/golden"


class Packs(unittest.TestCase):
    def test_blocks_are_found_on_every_layer_and_page(self):
        layers = {4: {(31, 5): b"west", (32, 5): b"east", (32, 70): b"south"}, 62.5: {(1, 1): b"h"}}
        with TemporaryDirectory() as folder:
            path = Path(folder) / "x.tpk"
            head = gridpack.write(path, "map", "2026-12-28", ["Toitū Te Whenua"], layers)
            pack = gridpack.GridPack(path)
        self.assertEqual((pack.head_bytes, pack.info["sources"]), (head, ["Toitū Te Whenua"]))
        for unit, blocks in layers.items():
            for (x, y), data in blocks.items():
                self.assertEqual(pack.block(unit, x, y), data)
        for place in [(33, 5), (0, 40), (-1, 5), (99, 99)]:
            self.assertEqual(pack.block(4, *place), b"")


class Blocks(unittest.TestCase):
    def test_every_block_comes_back(self):
        size = (heights.EDGE + 1,) * 2
        random = np.random.default_rng(3)
        slope = np.add.outer(np.arange(size[0]), 7 * np.arange(size[1]))
        for block in (slope + 1, random.integers(0, 1900, size), np.where(slope > 500, 1900, 0), np.eye(*size, dtype=int) * 9):
            np.testing.assert_array_equal(heights.decode(heights.encode(block.astype(np.int32))), block)

    def test_a_block_without_land_is_empty(self):
        sea = np.ones((heights.EDGE + 1,) * 2, np.int32)
        sea[:, :40] = 0
        self.assertEqual(heights.encode(sea), b"")

    def test_golden_heights(self):
        for easting, northing, metres, _ in json.loads((GOLDEN / "heights.json").read_text()):
            self.assertAlmostEqual(heights.height(GOLDEN / "heights.tpk", easting, northing), metres, 3)


if __name__ == "__main__":
    unittest.main()
