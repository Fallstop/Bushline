"""Regression checks for accounting, alignment, resampling and codec invariants."""
import tempfile
import unittest
from unittest.mock import patch
import json
from pathlib import Path
import numpy as np
from PIL import Image
from lab import modes, overhead, sha
from prepare import half
from codec import options, check_file
from run import aggregate


class LabTests(unittest.TestCase):
    def test_complete_matrix_and_budget(self):
        matrix = modes()
        self.assertEqual(len({m['id'] for m in matrix}), 94)
        self.assertEqual(sum(m['group'] == 'core' for m in matrix), 88)
        count = sum(round(1024/m['resolutionM']/m['tileSize'])**2 for m in matrix)*3
        self.assertEqual(count, 14205)
        self.assertLess(count+192+2, 20000)
        for m in matrix:
            self.assertEqual(1024 % (m['resolutionM']*m['tileSize']), 0)

    def test_alpha_aware_average_and_holes(self):
        a = np.full((4, 4, 4), 255, dtype=np.uint8)
        a[:2, :2, :3] = np.array([[[0]*3, [1]*3], [[2]*3, [3]*3]])
        a[2, 2] = [255, 0, 255, 0]
        b = half(a)
        np.testing.assert_array_equal(b[0, 0], [2, 2, 2, 255])
        np.testing.assert_array_equal(b[1, 1], [0, 0, 0, 0])
        self.assertEqual(int(b[0, 1, 3]), 255)

    def test_codec_alpha_and_container(self):
        rng = np.random.default_rng(42)
        a = rng.integers(0, 256, (64, 64, 4), dtype=np.uint8)
        a[..., 3] = np.where(a[..., 3] > 128, 255, 0)
        with tempfile.TemporaryDirectory() as d:
            for m in [m for m in modes() if m['tileSize'] == 1024 and m['resolutionM'] == .25]:
                p = Path(d)/('test.'+m['extension'])
                Image.fromarray(a).save(p, **options(m))
                b = np.array(Image.open(p).convert('RGBA'))
                np.testing.assert_array_equal(a[..., 3], b[..., 3])
                self.assertGreater(overhead(p.read_bytes(), m['codec']), 0)
                self.assertLess(overhead(p.read_bytes(), m['codec']), p.stat().st_size)

    def test_hash_rejects_corruption(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)/'tile'
            p.write_bytes(b'abcd')
            r = dict(bytes=4, sha256=sha(p))
            check_file(p, r)
            p.write_bytes(b'abce')
            with self.assertRaises(AssertionError):
                check_file(p, r)

    def test_checkpoint_reuse_keeps_timing_and_rejects_identity(self):
        import codec
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            mode = modes()[0]
            cp = root/'tiles'/'scene'/mode['id']/'0-0.json'
            cp.parent.mkdir(parents=True)
            rel = f"assets/encoded/scene/{mode['id']}/0-0.avif"
            output = root/rel
            output.parent.mkdir(parents=True)
            output.write_bytes(b'original')
            record = dict(buildIdentity='old', bytes=8, sha256=sha(output),
                          encodeS=3.25, decodeS=.75, taskElapsedS=4.5)
            cp.write_text(json.dumps(record))
            with patch.object(codec, 'WORK', root), patch.object(codec, 'PUBLIC', root):
                self.assertEqual(codec.work(('scene', mode, 0, 0, 'old')), record)
                with self.assertRaises(AssertionError):
                    codec.work(('scene', mode, 0, 0, 'changed'))

    def test_container_chunk_padding(self):
        data = b'RIFF'+(14).to_bytes(4, 'little')+b'WEBPVP8 '+(1).to_bytes(4, 'little')+b'x\x00'
        self.assertEqual(overhead(data, 'webp'), 21)
        avif = (12).to_bytes(4, 'big')+b'ftypabcd'+(11).to_bytes(4, 'big')+b'mdatxyz'
        self.assertEqual(overhead(avif, 'avif'), 20)
        with self.assertRaises(AssertionError):
            overhead(data[:-1], 'webp')

    def test_estimates_pool_valid_area_and_use_observed_wall(self):
        from publish import estimates
        rows = []
        for m in modes():
            for area, size, wall in [(1, 100, 10), (2, 400, 30), (1, 300, 20)]:
                rows.append(dict(modeId=m['id'], validAreaKm2=area, bytes=size,
                    containerOverheadBytes=10, mediaPayloadBytes=size-10,
                    wallS=wall, encodeSumS=wall*3, decodeSumS=1, tileCount=4))
        e = estimates(rows)[0]
        self.assertEqual(e['perValidKm2']['bytes'], dict(central=200, min=100, max=300))
        self.assertEqual(e['perValidKm2']['processingSeconds']['central'], 15)
        self.assertEqual(e['national']['processingSeconds']['central'], 268000*15)
        self.assertEqual(e['national']['encodeTaskSeconds']['central'], 268000*45)

    def test_error_weighting_excludes_transparency(self):
        base = dict(bytes=100, containerOverheadBytes=20, mediaPayloadBytes=80,
                    encodeS=1, decodeS=.2, taskElapsedS=1.5, workerPeakRssKiB=100)
        records = [base | dict(validPixels=1, rgbSquaredError=300, rgbAbsoluteError=30),
                   base | dict(validPixels=3, rgbSquaredError=0, rgbAbsoluteError=0)]
        r = aggregate('s', modes()[0], records, 2, 'build')
        self.assertEqual(r['rgbRmse'], 5)
        self.assertEqual(r['rgbMae'], 2.5)
        self.assertEqual(r['encodeSumS'], 2)
        self.assertEqual(r['wallS'], 2)


if __name__ == '__main__':
    unittest.main()
