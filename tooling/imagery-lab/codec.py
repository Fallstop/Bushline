"""Single-thread codec jobs and immutable, hash-checked tile checkpoints."""
import hashlib
import json
import resource
import time
from functools import lru_cache
import numpy as np
from PIL import Image, AvifImagePlugin, _avif, features
from lab import ROOT, PUBLIC, WORK, sha, save, overhead

AvifImagePlugin.DEFAULT_MAX_THREADS = 1
AvifImagePlugin.DECODE_CODEC_CHOICE = 'dav1d'


def runtime():
    import platform
    import rasterio
    return dict(python=platform.python_version(), pillow=Image.__version__,
                libavif=_avif.libavif_version, codecs=_avif.codec_versions(),
                libwebp=features.version('webp'), numpy=np.__version__,
                rasterio=rasterio.__version__, gdal=rasterio.__gdal_version__)


def identity():
    paths = [ROOT/'tooling/imagery-lab'/p for p in ('lab.py', 'prepare.py', 'codec.py', 'run.py')]
    paths += [ROOT/'tooling/avif-benchmark/raster.py', ROOT/'tooling/maps/uv.lock', WORK/'prepared.json']
    value = dict(files={p.name: sha(p) for p in paths}, runtime=runtime())
    return hashlib.sha256(json.dumps(value, sort_keys=True).encode()).hexdigest()


@lru_cache(maxsize=2)
def source(section, resolution):
    return np.load(WORK/f'{section}-{resolution}.npy', mmap_mode='r')


def options(mode):
    if mode['codec'] == 'avif':
        return dict(quality=mode['quality'], **mode['encoder'], max_threads=1,
                    codec='aom', range='full', advanced={'a:lossless': '1'},
                    autotiling=False, tile_rows=0, tile_cols=0)
    return dict(quality=mode['quality'], **mode['encoder'], lossless=False,
                exact=True, alpha_quality=100)


def check_file(path, record):
    assert path.stat().st_size == record['bytes'] and sha(path) == record['sha256'], str(path)


def work(job):
    section, mode, x, y, build = job
    size = mode['tileSize']
    rel = f"assets/encoded/{section}/{mode['id']}/{x}-{y}.{mode['extension']}"
    path, checkpoint = PUBLIC/rel, WORK/'tiles'/section/mode['id']/f'{x}-{y}.json'
    if checkpoint.exists():
        r = json.loads(checkpoint.read_text())
        assert r['buildIdentity'] == build, 'Stale checkpoint identity'
        check_file(path, r)
        return r
    started = time.perf_counter()
    a = np.array(source(section, mode['resolutionM'])[y*size:(y+1)*size, x*size:(x+1)*size])
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix('.tmp')
    t = time.perf_counter()
    Image.fromarray(a).save(tmp, format=mode['codec'].upper(), **options(mode))
    encode_s = time.perf_counter()-t
    t = time.perf_counter()
    with Image.open(tmp) as im:
        b = np.array(im.convert('RGBA'))
    decode_s = time.perf_counter()-t
    assert a.shape == b.shape and np.array_equal(a[..., 3], b[..., 3]), 'Alpha changed'
    valid = a[..., 3] > 0
    diff = a[..., :3][valid].astype(np.int32)-b[..., :3][valid].astype(np.int32)
    sse, sae = int(np.square(diff, dtype=np.int64).sum()), int(np.abs(diff).sum())
    tmp.replace(path)
    byte_count = path.stat().st_size
    container = overhead(path.read_bytes(), mode['codec'])
    r = dict(path=rel, x=x, y=y, bytes=byte_count, sha256=sha(path),
             containerOverheadBytes=container, mediaPayloadBytes=byte_count-container,
             encodeS=encode_s, decodeS=decode_s, validPixels=int(valid.sum()),
             rgbSquaredError=sse, rgbAbsoluteError=sae,
             alphaSha256=hashlib.sha256(a[..., 3].tobytes()).hexdigest(),
             buildIdentity=build, taskElapsedS=time.perf_counter()-started,
             workerPeakRssKiB=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss)
    save(checkpoint, r)
    return r
