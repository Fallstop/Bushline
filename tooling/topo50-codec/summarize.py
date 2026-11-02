"""Aggregate results.json into per-mode/sheet/zoom tables and labelled national size estimates."""
import math
import sys
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import MODES, OUT, ZOOMS, load_json, save_json  # noqa: E402

# Hypothetical target: NZ land area, as in docs/imagery-lab.md. Not a count of Topo50 sheet extents.
NATIONAL_KM2 = 268000


def aggregate(rows, area):
    n = len(rows)
    sse, sae, values = (sum(r[k] for r in rows) for k in ('sse', 'sae', 'values'))
    b = sum(r['bytes'] for r in rows)
    return dict(tiles=n, bytes=b, bytesPerTile=b / n, areaKm2=area, bytesPerKm2=b / area,
                encodeSumS=sum(r['encodeS'] for r in rows), decodeSumS=sum(r['decodeS'] for r in rows),
                rmse=math.sqrt(sse / values), mae=sae / values, maxAbs=max(r['maxAbs'] for r in rows),
                pctPixelsOver8=100 * sum(r['over8'] for r in rows) / sum(r['pixels'] for r in rows))


def main():
    res = load_json(OUT / 'results.json')
    tiles = load_json(OUT / 'tiles.json')
    area = {(t['sheet'], t['z'], t['x'], t['y']): t['areaKm2'] for t in tiles['tiles']}
    groups = defaultdict(list)
    for r in res['rows']:
        groups[(r['mode'], r['z'], r['sheet'])].append(r)
        groups[(r['mode'], r['z'], 'all')].append(r)
    table = {}
    for (mode, z, sheet), rows in groups.items():
        a = sum(area[(r['sheet'], r['z'], r['x'], r['y'])] for r in rows)
        table[f'{mode}|z{z}|{sheet}'] = dict(mode=mode, z=z, sheet=sheet, **aggregate(rows, a))
    national = {}
    for mode in MODES:
        est = {}
        for z in ZOOMS:
            per = [table[f'{mode}|z{z}|{s}']['bytesPerKm2'] for s in tiles['sheets']]
            pooled = table[f'{mode}|z{z}|all']['bytesPerKm2']
            est[f'z{z}'] = dict(central=pooled * NATIONAL_KM2, min=min(per) * NATIONAL_KM2,
                                max=max(per) * NATIONAL_KM2)
        est['z13+z12'] = {k: est['z13'][k] + est['z12'][k] for k in ('central', 'min', 'max')}
        national[mode] = est
    save_json(OUT / 'summary.json', dict(table=table, national=national, nationalKm2=NATIONAL_KM2,
                                         basis='pooled sampled bytes per ground km2 x 268,000 km2 '
                                               '(min/max = per-sheet rates); estimate only',
                                         measuredAt=res['measuredAt'], wallS=res['wallS'], workers=res['workers'],
                                         pillow=res['pillow'], libavif=res['libavif'], libwebp=res['libwebp']))
    for z in ZOOMS:
        print(f'\n### z{z}\n')
        print('| Mode | Sheet | Tiles | Total MB | KB/tile | KB/km² | Encode Σ s | Decode Σ s | RMSE | MAE | '
              'Max | % px >8 |')
        print('|---|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|')
        for mode in MODES:
            for sheet in [*tiles['sheets'], 'all']:
                t = table[f'{mode}|z{z}|{sheet}']
                print(f"| {MODES[mode]['label']} | {sheet} | {t['tiles']} | {t['bytes'] / 1e6:.2f} | "
                      f"{t['bytesPerTile'] / 1e3:.1f} | {t['bytesPerKm2'] / 1e3:.1f} | {t['encodeSumS']:.1f} | "
                      f"{t['decodeSumS']:.2f} | {t['rmse']:.2f} | {t['mae']:.2f} | {t['maxAbs']} | "
                      f"{t['pctPixelsOver8']:.2f} |")
    print('\n### National estimate (GB, 268,000 km²)\n')
    print('| Mode | z13 central (min–max) | z12 central (min–max) | z13+z12 central |')
    print('|---|--:|--:|--:|')
    for mode, e in national.items():
        f = lambda d: f"{d['central'] / 1e9:.2f} ({d['min'] / 1e9:.2f}–{d['max'] / 1e9:.2f})"  # noqa: E731
        print(f"| {MODES[mode]['label']} | {f(e['z13'])} | {f(e['z12'])} | {e['z13+z12']['central'] / 1e9:.2f} |")
    print(f"\nwall {res['wallS']:.0f} s with {res['workers']} workers; measured {res['measuredAt']}")


if __name__ == '__main__':
    main()
