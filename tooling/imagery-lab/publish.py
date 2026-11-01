"""Sanitized public contract and measured-throughput scenario estimates."""
import json
from datetime import datetime, timezone
from lab import PUBLIC, WORK, save, modes, sha


def rates(rows, field):
    values = [r[field]/r['validAreaKm2'] for r in rows]
    return dict(central=sum(r[field] for r in rows)/sum(r['validAreaKm2'] for r in rows),
                min=min(values), max=max(values))


def scaled(rate, area):
    return {key: value*area for key, value in rate.items()}


def estimates(results):
    estimates = []
    fields = dict(bytes='bytes', containerOverheadBytes='containerOverheadBytes',
                  mediaPayloadBytes='mediaPayloadBytes', processingSeconds='wallS',
                  encodeTaskSeconds='encodeSumS', decodeTaskSeconds='decodeSumS',
                  tileCount='tileCount')
    for mode in modes():
        rows = [r for r in results if r['modeId'] == mode['id']]
        assert len(rows) == 3 and all(r['validAreaKm2'] > 0 for r in rows)
        per_area = {key: rates(rows, field) for key, field in fields.items()}
        targets = {}
        for name, area in [('park', 235.615549), ('national', 268000)]:
            targets[name] = dict(areaKm2=area, **{key: scaled(rate, area) for key, rate in per_area.items()})
        estimates.append(dict(modeId=mode['id'], baseOnly=True,
            sampledValidAreaKm2=sum(r['validAreaKm2'] for r in rows),
            sampledFootprintKm2=3*1024**2/1e6,
            perValidKm2=per_area, **targets))
    return estimates


