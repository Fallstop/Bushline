"""Build one raster cell (e.g. aerial: z12 tile, zooms 12-18) into a PMTiles archive from local COGs.

Work is split into the cell's blocks (aerial: 64 z15 blocks). Each block job renders the block zoom
and finer and returns float block-zoom arrays per survey; the parent box-averages them down to the
cell zoom, so coarse levels also come from exact area averages, never from decoded AVIF.
"""
from dataclasses import asdict, dataclass
import io
import multiprocessing
import os
import time
from concurrent.futures import ProcessPoolExecutor
import numpy as np
import rasterio
from PIL import AvifImagePlugin, Image, _avif, features
import base as b
import render as r

pmtiles_out = b.native_imagery('pmtiles_out')

AvifImagePlugin.DEFAULT_MAX_THREADS = 1
AvifImagePlugin.DECODE_CODEC_CHOICE = 'dav1d'
# Bump when rendered pixels or archive bytes change; test_coverage's golden cell enforces this.
RENDER_VERSION = 'raster-2'
_open = {}
BLOCK_TIMEOUT_S = int(os.environ.get('BUSHLINE_BLOCK_TIMEOUT_S', '1800'))


@dataclass(frozen=True)
class Spec:
    layer: str
    min_zoom: int  # layer minimum; below cell_zoom the layer has an overview
    cell_zoom: int
    block_zoom: int
    max_zoom: int


AERIAL = Spec('aerial', 12, 12, 15, 18)
SATELLITE = Spec('satellite', 0, 8, 10, 12)
# z13 is Topo50's finest zoom that never upsamples its 4.23 m pixels; z8-z9 come from the overview.
TOPO50 = Spec('topo50', 8, 10, 12, 13)
# z13 (~7 m) is reached by LiDAR's 4 m overview and, nominally, the 8 m base; z5-z9 come from the overview.
ELEVATION = Spec('elevation', 5, 10, 12, 13)
SPECS = {s.layer: s for s in (AERIAL, SATELLITE, TOPO50, ELEVATION)}


def build_key(plan_cell, spec=AERIAL):
    """Hash of everything that determines the cell's bytes; unchanged key ⇒ reuse the cell object."""
    if spec.layer == 'topo50':
        import topo50
        return topo50.build_key(plan_cell, spec)
    if spec.layer == 'elevation':
        import elevation
        return elevation.build_key(plan_cell, spec)
    ident = {
        'spec': asdict(spec), 'cell': [spec.cell_zoom, plan_cell['x'], plan_cell['y']],
        'renderVersion': RENDER_VERSION,
        'pmtilesWriter': b.sha256((b.REPO / 'tooling/native-imagery/pmtiles_out.py').read_bytes()),
        'codec': {'libavif': features.version('avif'), 'codecs': _avif.codec_versions(),
                  'gdal': rasterio.__gdal_version__, 'numpy': np.__version__},
        'encoding': {'options': b.AVIF_OPTIONS,
                     'qualityByZoom': {z: b.QUALITY_BY_ZOOM[z] for z in range(spec.cell_zoom, spec.max_zoom + 1)}},
        'tilePx': b.TILE_PX,
        'surveys': [{k: s[k] for k in ('id', 'priority', 'minZoom', 'maxZoom', 'top', 'level')}
                    | {'items': [i['sha256'] for i in s['items']]} for s in plan_cell['surveys']],
    }
    return b.sha256(b.canonical(ident))


def _init():
    os.environ['GDAL_CACHEMAX'] = os.environ.get('BUSHLINE_GDAL_CACHEMAX', '384')
    os.environ['GDAL_DISABLE_READDIR_ON_OPEN'] = 'EMPTY_DIR'


def _ds(vrt):
    if vrt not in _open:
        _open[vrt] = rasterio.open(vrt, OVERVIEW_LEVEL='NONE')
    return _open[vrt]


def encode(rgba, z):
    buf = io.BytesIO()
    Image.fromarray(rgba).save(buf, format='AVIF', **b.avif_options(z))
    data = buf.getvalue()
    with Image.open(io.BytesIO(data)) as im:
        back = np.asarray(im.convert('RGBA'))
    if back.shape != rgba.shape or not np.array_equal(back[:, :, 3], rgba[:, :, 3]):
        raise RuntimeError(f'z{z}: decoded alpha differs from the rendered alpha')
    return data


def encode_level(layers, z, x0, y0, tiles, stats, drew_all, lat, enc=encode):
    if not layers:
        return
    out, drew = r.composite(layers)
    drew_all.update(drew)
    add_tiles(out, z, x0, y0, tiles, stats, lat, enc)


