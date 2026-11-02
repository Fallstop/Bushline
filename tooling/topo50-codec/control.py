"""Codec-free controls: RGB error from an 8-bit YCbCr round trip alone and with 2x2 chroma averaging.

Pillow's YCbCr is full-range BT.601; libavif's matrix may differ, so these are approximate floors."""
import sys
from pathlib import Path

import numpy as np
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import OUT, TILE_PX, ZOOMS, load_json, load_rgb, ref_path, save_json  # noqa: E402


def to_rgb(ycc):
    return np.asarray(Image.fromarray(np.floor(ycc + 0.5).clip(0, 255).astype(np.uint8), 'YCbCr').convert('RGB'))


def main():
    tiles = load_json(OUT / 'tiles.json')['tiles']
    out = {}
    for z in ZOOMS:
        sse_rt = sse_420 = n = 0
        for t in (t for t in tiles if t['z'] == z):
            a = load_rgb(ref_path(z, t['sheet'], t['x'], t['y']))
            ycc = np.asarray(Image.fromarray(a).convert('YCbCr')).astype(np.float64)
            sub = ycc.copy()
            h = TILE_PX // 2
            for k in (1, 2):
                s = sub[:, :, k].reshape(h, 2, h, 2).mean(axis=(1, 3))
                sub[:, :, k] = np.repeat(np.repeat(s, 2, 0), 2, 1)
            ref = a.astype(np.float64)
            sse_rt += ((to_rgb(ycc) - ref) ** 2).sum()
            sse_420 += ((to_rgb(sub) - ref) ** 2).sum()
            n += a.size
        out[f'z{z}'] = dict(rmseYccRoundTrip=(sse_rt / n) ** 0.5, rmseChroma2x2NoCodec=(sse_420 / n) ** 0.5)
        print(f'z{z}', out[f'z{z}'])
    save_json(OUT / 'control.json', out)


if __name__ == '__main__':
    main()