def main():
    prepared = json.loads((WORK/'prepared.json').read_text())
    results = json.loads((WORK/'results.json').read_text())
    run = json.loads((WORK/'run.json').read_text())
    inventory = json.loads((WORK/'inventory.json').read_text())
    sections = [{k: v for k, v in s.items() if k != 'arrays'} for s in prepared['sections']]
    public_results = []
    for r in results:
        row = {k: v for k, v in r.items() if k not in ('buildIdentity', 'workerPeakRssKiB')}
        row['maxConcurrentTiles'] = min(r['tileCount'], run['workers'])
        row['payloadBitsPerValidPixel'] = r['mediaPayloadBytes']*8/r['validPixels']
        row['fileBitsPerValidPixel'] = r['bytes']*8/r['validPixels']
        row['transparentPixels'] = round(1024/next(m['resolutionM'] for m in modes() if m['id'] == r['modeId']))**2-r['validPixels']
        public_results.append(row)
    asset_inventory = prepared['references'] + [
        {k: r[k] for k in ('path', 'bytes', 'sha256')} for r in inventory]
    save(PUBLIC/'assets/inventory.json', dict(algorithm='sha256', files=asset_inventory))
    benchmark = dict(hardware=run['hardware'], runtime=run['runtime'], workerCount=run['workers'],
        codecThreadsPerWorker=1, buildIdentity=run['buildIdentity'],
        processingWallS=run['processingWallS'], batchWallSumS=run['batchWallSumS'],
        preparationWallS=prepared['preparationWallS'],
        sourceHashVerificationS=prepared['sourceHashVerificationS'],
        loadAverageStart=run['loadAverageStart'], loadAverageEnd=run['loadAverageEnd'],
        workerPeakRssKiB=run['workerPeakRssKiB'],
        timingRunStartedAt=run['generatedAt'],
        inventoryUrl='assets/inventory.json',
        methodology=[
            'Three inspected 1024m-square EPSG:2193 scenes from 54 whole-file SHA-256-pinned retained COGs. No acquisition.',
            'Native 0.25m windows, original pixel grid and DOC pixel-centre mask. Transparent tiles are included.',
            '0.5m: original 2x2 alpha-weighted RGB mean, integer round-half-up; alpha=min of original four alphas. Invalid RGB zeroed. No lossy intermediate.',
            'Every encoded alpha is checked exactly. RMSE/MAE use RGB bytes on valid same-resolution pixels; RMSE is not perceptual quality.',
            'AVIF overhead=file minus top-level mdat payload; WebP overhead=file minus VP8/VP8L/ALPH chunk payloads, including RIFF/chunk framing and padding.',
            'Media payload includes colour and lossless alpha; bits per valid pixel includes the cost of encoding transparent tiles.',
            'encodeSumS/decodeSumS/taskElapsedSumS are elapsed task sums, not CPU time. wallS is actual four-worker batch elapsed time.',
            'Processing wall includes prepared-array reads, encode, decode/validation, metrics, hashes, writes/checkpoints and dispatch. Preprocessing and source verification are separately measured.',
            'Completed checkpoints retain original batch and task timings; reuse timings are stored separately.',
        ],
        estimateAssumptions=[
            'BASE ONLY. For each mode: central rate=sum measured quantity / sum valid km2; range=min/max per-scene quantity / valid km2. Multiply each rate by target valid km2.',
            'Processing time uses measured four-worker batch wall throughput, never task-sum divided by assumed concurrency.',
            'Targets: 235.615549 km2 park; illustrative 268000 km2 national valid-imagery scenario. Both assume the sampled mix and transparent-padding cost per valid km2.',
            'Ranges describe three scenes, not confidence or prediction intervals. Tile counts are fractional expected counts, not a tiling plan.',
            'Source downloads, source mosaicking/masking/downsampling, overviews, indexes, reference PNGs, publishing and network overhead are excluded from scaled costs.',
        ],
        limitations=[
            'Small, non-random coastal/forest sample is not representative national sampling; no claim of national native 0.25m availability.',
            'Different codec quality scales are not equivalent. Same-resolution RMSE isolates codec error and excludes pixel-spacing loss.',
            'Desktop local-filesystem timings, one pass per mode, warm-cache and shared-machine load possible alongside Android development; not phone/browser/battery timings.',
            'Peak RSS is the maximum worker high-water mark, not aggregate process-tree memory. GDAL preparation cache is 64MiB; encoded jobs use memory-mapped scene arrays.',
            'Coastal nodata is a park mask, not absent captured water; conservative 0.5m support slightly erodes boundaries.',
            'Four workers is a cap. Each 0.5m/2048px scene has one tile and therefore one active job; those measured batch rates are deliberately not extrapolated to hypothetical full utilization.',
            'Transparent support and empty-tile counts make tile-size comparisons policy-specific. No old q35 overview multiplier is applied.',
        ])
    output = dict(schemaVersion=1, generatedAt=datetime.now(timezone.utc).isoformat(),
        attribution='© Tasman District Council; Aerial Surveys; Toitū Te Whenua LINZ, CC BY 4.0. Crown Copyright: Department of Conservation Te Papa Atawhai 2026.',
        sources=[dict(title='LINZ Tasman 2024–2025 0.25m RGB, CC BY 4.0',
                      url='https://nz-imagery.s3.ap-southeast-2.amazonaws.com/tasman/tasman_2024-2025_0.25m/rgb/2193/collection.json'),
                 dict(title='DOC Public Conservation Land FHV, CC BY 4.0',
                      url='https://services1.arcgis.com/3JjYDyG3oajxU6HO/arcgis/rest/services/DOC_Public_Conservation_Land_FHV/FeatureServer/0')],
        benchmark=benchmark, sections=sections, modes=modes(), results=public_results,
        estimates=estimates(results))
    save(PUBLIC/'benchmark.json', output)
    files = list(p for p in PUBLIC.rglob('*') if p.is_file())
    assert len(files) < 20000 and max(p.stat().st_size for p in files) < 25*1024**2
    print('Public:', len(files), 'files;', sum(p.stat().st_size for p in files), 'bytes')


if __name__ == '__main__':
    main()
