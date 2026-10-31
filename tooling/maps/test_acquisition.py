import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from common import fetch, sha


class CachedAcquisitionTests(unittest.TestCase):
    def setUp(self):
        self.directory = self.enterContext(TemporaryDirectory())
        self.path = Path(self.directory) / "tracks.json"
        self.path.write_text('{"features": []}')
        self.receipt = self.path.with_suffix(".json.receipt.json")
        self.network = self.enterContext(patch(
            "common.urllib.request.urlopen", side_effect=AssertionError("Unexpected network")))

    def tearDown(self):
        self.network.assert_not_called()

    def reuse(self, expected_sha=None):
        return fetch("https://example.invalid/tracks", self.path, 1024,
                     expected_sha=expected_sha)

    def test_interruption_before_receipt_rejects_orphan(self):
        for expected_sha in (None, sha(self.path)):
            with self.subTest(expected_sha=expected_sha):
                with self.assertRaisesRegex(ValueError, "missing receipt.*rerun acquisition"):
                    self.reuse(expected_sha)
        self.assertTrue(self.path.exists())

    def test_interrupted_or_malformed_receipt_rejected(self):
        for contents in ('{"sha256":', '{}', 'null'):
            with self.subTest(contents=contents):
                self.receipt.write_text(contents)
                with self.assertRaisesRegex(ValueError, "Invalid cached receipt"):
                    self.reuse()

    def test_changed_cached_input_rejected(self):
        self.receipt.write_text(json.dumps({"sha256": sha(self.path)}))
        self.path.write_text('{"features": ["changed"]}')
        with self.assertRaisesRegex(ValueError, "Cached receipt mismatch"):
            self.reuse()

    def test_verified_cache_reused_but_pinned_mismatch_rejected(self):
        digest = sha(self.path)
        self.receipt.write_text(json.dumps({"sha256": digest}))
        self.assertEqual(self.reuse(), self.path)
        self.assertEqual(self.reuse(digest), self.path)
        with self.assertRaisesRegex(ValueError, "Cached checksum mismatch"):
            self.reuse("0" * 64)
