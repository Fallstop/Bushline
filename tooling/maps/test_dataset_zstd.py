from contextlib import redirect_stderr, redirect_stdout
import gzip
from io import StringIO
import json
from pathlib import Path
import random
from tempfile import TemporaryDirectory
import unittest

import zstandard

import dataset_zstd as dz


def track(n):
    return json.dumps({"type": "FeatureCollection", "features": [
        {"type": "Feature", "id": f"{n}-{i}", "properties": {"name": f"Track {i * n}"}} for i in range(200)]}).encode()


def quick(content, **options):
    return zstandard.ZstdCompressor(level=1, **options).compress(content)


class FrameTests(unittest.TestCase):
    def test_what_is_packed_is_what_was_given(self):
        # Larger than the window, so that the frame has to state one of its own.
        large = random.Random(1).randbytes(1 << 20) * 9
        for content in (b"{}", track(1), large):
            frame = dz.pack(content)
            dz.check(frame, dz.sha(content), len(content))
            self.assertLess(len(frame), len(content) + 20)
        self.assertEqual(zstandard.get_frame_parameters(frame).window_size, 8 << 20)

    def test_frames_that_clients_could_not_use(self):
        content = track(1)
        good = quick(content)
        wide = b"wide" * (3 << 20)
        window = zstandard.ZstdCompressionParameters.from_level(1, window_log=24)
        dictionary = zstandard.train_dictionary(1024, [track(n)[:500] for n in range(200)])
        for name, frame, of in (
            ("gzip", gzip.compress(content), content), ("empty", b"", content), ("cut short", good[:-1], content),
            ("two frames", good + quick(b""), content), ("bytes after it", good + b"\0", content),
            ("a skippable frame first", b"\x50\x2a\x4d\x18\0\0\0\0" + good, content), ("other content", quick(track(2)), content),
            ("no size", quick(content, write_content_size=False), content), ("a dictionary", quick(content, dict_data=dictionary), content),
            ("a wide window", zstandard.ZstdCompressor(compression_params=window).compress(wide), wide),
        ):
            with self.subTest(name), self.assertRaises((ValueError, zstandard.ZstdError)):
                dz.check(frame, dz.sha(of), len(of))


class FileTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(self.enterContext(TemporaryDirectory()))

    def state(self):
        return {str(p.relative_to(self.dir)): (p.stat().st_ino, p.stat().st_mtime_ns, p.read_bytes())
                for p in self.dir.rglob("*") if p.is_file()}

    def run_store(self):
        with redirect_stdout(StringIO()) as out, redirect_stderr(out):
            status = dz.main(["store", str(self.dir)])
        return status, out.getvalue()

    def release(self, name, retained, contents):
        """The parts of a release that name dataset files, with their gzip objects."""
        files = []
        for content in contents:
            packed = gzip.compress(content, mtime=0)
            (self.dir / "dataset-objects").mkdir(exist_ok=True)
            (self.dir / "dataset-objects" / f"{dz.sha(packed)}.geojson.gz").write_bytes(packed)
            files.append({"sha256": dz.sha(packed), "bytes": len(packed), "content": {"sha256": dz.sha(content), "bytes": len(content)}})
        (self.dir / "releases" / name / "datasets").mkdir(parents=True)
        (self.dir / "releases" / name / "datasets/doc.json").write_text(json.dumps({"files": files}))
        record = json.dumps({"release": name, "retained": retained, "datasets": [{"id": "doc"}]} if files else {"release": name, "retained": retained})
        (self.dir / "releases" / name / "release.json").write_text(record)
        (self.dir / "current.json").write_text(record)

    def test_a_published_store_gets_what_it_lacks_and_nothing_else(self):
        a, b, old = track(1), track(2), track(3)
        self.release("zero", [], [old])
        self.release("none", [], [])
        self.release("one", ["zero"], [a])
        self.release("two", ["one", "none"], [a, b])
        (self.dir / ".writer.lock").touch()
        before = self.state()
        self.assertEqual(self.run_store()[0], 0)
        after = self.state()
        self.assertEqual({k: after[k] for k in before}, before)
        self.assertEqual(sorted(set(after) - set(before)), sorted(f"dataset-objects/{dz.sha(c)}.geojson.zst" for c in (a, b)),
                         "the files of a release that is not served stay as they are")
        for content in (a, b):
            made = self.dir / "dataset-objects" / f"{dz.sha(content)}.geojson.zst"
            dz.check(made.read_bytes(), dz.sha(content), len(content))
            self.assertEqual(made.stat().st_mode & 0o777, 0o644, "the server runs as another user")
        self.assertEqual(self.run_store()[0], 0)
        self.assertEqual(self.state(), after, "again it writes nothing")

    def test_damage_is_told_and_left(self):
        a, b, c = track(1), track(2), track(3)
        self.release("one", [], [a, b, c])
        folder = self.dir / "dataset-objects"
        (folder / f"{dz.sha(a)}.geojson.zst").write_bytes(b"damaged")
        (folder / f"{dz.sha(gzip.compress(b, mtime=0))}.geojson.gz").write_bytes(gzip.compress(c))
        before = self.state()
        status, said = self.run_store()
        after = self.state()
        self.assertEqual((status, said.count("FAILED"), said.count("added")), (1, 2, 1))
        self.assertEqual({k: after[k] for k in before}, before)
        self.assertEqual(set(after) - set(before) - {".writer.lock"}, {f"dataset-objects/{dz.sha(c)}.geojson.zst"})

    def test_files_beside_their_content(self):
        paths = [self.dir / "a.geojson", self.dir / "b.geojson"]
        for n, path in enumerate(paths):
            path.write_bytes(track(n))
        dz.main(["beside", *map(str, paths)])
        first = self.state()
        self.assertEqual(sorted(first), ["a.geojson", "a.geojson.zst", "b.geojson", "b.geojson.zst"])
        dz.beside(paths)
        self.assertEqual(self.state(), first)
        paths[0].write_bytes(track(5))
        dz.beside(paths)
        dz.check((self.dir / "a.geojson.zst").read_bytes(), dz.sha(track(5)), len(track(5)))
        self.assertEqual(self.state()["b.geojson.zst"], first["b.geojson.zst"])


if __name__ == "__main__":
    unittest.main()
