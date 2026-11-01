"""Exercise ranged resume and fail-closed validation without network access."""
import hashlib
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import download
from common import DATA


class Reply(io.BytesIO):
    status=206
    headers={'ETag':'"version"','Content-Length':'3','Content-Range':'bytes 3-5/6'}


class Acquisition(unittest.TestCase):
    def setup_case(self,root,prefix=b'abc'):
        (root/'sources').mkdir()
        (root/'work').mkdir()
        (root/'sources/tile.part').write_bytes(prefix)
        return dict(id='tile',url='https://invalid.test/tile.tiff',bytes=6,
                    sha256=hashlib.sha256(b'abcdef').hexdigest(),etag='"version"')

    def test_resumes_under_validator_then_checks_whole_sha(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            root=Path(folder)
            source=self.setup_case(root)
            with patch.object(download,'DATA',root),patch.object(download.urllib.request,'urlopen',return_value=Reply(b'def')) as request:
                download.acquire(source)
                headers=request.call_args.args[0].headers
                self.assertEqual(headers['If-match'],'"version"')
                self.assertEqual(headers['Range'],'bytes=3-')
                self.assertEqual((root/'sources/tile.tiff').read_bytes(),b'abcdef')
                download.acquire(source)
                self.assertEqual(request.call_count,1)
                (root/'sources/tile.tiff').write_bytes(b'broken')
                with self.assertRaises(AssertionError):
                    download.acquire(source)
                self.assertEqual(request.call_count,1)

    def test_corrupt_partial_never_activated(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            root=Path(folder)
            source=self.setup_case(root,b'BAD')
            with patch.object(download,'DATA',root),patch.object(download.urllib.request,'urlopen',return_value=Reply(b'def')):
                with self.assertRaises(AssertionError):
                    download.acquire(source)
            self.assertFalse((root/'sources/tile.tiff').exists())

    def test_ignored_range_is_rejected(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            root=Path(folder)
            source=self.setup_case(root)
            response=Reply(b'def')
            response.status=200
            with patch.object(download,'DATA',root),patch.object(download.urllib.request,'urlopen',return_value=response):
                with self.assertRaises(AssertionError):
                    download.acquire(source)
            self.assertEqual((root/'sources/tile.part').read_bytes(),b'abc')


if __name__=='__main__':
    unittest.main()
