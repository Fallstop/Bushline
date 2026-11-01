"""Audit a full checkpoint reuse without rewriting original timing evidence."""
import json
import subprocess
import time
from lab import ROOT, WORK, save, sha


def main():
    paths = [WORK/p for p in ('run.json', 'results.json', 'inventory.json', 'prepared.json')]
    paths += list((WORK/'batches').rglob('*.json'))
    paths += list((WORK/'tiles').rglob('*.json'))
    before = {str(p.relative_to(WORK)): sha(p) for p in paths}
    started = time.perf_counter()
    subprocess.run(['uv', 'run', '--offline', '--no-sync', '--project', 'tooling/maps',
                    'python', 'tooling/imagery-lab/run.py', '--workers', '4'], cwd=ROOT, check=True)
    assert before == {str(p.relative_to(WORK)): sha(p) for p in paths}
    run = json.loads((WORK/'reuse-run.json').read_text())
    assert run['reusedBatches'] == 282
    report = dict(unchangedOriginalEvidence=True, checkedEvidenceFiles=len(paths),
                  reusedBatches=282, wallS=time.perf_counter()-started,
                  reuseProcessingWallS=run['processingWallS'])
    save(WORK/'reuse-validation.json', report)
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
