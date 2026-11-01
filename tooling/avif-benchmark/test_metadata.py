"""The audit lock must be verifiable using its published file paths."""
import hashlib
import tempfile
import unittest
from pathlib import Path
from common import DATA, save
from validate import metadata_inventory


class MetadataInventory(unittest.TestCase):
    def fixture(self, root):
        raw=root/'provenance/raw'
        body=raw/'nested/capture-area.json'
        save(body, {'area': 235.6})
        receipt=body.with_suffix('.json.receipt.json')
        save(receipt, dict(url='https://example.test/capture-area.json',
             sha256=hashlib.sha256(body.read_bytes()).hexdigest(),
             bytes=body.stat().st_size))
        return raw, body, receipt

    def test_published_paths_verify_body_bytes_and_hash(self):
        with tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
            root=Path(folder)
            raw,body,receipt=self.fixture(root)
            entries=metadata_inventory(root,raw)
            self.assertEqual(len(entries),1)
            entry=entries[0]
            published=root/entry['path']
            self.assertEqual(published,body)
            self.assertEqual(root/entry['receipt_path'],receipt)
            self.assertEqual(published.stat().st_size,entry['bytes'])
            self.assertEqual(hashlib.sha256(published.read_bytes()).hexdigest(),entry['sha256'])

    def test_changed_metadata_body_is_rejected(self):
        for mode in ('same_size', 'truncated'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory(dir=DATA/'work') as folder:
                raw,body,_=self.fixture(Path(folder))
                body.write_bytes(body.read_bytes().replace(b'235.6',b'135.6') if mode=='same_size' else b'{}')
                with self.assertRaisesRegex(ValueError,'Metadata body does not match receipt'):
                    metadata_inventory(Path(folder),raw)


if __name__=='__main__':
    unittest.main()
