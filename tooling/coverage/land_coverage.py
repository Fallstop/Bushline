"""How much of NZ's land has aerial imagery: elevation alpha AND aerial alpha per z13 tile, sampled at 128x128 (about 30 m).

Land means the national elevation footprint. Run from tooling/coverage:
  uv run --offline --no-sync --project ../maps python land_coverage.py
"""
import collections
import io
import math
import sqlite3
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from PIL import Image
from pmtiles.reader import MmapSource, all_tiles
import base as b
import publish

SAMPLES = 128
Z = 13


def tile_km2(y):
    n = 2 ** Z
    lat = lambda yy: math.atan(math.sinh(math.pi * (1 - 2 * yy / n)))
    return (40075016.686 / n * math.cos((lat(y) + lat(y + 1)) / 2) / 1000) ** 2


def masks(path):
    out = {}
    with open(path, 'rb') as f:
        for (z, x, y), data in all_tiles(MmapSource(f)):
            if z == Z:
                alpha = np.asarray(Image.open(io.BytesIO(data)).convert('RGBA'))[:, :, 3]
                s = alpha.shape[0] // SAMPLES
                out[(x, y)] = np.packbits(alpha[s // 2::s, s // 2::s][:SAMPLES, :SAMPLES] > 0).tobytes()
    return out


def bits(mask):
    return np.unpackbits(np.frombuffer(mask, np.uint8))


def main():
    con = sqlite3.connect(f'file:{b.STATE}/state.db?mode=ro', uri=True)
    paths = lambda layer: [r['path'] for r in publish.select(con, publish.planned_cells(layer)).values() if r.get('path')]
    land, imagery = {}, {}
    with ProcessPoolExecutor(3) as pool:
        for m in pool.map(masks, paths('elevation'), chunksize=4):
            land.update(m)
        for m in pool.map(masks, paths('aerial'), chunksize=8):
            imagery.update(m)
    total = covered = 0.0
    gaps = collections.Counter()
    for (x, y), mask in land.items():
        a = bits(mask)
        pixel = tile_km2(y) / a.size
        hit = int((a & bits(imagery[(x, y)])).sum()) if (x, y) in imagery else 0
        total += int(a.sum()) * pixel
        covered += hit * pixel
        gaps[(x >> 5, y >> 5)] += (int(a.sum()) - hit) * pixel
    print(f'{len(land)} elevation tiles, {len(imagery)} aerial tiles')
    print(f'land {total:.0f} km2, with imagery {covered:.0f} km2 ({100 * covered / total:.2f}%), without {total - covered:.0f} km2')
    print('largest gaps by z8 tile:', [(k, round(v)) for k, v in gaps.most_common(12)])


if __name__ == '__main__':
    main()
