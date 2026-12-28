"""Tests for the check of the watch's base (no tiles or network)."""
from pathlib import Path
from struct import pack
from tempfile import TemporaryDirectory
import unittest

import gridpack
import watch_base


def block(*tiles: tuple[int, bytes, bytes]) -> bytes:
    parts = [b""] * 16
    for i, pixels, labels in tiles:
        parts[i] = pack("<H", len(pixels)) + pixels + labels
    return pack("<16H", *map(len, parts)) + b"".join(parts)


FULL = block((0, b"pixels", b""), (3, b"more", b"a hut"), (15, b"yet more", b"a peak"))
SEA = block((1, b"pixels", b""))
NAMES = block((3, b"", b"a hut"), (15, b"", b"a peak"))
MAP = {16: {(40, 70): FULL, (41, 70): SEA}, 32: {(40, 70): FULL, (41, 70): SEA}}
BASE = {16: {(40, 70): NAMES}, 32: MAP[32]}


class Base(unittest.TestCase):
    def check(self, layers, what="base", built="2026-12-28"):
        with TemporaryDirectory() as folder:
            files = [("map", "2026-12-28", MAP), (what, built, layers)]
            for i, (kind, date, held) in enumerate(files):
                gridpack.write(Path(folder) / f"{i}.tpk", kind, date, ["LINZ"], held)
            return watch_base.check(*(gridpack.GridPack(Path(folder) / f"{i}.tpk") for i in range(2)))

    def test_what_the_map_says_passes(self):
        self.assertEqual(self.check(BASE), {16: len(NAMES), 32: len(FULL) + len(SEA)})

    def test_anything_else_does_not(self):
        wrong = [
            {**BASE, 16: MAP[16]},
            {**BASE, 16: {(41, 70): NAMES}},
            {**BASE, 16: {(40, 70): block((3, b"", b"a hut"), (15, b"", b"a park"))}},
            {**BASE, 16: {(40, 70): block((0, b"", b""), (3, b"", b"a hut"), (15, b"", b"a peak"))}},
            {**BASE, 16: {}},
            {**BASE, 32: {(40, 70): FULL}},
            {**BASE, 32: {(40, 70): FULL, (41, 70): NAMES}},
            {16: BASE[16]},
        ]
        for layers in wrong:
            with self.subTest(layers), self.assertRaises(ValueError):
                self.check(layers)
        for says in ({"what": "map"}, {"built": "2026-12-27"}):
            with self.subTest(says), self.assertRaises(ValueError):
                self.check(BASE, **says)


if __name__ == "__main__":
    unittest.main()
