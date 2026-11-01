"""Offline golden extraction from immutable terrain objects using the reviewed decoder."""
import argparse
import base64
import gzip
import hashlib
import json
from pathlib import Path
import random
import struct
import sys

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / 'tooling/terrain'))
from decoder import Grid, checked_bytes


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--write-resources', action='store_true')
    parser.add_argument('--full-output', type=Path)
    args = parser.parse_args()
    manifest = json.loads((ROOT / 'data/anchorage-terrain/manifest.json').read_text())
    product = next(p for p in manifest['grids'] if p['id'] == 'nzvd2016-501-dm')
    bounds = manifest['heightContract']['bounds']
    grid = Grid(ROOT, product, bounds)
    assert product['horizontalCrs'] == 'EPSG:4167' and product['verticalCrs'] == 'EPSG:7839'
    assert product['encoding'] == '<i2' and product['byteOrder'] == 'little'
    assert manifest['heightContract']['rowOrder'] == 'south-to-north'
    assert sum(grid.post(r, c) is not None for r in range(grid.height)
               for c in range(grid.width)) == product['validPosts']

    def position(row, col):
        return (bounds[0] + col / (grid.width - 1) * (bounds[2] - bounds[0]),
                bounds[1] + row / (grid.height - 1) * (bounds[3] - bounds[1]))

    if args.write_resources:
        coastal = next((r, c) for r in range(4, grid.height - 9) for c in range(4, grid.width - 9)
                       if 0 < sum(grid.post(r+dy, c+dx) is not None
                                  for dy, dx in [(0, 0), (0, 1), (1, 0), (1, 1)]) < 4)
        lowest = min((grid.post(r, c), r, c) for r in range(grid.height) for c in range(grid.width)
                     if grid.post(r, c) is not None)
        offsets = [(126, 106), (276, 86), (416, 396), coastal,
                   (min(max(0, lowest[1]-4), grid.height-9), min(max(0, lowest[2]-4), grid.width-9))]
        patches = []
        for row, col in offsets:
            indices = [(row+r)*grid.width+col+c for r in range(9) for c in range(9)]
            heights = struct.pack('<81h', *(grid.values[i] for i in indices))
            mask = bytearray(11)
            for j, i in enumerate(indices):
                if grid.mask[i//8] & (1 << (i % 8)):
                    mask[j//8] |= 1 << (j % 8)
            west, south = position(row, col)
            east, north = position(row+8, col+8)
            samples = []
            queries = [(r, c) for r in range(9) for c in range(9)]
            queries += [(r+.37, c+.61) for r in range(8) for c in range(8)]
            for r, c in queries:
                lon, lat = position(row+r, col+c)
                samples.append([lon, lat, grid.sample(lon, lat)])
            patches.append(dict(row=row, column=col, bounds=[west, south, east, north],
                                heights=base64.b64encode(heights).decode(),
                                mask=base64.b64encode(mask).decode(), samples=samples))
        result = dict(fixtureId=manifest['fixtureId'], product=product,
                      attribution=manifest['attribution'], bounds=bounds, patches=patches,
                      referenceDecoderSha256=hashlib.sha256((ROOT/'tooling/terrain/decoder.py').read_bytes()).hexdigest())
        dest = ROOT/'shared/src/jvmTest/resources/elevation/anchorage-golden.json'
        dest.write_text(json.dumps(result, ensure_ascii=False, separators=(',', ':')) + '\n')
        print(f'{dest}: {dest.stat().st_size} bytes; lowest post {lowest}')
    if args.full_output:
        rng = random.Random(41677839)
        raw_height = gzip.decompress(checked_bytes(ROOT, product['height']))
        assert len(raw_height) == product['decodedHeightBytes']
        with args.full_output.open('w') as out:
            out.write('longitude,latitude,nzvd2016_metres\n')
            queries = ((r, c) for r in range(grid.height) for c in range(grid.width))
            for row, col in queries:
                lon, lat = position(row, col)
                value = grid.sample(lon, lat)
                out.write(f'{lon!r},{lat!r},{"missing" if value is None else repr(value)}\n')
            for _ in range(5000):
                lon, lat = position(rng.uniform(-1, grid.height), rng.uniform(-1, grid.width))
                value = grid.sample(lon, lat)
                out.write(f'{lon!r},{lat!r},{"missing" if value is None else repr(value)}\n')
        print(f'{args.full_output}: {grid.width*grid.height+5000} Python reference queries')


if __name__ == '__main__':
    main()