def add_tiles(out, z, x0, y0, tiles, stats, lat, enc=encode):
    px_m2 = b.ground_m_per_px(z, lat) ** 2
    for zxy, t in r.split(out, z, x0, y0):
        valid = int(np.count_nonzero(t[:, :, 3]))
        if valid == 0:
            continue
        t0 = time.perf_counter()
        data = enc(np.ascontiguousarray(t), z)
        s = stats.setdefault(z, {'tiles': 0, 'bytes': 0, 'validKm2': 0.0, 'encodeS': 0.0})
        s['tiles'] += 1
        s['bytes'] += len(data)
        s['validKm2'] += valid * px_m2 / 1e6
        s['encodeS'] += time.perf_counter() - t0
        tiles[zxy] = data


def block_job(args):
    spec, (bx, by), surveys = args
    bz, mz = spec.block_zoom, spec.max_zoom
    lat = b.merc_to_lonlat(0, (b.tile_bounds(bz, bx, by)[1] + b.tile_bounds(bz, bx, by)[3]) / 2)[1]
    t0 = time.perf_counter()
    per_zoom = {z: [] for z in range(bz, mz + 1)}
    zb = {}
    for s in surveys:
        ds = _ds(s['vrt'])
        # The finest zoom gets its own warp (cubic where it upsamples); the rest box down from one level.
        # A survey visible only below the block zoom (hidden above by a later-starting survey) is
        # still rendered at the block zoom, a downsample, so it can box down to the cell zoom.
        zr = max(bz, min(s['top'], mz - 1))
        f = 1 << (zr - bz)
        a = r.warp(ds, zr, bx * f, by * f, f, s['res'], lat)
        levels = {zr: (a[:, :, :3], a[:, :, 3] == 255)}
        cur = r.to_float(a)
        for z in range(zr - 1, bz - 1, -1):
            cur = r.box(*cur)
            levels[z] = cur
        if s['top'] == mz:
            n = 1 << (mz - bz)
            am = r.warp(ds, mz, bx * n, by * n, n, s['res'], lat)
            levels[mz] = (am[:, :, :3], am[:, :, 3] == 255)
        for z in range(bz, mz + 1):
            if z < s['minZoom']:
                continue
            if z in levels and z <= s['top']:
                per_zoom[z].append((s['id'], levels[z][0], levels[z][1]))
            elif z in levels:
                per_zoom[z].append((s['id'], None, levels[z][1]))
            else:
                top = max(levels)
                per_zoom[z].append((s['id'], None, r.upsample_alpha(levels[top][1], 1 << (z - top))))
        rgb_b, al_b = levels[bz] if zr > bz else r.to_float(a)
        zb[s['id']] = (rgb_b.astype(np.float32), al_b)
    tiles, stats, drew = {}, {}, set()
    for z, layers in per_zoom.items():
        f = 1 << (z - bz)
        encode_level(layers, z, bx * f, by * f, tiles, stats, drew, lat)
    return (bx, by), tiles, stats, drew, zb, time.perf_counter() - t0


def merge(into, stats):
    for z, s in stats.items():
        t = into.setdefault(z, {'tiles': 0, 'bytes': 0, 'validKm2': 0.0, 'encodeS': 0.0})
        for k in t:
            t[k] += s[k]


