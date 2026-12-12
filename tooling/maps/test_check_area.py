"""Tests for the independent offline-area comparison tooling."""
import hashlib
from io import BytesIO
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

from check_area import check_topo


class Snapshot(dict):
    def extractfile(self, name):
        return BytesIO(self[name])


class TestTopoComparison(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.packs = Path(tmp.name)
        self.receipt = "no_backup/topo-pins/areas/test.have"
        self.base = "no_backup/topo-pins/packs/small.tpk"
        self.ring = [(174.7, -41.3), (174.8, -41.3), (174.75, -41.2)]
        # A retained three-byte block, a two-byte wide zoom the app skips,
        # and an unrelated block in tile (-1, 0). All varints fit one byte.
        body = struct.pack("<BdddBB", 4, 0., 0., 10_000_000., 0, 3)
        size = self.offset = 12 + len(body) + 15
        index = bytes([0, 0, 0, size, 3, 5, 0, 0, size + 3, 2, 0, 1, 0, size + 5, 1])
        head = struct.pack("<8sI", b"TOPOPACK", size) + body + index
        (self.packs / "small.tpk").write_bytes(head + b"abcdef")
        self.snapshot = Snapshot({
            self.receipt: f"bushline-topo-pins 1 0\nsmall.tpk 1\n0 0 0 {size} 3\n".encode(),
            self.base + "/head": head,
            self.base + "/b/0/0_0": b"abc",
        })

    def compare(self):
        return check_topo(self.snapshot, "test", self.ring, self.packs)

    def test_promoted_blocks_use_space_even_when_transfer_is_zero(self):
        self.assertEqual(self.compare(), (5, 3))
        self.assertEqual(check_topo(self.snapshot, "test", self.ring, None), (3, 3))

    def test_compact_plan_checks_all_bytes_and_uses_the_pack_range(self):
        # One tile with an explicit address (offset plus one).
        body = b"BPN2" + bytes((0, 1, 9)) + b"small.tpk" + bytes((1, 0, 0, 0, self.offset + 1, 3))
        good = body + hashlib.sha256(body).digest()
        self.snapshot[self.receipt] = good
        self.assertEqual(self.compare(), (5, 3))
        self.snapshot[self.receipt] = good[:-1] + bytes([good[-1] ^ 1])
        with self.assertRaisesRegex(ValueError, "Damaged Topo receipt"):
            self.compare()

    def test_missing_native_tile(self):
        self.snapshot[self.receipt] = b"bushline-topo-pins 1 0\nsmall.tpk 0\n"
        with self.assertRaisesRegex(ValueError, "Gap"):
            self.compare()

    def test_wrong_range(self):
        self.snapshot[self.receipt] = b"bushline-topo-pins 1 3\nsmall.tpk 1\n0 0 0 1 3\n"
        with self.assertRaisesRegex(ValueError, "Wrong range"):
            self.compare()

    def test_same_length_corruption(self):
        self.snapshot[self.base + "/b/0/0_0"] = b"abx"
        with self.assertRaisesRegex(ValueError, "Damaged"):
            self.compare()
