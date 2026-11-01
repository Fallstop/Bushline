"""Bounded four-process benchmark; per-batch wall times survive checkpoint reuse."""
import argparse
from concurrent.futures import ProcessPoolExecutor
import json
import math
import os
import platform
import time
from datetime import datetime, timezone
from lab import WORK, PUBLIC, modes, save, sha
from codec import identity, runtime, work, check_file


def aggregate(section, mode, records, wall, build):
    valid = sum(r['validPixels'] for r in records)
    sse = sum(r['rgbSquaredError'] for r in records)
    sae = sum(r['rgbAbsoluteError'] for r in records)
    return dict(sectionId=section, modeId=mode['id'], tileCount=len(records),
                bytes=sum(r['bytes'] for r in records),
                containerOverheadBytes=sum(r['containerOverheadBytes'] for r in records),
                mediaPayloadBytes=sum(r['mediaPayloadBytes'] for r in records),
                encodeSumS=sum(r['encodeS'] for r in records),
                decodeSumS=sum(r['decodeS'] for r in records),
                taskElapsedSumS=sum(r['taskElapsedS'] for r in records),
                wallS=wall, validPixels=valid, validAreaKm2=valid*mode['resolutionM']**2/1e6,
                rgbRmse=math.sqrt(sse/(valid*3)) if valid else None,
                rgbMae=sae/(valid*3) if valid else None, rgbSquaredError=sse,
                rgbAbsoluteError=sae, alphaExact=True, buildIdentity=build,
                workerPeakRssKiB=max(r['workerPeakRssKiB'] for r in records))


def previous_run(work_dir, build, workers):
    original = work_dir/'run.json'
    if not original.exists():
        if any(next((work_dir/name).rglob('*.json'), None) is not None for name in ('batches', 'tiles')):
            raise RuntimeError('Interrupted run: checkpoints exist without run.json; archive the encoded '
                               'tiles and tile/batch checkpoints before a fresh timed run')
        return None
    previous = json.loads(original.read_text())
    assert previous['buildIdentity'] == build and previous['workers'] == workers
    return previous


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--workers', type=int, default=4)
    args = p.parse_args()
    assert 1 <= args.workers <= 4
    started = time.perf_counter()
    prepared = json.loads((WORK/'prepared.json').read_text())
    for section in prepared['sections']:
        for a in section['arrays']:
            assert sha(WORK/f"{section['id']}-{a['resolutionM']}.npy") == a['sha256']
    build = identity()
    previous = previous_run(WORK, build, args.workers)
    cpu = next(s.split(':', 1)[1].strip() for s in open('/proc/cpuinfo') if s.startswith('model name'))
    start_info = dict(generatedAt=datetime.now(timezone.utc).isoformat(),
        buildIdentity=build, workers=args.workers, runtime=runtime(),
        hardware=dict(cpu=cpu, logicalCpus=os.cpu_count(), system=platform.system(),
                      totalMemoryBytes=os.sysconf('SC_PAGE_SIZE')*os.sysconf('SC_PHYS_PAGES')),
        loadAverageStart=list(os.getloadavg()))
    results, inventory, reused = [], [], 0
    with ProcessPoolExecutor(max_workers=args.workers) as pool:
        for mode in modes():
            for section in prepared['sections']:
                sid = section['id']
                cp = WORK/'batches'/sid/f"{mode['id']}.json"
                n = round(1024/mode['resolutionM']/mode['tileSize'])
                jobs = [(sid, mode, x, y, build) for y in range(n) for x in range(n)]
                old = json.loads(cp.read_text()) if cp.exists() else None
                if old:
                    assert old['result']['buildIdentity'] == build and old['workers'] == args.workers
                    records = old['tiles']
                    assert {(r['x'], r['y']) for r in records} == {(x, y) for y in range(n) for x in range(n)}
                    for r in records:
                        check_file(PUBLIC/r['path'], r)
                    result = old['result']
                    reused += 1
                else:
                    if previous is not None:
                        raise RuntimeError('Completed run is missing a batch checkpoint; restore it or archive the run')
                    # A partly completed batch cannot supply an honest original wall time.
                    existing = list((WORK/'tiles'/sid/mode['id']).glob('*.json'))
                    assert not existing, 'Partial batch: archive its tiles/checkpoints before a fresh timed batch'
                    t = time.perf_counter()
                    records = list(pool.map(work, jobs, chunksize=1))
                    result = aggregate(sid, mode, records, time.perf_counter()-t, build)
                    save(cp, dict(result=result, tiles=records, workers=args.workers))
                results.append(result)
                inventory.extend(records)
            print(mode['id'], f'{len(results)}/282', 'elapsed', round(time.perf_counter()-started, 2), flush=True)
    save(WORK/'results.json', results)
    save(WORK/'inventory.json', inventory)
    run = start_info | dict(processingWallS=time.perf_counter()-started,
        loadAverageEnd=list(os.getloadavg()), reusedBatches=reused,
        batchWallSumS=sum(r['wallS'] for r in results),
        workerPeakRssKiB=max(r['workerPeakRssKiB'] for r in results))
    save(WORK/('reuse-run.json' if previous else 'run.json'), run)
    print('COMPLETE', run['processingWallS'], flush=True)


if __name__ == '__main__':
    main()
