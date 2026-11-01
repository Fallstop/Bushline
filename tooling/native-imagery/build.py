"""Build the bounded Anchorage aerial PMTiles (AVIF) from the original COGs, then write its manifest."""
import io
import os
import statistics
import time
from concurrent.futures import ProcessPoolExecutor
import numpy as np
import rasterio
from PIL import Image, AvifImagePlugin, _avif, features
import common as c
import pmtiles_out
import render
import sources

AvifImagePlugin.DEFAULT_MAX_THREADS = 1
AvifImagePlugin.DECODE_CODEC_CHOICE = 'dav1d'
WORKERS = 4
_ds = None


def _init(vrt):
    global _ds
    os.environ.setdefault('GDAL_CACHEMAX', '256')
    _ds = sources.open_native(vrt)


def encode(a, z):
    buf = io.BytesIO()
    Image.fromarray(a).save(buf, format='AVIF', **c.options(z))
    return buf.getvalue()


def decode(b):
    with Image.open(io.BytesIO(b)) as im:
        return np.asarray(im.convert('RGBA'))


def job(zxy):
    t0 = time.perf_counter()
    a = render.render(_ds, *zxy)
    t1 = time.perf_counter()
    opaque = int(np.count_nonzero(a[:, :, 3]))
    if opaque == 0:
        return zxy, None, dict(render_s=t1 - t0)
    data = encode(a, zxy[0])
    t2 = time.perf_counter()
    d = decode(data)
    t3 = time.perf_counter()
    if d.shape != a.shape or not np.array_equal(d[:, :, 3], a[:, :, 3]):
        raise RuntimeError(f'{zxy}: decoded alpha differs from the rendered alpha')
    valid = a[:, :, 3] == 255
    err = d[:, :, :3][valid].astype(np.float64) - a[:, :, :3][valid]
    return zxy, data, dict(render_s=t1 - t0, encode_s=t2 - t1, decode_s=t3 - t2, opaque=opaque,
                           bytes=len(data), sha256=__import__('hashlib').sha256(data).hexdigest(),
                           alpha_sha256=__import__('hashlib').sha256(a[:, :, 3].tobytes()).hexdigest(),
                           rgb_rmse=float(np.sqrt((err ** 2).mean())))


def build(dest=None):
    srcs = sources.selected()
    pinned = sources.verify(srcs)
    vrt = sources.mosaic_vrt(srcs)
    jobs = [t for z in range(c.MIN_ZOOM, c.MAX_ZOOM + 1) for t in c.tiles_for(c.BBOX, z)]
    t0 = time.perf_counter()
    with ProcessPoolExecutor(WORKERS, initializer=_init, initargs=(str(vrt),)) as pool:
        results = list(pool.map(job, jobs, chunksize=1))
    wall = time.perf_counter() - t0
    tiles = {zxy: data for zxy, data, _ in results if data is not None}
    stats = {f'{z}/{x}/{y}': s for (z, x, y), _, s in results}
    dest = dest or c.OBJECTS
    dest.mkdir(parents=True, exist_ok=True)
    tmp = dest / 'pack.pmtiles'
    w, s, e, n = c.BBOX
    metadata = dict(name='Bushline aerial imagery · Anchorage', attribution=c.ATTRIBUTION, format='avif',
                    tileSizePx=c.TILE_PX, revision=c.REVISION, type='baselayer')
    header = pmtiles_out.write(tmp, tiles, c.BBOX, ((w + e) / 2, (s + n) / 2, 16), metadata)
    digest = c.sha(tmp)
    final = dest / f'{digest}.pmtiles'
    tmp.replace(final)
    return dict(pinned=pinned, vrt=vrt, tiles=tiles, stats=stats, wall=wall, header=header, path=final, sha256=digest)


def timing(stats):
    def q(key):
        v = sorted(s[key] for s in stats.values() if key in s)
        return dict(n=len(v), median_ms=round(statistics.median(v) * 1000, 2),
                    p95_ms=round(v[min(len(v) - 1, int(0.95 * len(v)))] * 1000, 2), sum_s=round(sum(v), 3))
    return dict(render=q('render_s'), encode=q('encode_s'), decode=q('decode_s'))


def runtime():
    return dict(pillow=Image.__version__, libavif=features.version('avif'), codecs=_avif.codec_versions(),
                rasterio=rasterio.__version__, gdal=rasterio.__gdal_version__, numpy=np.__version__,
                workers=WORKERS, codec_threads=1, cpu=_cpu())


def _cpu():
    try:
        for line in open('/proc/cpuinfo'):
            if line.startswith('model name'):
                return f"{line.split(':', 1)[1].strip()}, {os.cpu_count()} logical CPUs"
    except OSError:
        pass
    return f'{os.cpu_count()} logical CPUs'


def restore():
    """Rebuild into scratch and install only if the bytes equal the committed manifest's pin."""
    import json
    o = json.loads(c.MANIFEST.read_text())['object']
    r = build(c.WORK / 'restore')
    if r['sha256'] != o['sha256'] or r['path'].stat().st_size != o['bytes']:
        raise SystemExit(f"Rebuilt {r['sha256']} does not match the pinned {o['sha256']}; nothing installed")
    target = c.ROOT / o['localPath']
    target.parent.mkdir(parents=True, exist_ok=True)
    r['path'].replace(target)
    print(f'Restored {target.relative_to(c.ROOT)} ({o["bytes"]:,} bytes), SHA-256 matches the manifest')


def rebuild():
    import manifest
    r = build()
    for old in c.OBJECTS.glob('*.pmtiles'):
        if old != r['path']:
            old.unlink()
    manifest.write(r, timing(r['stats']), runtime())
    print(f"{r['path'].name}: {r['path'].stat().st_size:,} bytes, {len(r['tiles'])} tiles, {r['wall']:.1f} s")


if __name__ == '__main__':
    import sys
    restore() if '--restore' in sys.argv[1:] else rebuild()
