"""Interrupted runs must not present checkpoint reuse as encoding time."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import run
from lab import save


class RunRecoveryTests(unittest.TestCase):
    def test_orphaned_completed_or_partial_batches_fail_before_work_or_publication(self):
        for checkpoint in ('batches/scene/mode.json', 'tiles/scene/mode/0-0.json'):
            with self.subTest(checkpoint=checkpoint), tempfile.TemporaryDirectory() as folder:
                root=Path(folder)
                save(root/'prepared.json', {'sections': []})
                save(root/checkpoint, {'originalWallS': 162.35})
                before={str(p.relative_to(root)): p.read_bytes() for p in root.rglob('*.json')}
                with patch.object(run, 'WORK', root), patch.object(run, 'identity', return_value='build'), \
                     patch('sys.argv', ['run.py']), patch.object(run, 'ProcessPoolExecutor') as pool, \
                     patch.object(run, 'save') as publish:
                    with self.assertRaisesRegex(RuntimeError, 'checkpoints exist without run.json'):
                        run.main()
                    pool.assert_not_called()
                    publish.assert_not_called()
                self.assertEqual(before, {str(p.relative_to(root)): p.read_bytes() for p in root.rglob('*.json')})
                self.assertFalse((root/'run.json').exists())

    def test_clean_run_and_completed_run_preserve_original_evidence(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            self.assertIsNone(run.previous_run(root, 'build', 4))
            original={'buildIdentity': 'build', 'workers': 4, 'processingWallS': 163.05,
                      'generatedAt': '2026-11-01T01:25:40Z', 'hardware': {'cpu': 'original'}}
            save(root/'run.json', original)
            before=(root/'run.json').read_bytes()
            self.assertEqual(original, run.previous_run(root, 'build', 4))
            self.assertEqual(before, (root/'run.json').read_bytes())
            for build,workers in [('changed',4), ('build',2)]:
                with self.subTest(build=build, workers=workers), self.assertRaises(AssertionError):
                    run.previous_run(root,build,workers)

    def test_completed_run_missing_batch_cannot_mix_fresh_work_into_original_timing(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            save(root/'prepared.json', {'sections': [{'id': 'scene', 'arrays': []}]})
            save(root/'run.json', {'buildIdentity': 'build', 'workers': 4, 'processingWallS': 163.05})
            mode={'id': 'mode', 'resolutionM': 0.5, 'tileSize': 2048}
            with patch.object(run, 'WORK', root), patch.object(run, 'identity', return_value='build'), \
                 patch.object(run, 'modes', return_value=[mode]), patch('sys.argv', ['run.py']), \
                 patch.object(run, 'ProcessPoolExecutor') as pool, patch.object(run, 'save') as publish:
                with self.assertRaisesRegex(RuntimeError, 'missing a batch checkpoint'):
                    run.main()
                pool.return_value.__enter__.return_value.map.assert_not_called()
                publish.assert_not_called()


if __name__ == '__main__':
    unittest.main()
