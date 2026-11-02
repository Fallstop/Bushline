"""Re-encode Topo50AvifTest's tiles with the national encoder and write their desktop-decode expectations.

Run from the repo root: uv run --offline --no-sync --project tooling/maps python -I tooling/topo50-codec/android_tiles.py
Reads each tile's lossless `<name>.png` in the test assets; writes `<name>.avif` (`topo50.encode`, exactly as
the pipeline publishes it), `<name>-desktop.png` (a 128 × 128 sample of the desktop decode, as the codec study
viewed it: libavif's default bilinear chroma upsampling), `<name>-nearest.png` (the same sample of `avifdec -u nearest`,
nearest-neighbour chroma, which the Android 16 platform decoder was measured to match) and `expected.json`.
"""
import io
import json
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image, _avif, features

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tooling/coverage'))
import topo50  # noqa: E402

ASSETS = ROOT / 'androidApp/src/androidTest/assets/topo50'
TILES = ['13-7967-5200', '13-8073-5129']
# Probe pixels, as in Topo50Tiles.kt: thin features where chroma handling shows most.
PROBES = {
    '13-7967-5200': [(98, 385), (220, 276), (168, 262), (491, 141), (361, 432), (287, 241), (413, 474), (448, 163)],
    '13-8073-5129': [(44, 329), (198, 314), (430, 300), (475, 190), (314, 405), (267, 317), (98, 401), (109, 460)],
}
STEP = 4


def sample_xy(n=512 // STEP):
    """Sample (i, j) is texel (4i + j % 4, 4j + i % 4): one texel per 4 × 4 block, every phase equally often,
    so both positions of each 2 × 2 chroma block are covered."""
    i, j = np.meshgrid(np.arange(n), np.arange(n))  # i varies along x
    return STEP * i + j % STEP, STEP * j + i % STEP


def rmse(a, b):
    return float(np.sqrt(((a.astype(float) - b.astype(float)) ** 2).mean()))


def avifdec_nearest(data):
    with tempfile.TemporaryDirectory() as d:
        (Path(d) / 'in.avif').write_bytes(data)
        subprocess.run(['avifdec', '-j', '1', '-u', 'nearest', 'in.avif', 'out.png'], cwd=d, check=True, capture_output=True)
        return np.asarray(Image.open(Path(d) / 'out.png').convert('RGB'))


def main():
    out = {'encoder': f'tooling/coverage/topo50.py {topo50.RENDER_VERSION} {topo50.OPTIONS}',
           'decoder': f'Pillow {Image.__version__}, libavif {features.version("avif")}, {_avif.codec_versions()}',
           'nearest': subprocess.run(['avifdec', '--version'], capture_output=True, text=True).stdout.splitlines()[0],
           'sample': f'texel ({STEP}i + j % {STEP}, {STEP}j + i % {STEP}) at sample pixel (i, j)', 'tiles': {}}
    xs, ys = sample_xy()
    for name in TILES:
        ref = np.asarray(Image.open(ASSETS / f'{name}.png').convert('RGB'))
        data = topo50.encode(np.dstack([ref, np.full(ref.shape[:2], 255, np.uint8)]), 13)
        assert topo50.av1c(data) == (0, 1, 1), topo50.av1c(data)
        (ASSETS / f'{name}.avif').write_bytes(data)
        dec = np.asarray(Image.open(io.BytesIO(data)).convert('RGB'))
        near = avifdec_nearest(data)
        for suffix, im in (('desktop', dec), ('nearest', near)):
            Image.fromarray(np.ascontiguousarray(im[ys, xs])).save(ASSETS / f'{name}-{suffix}.png', optimize=True)
        out['tiles'][name] = {
            'avifBytes': len(data),
            'desktopVsReference': {'rmse': round(rmse(dec, ref), 2), 'sampleRmse': round(rmse(dec[ys, xs], ref[ys, xs]), 2),
                                   'max': int(np.abs(dec.astype(int) - ref).max())},
            'nearestVsReference': {'rmse': round(rmse(near, ref), 2)},
            'nearestVsDesktop': {'rmse': round(rmse(near, dec), 2), 'max': int(np.abs(near.astype(int) - dec).max())},
            'probes': [{'x': x, 'y': y, 'desktop': dec[y, x].tolist(), 'nearest': near[y, x].tolist(), 'reference': ref[y, x].tolist()} for x, y in PROBES[name]],
        }
        print(name, {k: v for k, v in out['tiles'][name].items() if k != 'probes'})
    (ASSETS / 'expected.json').write_text(json.dumps(out, indent=1) + '\n')


if __name__ == '__main__':
    main()
