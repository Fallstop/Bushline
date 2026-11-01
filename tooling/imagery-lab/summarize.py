"""Small reviewable measurements plus a per-mode CSV; no bulk images in Git."""
import csv
import io
import json
import math
from lab import DATA, PUBLIC, WORK, save


def main():
    d = json.loads((PUBLIC/'benchmark.json').read_text())
    validation = json.loads((WORK/'validation.json').read_text())
    reuse = json.loads((WORK/'reuse-validation.json').read_text())
    save(DATA/'measured-summary.json', dict(
        benchmark=d['benchmark'], validation=validation, checkpointReuse=reuse,
        sceneCoverage=[{k: s[k] for k in ('id', 'boundsNztm', 'nativeValidPixels', 'validAreaKm2', 'missingSourcePixels')} for s in d['sections']],
        modeCount=len(d['modes']), results=len(d['results']),
        encodeElapsedSumS=sum(r['encodeSumS'] for r in d['results']),
        decodeElapsedSumS=sum(r['decodeSumS'] for r in d['results'])))
    rows = []
    for m in d['modes']:
        results = [r for r in d['results'] if r['modeId'] == m['id']]
        e = next(e for e in d['estimates'] if e['modeId'] == m['id'])
        row = {k: m[k] for k in ('id', 'codec', 'quality', 'resolutionM', 'tileSize', 'group')}
        for field in ('bytes', 'containerOverheadBytes', 'mediaPayloadBytes', 'tileCount',
                      'encodeSumS', 'decodeSumS', 'taskElapsedSumS', 'wallS', 'validPixels', 'validAreaKm2'):
            row[field] = sum(r[field] for r in results)
        row['rgbRmse'] = math.sqrt(sum(r['rgbSquaredError'] for r in results)/(3*row['validPixels']))
        for target in ('park', 'national'):
            for field in ('bytes', 'processingSeconds', 'encodeTaskSeconds', 'decodeTaskSeconds', 'tileCount'):
                for statistic in ('central', 'min', 'max'):
                    row[f'{target}_{field}_{statistic}'] = e[target][field][statistic]
        rows.append(row)
    stream = io.StringIO(newline='')
    writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
    writer.writeheader()
    writer.writerows(rows)
    (DATA/'mode-summary.csv').write_text(stream.getvalue())
    print('Wrote measured-summary.json and mode-summary.csv')


if __name__ == '__main__':
    main()