def build(plan_cell, sources, work, out_dir, workers, spec=AERIAL):
    """sources: {item sha256: local path}. Returns the cell record (object path, hashes, stats).

    For layers with an overview, the cell-zoom composite is also saved as `<object>.npz` for overview.py."""
    if spec.layer == 'topo50':
        import topo50_render
        return topo50_render.build(plan_cell, sources, work, out_dir, workers, spec)
    if spec.layer == 'elevation':
        import elevation
        return elevation.build(plan_cell, sources, work, out_dir, workers, spec)
    t_start = time.perf_counter()
    x, y = plan_cell['x'], plan_cell['y']
    work.mkdir(parents=True, exist_ok=True)
    surveys = []
    for s in plan_cell['surveys']:
        vrt = work / f"{s['id']}.vrt"
        res = r.survey_vrt([sources[i['sha256']] for i in s['items']], s['level'], vrt)
        surveys.append({**{k: s[k] for k in ('id', 'minZoom', 'top')}, 'vrt': str(vrt), 'res': res,
                        'items': s['items']})
    cz, bz = spec.cell_zoom, spec.block_zoom
    f = 1 << (bz - cz)
    jobs = []
    for by in range(y * f, (y + 1) * f):
        for bx in range(x * f, (x + 1) * f):
            w, s_, e, n = b.tile_lonlat_bounds(bz, bx, by)
            hit = [s for s in surveys if any(i['bounds'][0] < e and i['bounds'][2] > w and i['bounds'][1] < n
                                             and i['bounds'][3] > s_ for i in s['items'])]
            if hit:
                jobs.append((spec, (bx, by), [{k: v for k, v in s.items() if k != 'items'} for s in hit]))
    tiles, stats, drew, block_s = {}, {}, set(), []
    size = f * b.TILE_PX
    mosaics = {}
    for (bx, by), t, st, d, zb, secs in run_blocks(block_job, jobs, workers):
        tiles.update(t)
        merge(stats, st)
        drew |= d
        block_s.append(secs)
        ox, oy = (bx - x * f) * b.TILE_PX, (by - y * f) * b.TILE_PX
        for sid, (rgb, al) in zb.items():
            m = mosaics.setdefault(sid, (np.zeros((size, size, 3), np.float32), np.zeros((size, size), bool)))
            m[0][oy:oy + b.TILE_PX, ox:ox + b.TILE_PX] = rgb
            m[1][oy:oy + b.TILE_PX, ox:ox + b.TILE_PX] = al
    lat = (b.tile_lonlat_bounds(cz, x, y)[1] + b.tile_lonlat_bounds(cz, x, y)[3]) / 2
    order = [s['id'] for s in surveys if s['id'] in mosaics]
    composite = None
    for z in range(bz - 1, cz - 1, -1):
        mosaics = {sid: r.box(*m) for sid, m in mosaics.items()}
        layers = [(sid, *mosaics[sid]) for sid in order
                  if next(s for s in surveys if s['id'] == sid)['minZoom'] <= z]
        g = 1 << (z - cz)
        encode_level(layers, z, x * g, y * g, tiles, stats, drew, lat)
        if z == cz and layers and spec.min_zoom < cz:
            composite = r.composite(layers)[0]
    record = {'x': x, 'y': y, 'tiles': len(tiles), 'perZoom': {str(z): stats[z] for z in sorted(stats)},
              'sourceIds': [s['id'] for s in surveys if s['id'] in drew],
              'wallS': 0.0, 'blockSumS': sum(block_s), 'workers': workers}
    return write_cell(record, tiles, composite, out_dir, spec, t_start)


def run_blocks(fn, jobs, workers):
    """fn(job) for every job in worker processes; results in job order."""
    # forkserver: forking the threaded worker process (downloads, heartbeat) can copy a held lock
    # into a child that then deadlocks; the watchdog turns any hang into a retryable cell failure.
    pool = ProcessPoolExecutor(workers, mp_context=multiprocessing.get_context('forkserver'), initializer=_init)
    futures = [pool.submit(fn, job) for job in jobs]
    try:
        results = [f.result(timeout=BLOCK_TIMEOUT_S) for f in futures]
    except BaseException:
        for proc in list(getattr(pool, '_processes', {}).values()):
            proc.kill()
        pool.shutdown(wait=False, cancel_futures=True)
        raise
    pool.shutdown()
    return results


def write_cell(record, tiles, composite, out_dir, spec, t_start):
    """Write the cell archive (and overview input) under its SHA-256 name; completes the record."""
    x, y, cz, bz = record['x'], record['y'], spec.cell_zoom, spec.block_zoom
    if not tiles:
        record['wallS'] = time.perf_counter() - t_start
        return record
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp = out_dir / f'.cell-{x}-{y}-{os.getpid()}.pmtiles'
    bounds = b.tile_lonlat_bounds(cz, x, y)
    centre = ((bounds[0] + bounds[2]) / 2, (bounds[1] + bounds[3]) / 2, bz)
    pmtiles_out.write(tmp, tiles, bounds, centre, {})
    digest = b.sha256_file(tmp)
    with tmp.open('rb') as fh:
        os.fsync(fh.fileno())
    final = out_dir / f'{digest}.pmtiles'
    if composite is not None:  # overview input: installed before the cell so a done cell always has it
        part = out_dir / f'.{digest}.npz.{os.getpid()}'
        with part.open('wb') as fh:
            np.savez_compressed(fh, rgba=composite)
            fh.flush()
            os.fsync(fh.fileno())
        part.replace(out_dir / f'{digest}.npz')
    tmp.replace(final)
    b.fsync_dir(out_dir)
    record.update(sha256=digest, bytes=final.stat().st_size, path=str(final),
                  wallS=time.perf_counter() - t_start)
    return record

