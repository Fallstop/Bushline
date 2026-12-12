"""The national test fixtures must work without the original data-builder tree."""
from contextlib import redirect_stdout
import gzip
import hashlib
from io import StringIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from reference_fixture import prepare


def digest(data):
    return {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


class TestReferenceFixture(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.store = Path(temp.name) / "tiles"
        self.out = Path(temp.name) / "fixture"
        self.objects = self.store / "dataset-objects"
        self.objects.mkdir(parents=True)
        self.datasets = self.store / "releases" / "nz" / "datasets"
        self.datasets.mkdir(parents=True)
        entries = []
        for group, ids in [("doc", ["tracks", "huts", "campsites"]),
                           ("doc-guide", ["huts", "campsites", "walks", "alerts"])]:
            files = []
            for key in ids:
                plain = f"{group}/{key}".encode()
                packed = gzip.compress(plain)
                entry = dict(digest(packed), id=key, content=digest(plain))
                (self.objects / (entry["sha256"] + ".geojson.gz")).write_bytes(packed)
                files.append(entry)
            blob = json.dumps({"files": files}).encode()
            (self.datasets / (group + ".json")).write_bytes(blob)
            entries.append(dict(digest(blob), id=group))
        (self.store / "current.json").write_text(json.dumps({"release": "nz", "datasets": entries}))

    def test_one_release_supplies_device_and_host_data_without_duplicate_geometry(self):
        with redirect_stdout(StringIO()):
            prepare(self.store, self.out)
        device = self.out / "assets" / "reference"
        for obj in self.objects.iterdir():
            self.assertEqual((device / obj.name.split(".")[0]).read_bytes(), obj.read_bytes())
        self.assertEqual(len(list(device.iterdir())), 9)
        geometry = self.out / "geometry"
        self.assertEqual(len(list(geometry.iterdir())), 3)
        self.assertEqual((geometry / "tracks.geojson").read_text(), "doc/tracks")
        self.assertEqual((geometry / "huts.geojson").read_text(), "doc/huts")
        for key in ("huts", "campsites", "walks", "alerts"):
            self.assertEqual((self.out / "guide" / f"guide-{key}.geojson").read_text(), f"doc-guide/{key}")

    def test_rejects_damaged_object_before_unpacking(self):
        obj = next(self.objects.iterdir())
        obj.write_bytes(bytes(obj.stat().st_size))
        with redirect_stdout(StringIO()), self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            prepare(self.store, self.out)
        self.assertFalse((self.out / "assets" / "reference" / obj.name.split(".")[0]).exists())
