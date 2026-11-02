"""Encode every reference tile in every mode, verify decodes and record bytes, timings and RGB error."""
import argparse
import sys
import time
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
from PIL import __version__ as PIL_VERSION
from PIL import features

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import MODES, OUT, TILE_PX, av1c_chroma, decode, enc_path, encode, load_json, load_rgb, ref_path, save_json  # noqa: E402


def run_tile(tile):
    z, sheet, x, y = tile['z'], tile['sheet'], tile['x'], tile['y']
    ref = load_rgb(ref_path(z, sheet, x, y))
    rows = []
    for mode, m in MODES.items():
        data, enc_s = encode(mode, ref)
        rgb, dec_s, size, im_mode = decode(data)
        assert size == (TILE_PX, TILE_PX) and rgb.shape == ref.shape, (mode, tile, size)
        diff = rgb.astype(np.int16) - ref.astype(np.int16)
        if m.get('lossless'):
            assert not diff.any(), (mode, tile)
        chroma = av1c_chroma(data) if m['fmt'] == 'AVIF' else None
        if chroma:
            want = 1 if m['opts']['subsampling'] == '4:2:0' else 0
            assert chroma['ssx'] == want and chroma['ssy'] == want and not chroma['highBitdepth'], (mode, chroma)
        p = enc_path(mode, z, sheet, x, y)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)
        d = diff.astype(np.float64)
        rows.append(dict(mode=mode, sheet=sheet, z=z, x=x, y=y, bytes=len(data), encodeS=enc_s, decodeS=dec_s,
                         decodedMode=im_mode, av1c=chroma, sse=float((d * d).sum()), sae=float(np.abs(d).sum()),
                         maxAbs=int(np.abs(diff).max()), values=int(d.size),
                         over8=int((np.abs(diff).max(axis=2) > 8).sum()), pixels=int(ref.shape[0] * ref.shape[1])))
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--workers', type=int, default=4)
    args = ap.parse_args()
    assert 1 <= args.workers <= 4
    tiles = load_json(OUT / 'tiles.json')['tiles']
    t0 = time.perf_counter()
    rows = []
    with ProcessPoolExecutor(args.workers) as pool:
        for i, r in enumerate(pool.map(run_tile, tiles, chunksize=1)):
            rows += r
            if i % 20 == 0:
                print(f'{i + 1}/{len(tiles)} tiles, {time.perf_counter() - t0:.0f} s', flush=True)
    wall = time.perf_counter() - t0
    save_json(OUT / 'results.json', dict(
        rows=rows, wallS=wall, workers=args.workers, measuredAt=time.strftime('%Y-%m-%dT%H:%M:%S%z'),
        pillow=PIL_VERSION, libavif=features.version('avif'), libwebp=features.version('webp'),
        modes={k: dict(label=v['label'], fmt=v['fmt'], opts=v['opts']) for k, v in MODES.items()}))
    print(f'{len(rows)} encodes in {wall:.1f} s wall', flush=True)


if __name__ == '__main__':
    main()
