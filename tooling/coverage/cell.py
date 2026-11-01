"""Build one aerial cell (z12 tile, zooms 12-18) into a PMTiles archive from local source COGs.

Work is split into the 64 z15 blocks of the cell. Each block job renders z15-z18 and returns its
float z15 arrays per survey; the parent assembles them into z14-z12 so coarse levels also come from
exact area averages, never from decoded AVIF.
"""
import io
import os
import sys
import time
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path
import numpy as np
import rasterio
from PIL import AvifImagePlugin, Image, _avif, features
import base as b
import render as r

sys.path.insert(0, str(b.REPO / 'tooling/native-imagery'))
import pmtiles_out  # noqa: E402  (shared deterministic PMTiles writer)

AvifImagePlugin.DEFAULT_MAX_THREADS = 1
AvifImagePlugin.DECODE_CODEC_CHOICE = 'dav1d'
BLOCK_ZOOM = 15
CODE = ('base.py', 'render.py', 'cell.py')
_open = {}


def build_key(plan_cell):
    """Hash of everything that determines the cell's bytes; unchanged key ⇒ reuse the cell object."""
    here = Path(__file__).parent
    ident = {
        'layer': 'aerial', 'cell': [b.CELL_ZOOM, plan_cell['x'], plan_cell['y']],
        'code': {n: b.sha256((here / n).read_bytes()) for n in CODE},
        'pmtilesWriter': b.sha256((b.REPO / 'tooling/native-imagery/pmtiles_out.py').read_bytes()),
        'codec': {'libavif': features.version('avif'), 'codecs': _avif.codec_versions(),
                  'gdal': rasterio.__gdal_version__, 'numpy': np.__version__},
        'encoding': {'options': b.AVIF_OPTIONS, 'qualityByZoom': b.QUALITY_BY_ZOOM},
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


def encode_level(layers, z, x0, y0, tiles, stats, drew_all, lat):
    if not layers:
        return
    out, drew = r.composite(layers)
    drew_all.update(drew)
    px_m2 = b.ground_m_per_px(z, lat) ** 2
    for zxy, t in r.split(out, z, x0, y0):
        valid = int(np.count_nonzero(t[:, :, 3]))
        if valid == 0:
            continue
        t0 = time.perf_counter()
        data = encode(np.ascontiguousarray(t), z)
        s = stats.setdefault(z, {'tiles': 0, 'bytes': 0, 'validKm2': 0.0, 'encodeS': 0.0})
        s['tiles'] += 1
        s['bytes'] += len(data)
        s['validKm2'] += valid * px_m2 / 1e6
        s['encodeS'] += time.perf_counter() - t0
        tiles[zxy] = data


def block_job(args):
    (bx, by), surveys = args
    lat = b.merc_to_lonlat(0, (b.tile_bounds(BLOCK_ZOOM, bx, by)[1] + b.tile_bounds(BLOCK_ZOOM, bx, by)[3]) / 2)[1]
    t0 = time.perf_counter()
    per_zoom = {z: [] for z in range(BLOCK_ZOOM, b.MAX_ZOOM + 1)}
    z15 = {}
    for s in surveys:
        ds = _ds(s['vrt'])
        zr = min(s['top'], 17)
        f = 1 << (zr - BLOCK_ZOOM)
        a = r.warp(ds, zr, bx * f, by * f, f, s['res'], lat)
        levels = {zr: (a[:, :, :3], a[:, :, 3] == 255)}
        cur = r.to_float(a)
        for z in range(zr - 1, BLOCK_ZOOM - 1, -1):
            cur = r.box(*cur)
            levels[z] = cur
        if s['top'] == 18:
            a18 = r.warp(ds, 18, bx * 8, by * 8, 8, s['res'], lat)
            levels[18] = (a18[:, :, :3], a18[:, :, 3] == 255)
        for z in range(BLOCK_ZOOM, b.MAX_ZOOM + 1):
            if z < s['minZoom']:
                continue
            if z in levels:
                per_zoom[z].append((s['id'], levels[z][0], levels[z][1]))
            else:
                top = max(levels)
                per_zoom[z].append((s['id'], None, r.upsample_alpha(levels[top][1], 1 << (z - top))))
        rgb15, al15 = levels[BLOCK_ZOOM] if zr > BLOCK_ZOOM else r.to_float(a)
        z15[s['id']] = (rgb15.astype(np.float32), al15)
    tiles, stats, drew = {}, {}, set()
    for z, layers in per_zoom.items():
        f = 1 << (z - BLOCK_ZOOM)
        encode_level(layers, z, bx * f, by * f, tiles, stats, drew, lat)
    return (bx, by), tiles, stats, drew, z15, time.perf_counter() - t0


def merge(into, stats):
    for z, s in stats.items():
        t = into.setdefault(z, {'tiles': 0, 'bytes': 0, 'validKm2': 0.0, 'encodeS': 0.0})
        for k in t:
            t[k] += s[k]


def build(plan_cell, sources, work, out_dir, workers):
    """sources: {item sha256: local path}. Returns the cell record (object path, hashes, stats)."""
    t_start = time.perf_counter()
    x, y = plan_cell['x'], plan_cell['y']
    work.mkdir(parents=True, exist_ok=True)
    surveys = []
    for s in plan_cell['surveys']:
        vrt = work / f"{s['id']}.vrt"
        res = r.survey_vrt([sources[i['sha256']] for i in s['items']], s['level'], vrt)
        surveys.append({**{k: s[k] for k in ('id', 'minZoom', 'top')}, 'vrt': str(vrt), 'res': res,
                        'items': s['items']})
    f = 1 << (BLOCK_ZOOM - b.CELL_ZOOM)
    jobs = []
    for by in range(y * f, (y + 1) * f):
        for bx in range(x * f, (x + 1) * f):
            w, s_, e, n = b.tile_lonlat_bounds(BLOCK_ZOOM, bx, by)
            hit = [s for s in surveys if any(i['bounds'][0] < e and i['bounds'][2] > w and i['bounds'][1] < n
                                             and i['bounds'][3] > s_ for i in s['items'])]
            if hit:
                jobs.append(((bx, by), [{k: v for k, v in s.items() if k != 'items'} for s in hit]))
    tiles, stats, drew, block_s = {}, {}, set(), []
    size = f * b.TILE_PX
    mosaics = {}
    with ProcessPoolExecutor(workers, initializer=_init) as pool:
        for (bx, by), t, st, d, z15, secs in pool.map(block_job, jobs, chunksize=1):
            tiles.update(t)
            merge(stats, st)
            drew |= d
            block_s.append(secs)
            ox, oy = (bx - x * f) * b.TILE_PX, (by - y * f) * b.TILE_PX
            for sid, (rgb, al) in z15.items():
                m = mosaics.setdefault(sid, (np.zeros((size, size, 3), np.float32), np.zeros((size, size), bool)))
                m[0][oy:oy + b.TILE_PX, ox:ox + b.TILE_PX] = rgb
                m[1][oy:oy + b.TILE_PX, ox:ox + b.TILE_PX] = al
    lat = (b.tile_lonlat_bounds(b.CELL_ZOOM, x, y)[1] + b.tile_lonlat_bounds(b.CELL_ZOOM, x, y)[3]) / 2
    order = [s['id'] for s in surveys if s['id'] in mosaics]
    for z in range(BLOCK_ZOOM - 1, b.CELL_ZOOM - 1, -1):
        mosaics = {sid: r.box(*m) for sid, m in mosaics.items()}
        layers = [(sid, *mosaics[sid]) for sid in order
                  if next(s for s in surveys if s['id'] == sid)['minZoom'] <= z]
        g = 1 << (z - b.CELL_ZOOM)
        encode_level(layers, z, x * g, y * g, tiles, stats, drew, lat)
    record = {'x': x, 'y': y, 'tiles': len(tiles), 'perZoom': {str(z): stats[z] for z in sorted(stats)},
              'sourceIds': [s['id'] for s in surveys if s['id'] in drew],
              'wallS': 0.0, 'blockSumS': sum(block_s), 'workers': workers}
    if not tiles:
        record['wallS'] = time.perf_counter() - t_start
        return record
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp = out_dir / f'.cell-{x}-{y}-{os.getpid()}.pmtiles'
    bounds = b.tile_lonlat_bounds(b.CELL_ZOOM, x, y)
    centre = ((bounds[0] + bounds[2]) / 2, (bounds[1] + bounds[3]) / 2, 15)
    pmtiles_out.write(tmp, tiles, bounds, centre, {})
    digest = b.sha256_file(tmp)
    with tmp.open('rb') as fh:
        os.fsync(fh.fileno())
    final = out_dir / f'{digest}.pmtiles'
    tmp.replace(final)
    record.update(sha256=digest, bytes=final.stat().st_size, path=str(final),
                  wallS=time.perf_counter() - t_start)
    return record

