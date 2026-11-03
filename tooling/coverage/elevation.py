"""National elevation layer `elevation`: Terrain-RGB lossless WebP, z5-z13, from the pinned DEM lock.

Cells are z10 tiles (zooms 10-13) built in z12 blocks; z5-z9 come from an overview of the saved z10
heights. Sources composite in basemaps-config elevation.json order (later on top): 1 m LiDAR read from
its 4 m overview, over the national 8 m contour DEM, which is always kept as the base so no LiDAR gap
or nodata hole is left empty.
"""
from dataclasses import asdict
import os
import time
import numpy as np
import PIL
import rasterio
from PIL import features
from pmtiles.tile import TileType
from shapely.geometry import box as bbox_poly
import base as b
import cell
import elevation_render as er

pmtiles_out = b.native_imagery('pmtiles_out')
# Bump when heights, encoding, cell or overview bytes change; test_elevation pins a golden cell and overview.
RENDER_VERSION = 'dem-1'
_open = {}


def encoding():
    return {'tileType': 'webp', 'webp': er.WEBP, 'terrainRgb': {'baseShift': er.BASE_SHIFT, 'interval': er.INTERVAL},
            'nodata': 'alpha 0 over the 0 m colour'}


def build_key(plan_cell, spec):
    ident = {
        'spec': asdict(spec), 'cell': [spec.cell_zoom, plan_cell['x'], plan_cell['y']],
        'renderVersion': RENDER_VERSION,
        'pmtilesWriter': b.sha256((b.REPO / 'tooling/native-imagery/pmtiles_out.py').read_bytes()),
        'codec': {'webp': features.version('webp'), 'pillow': PIL.__version__, 'gdal': rasterio.__gdal_version__,
                  'numpy': np.__version__},
        'encoding': encoding(), 'tilePx': b.TILE_PX,
        'surveys': [{k: s[k] for k in ('id', 'priority', 'level')} | {'items': [i['sha256'] for i in s['items']]}
                    for s in plan_cell['surveys']],
    }
    return b.sha256(b.canonical(ident))


def plan(region, spec):
    """(lock, cells) like plan.py's aerial path, with the 8 m base added wherever pruning dropped it."""
    import plan as planner
    import stac
    lock = stac.load_lock(region['lock'])
    surveys = lock['surveys']
    base = next(s for s in surveys if s['product'] == 'dem_8m')
    cells = []
    for (x, y), meta in sorted(planner.cells_for(region, spec, surveys).items()):
        c = planner.plan_cell(x, y, meta, surveys, spec)
        if not any(s['id'] == base['id'] for s in c['surveys']):
            w, s_, e, n = b.tile_lonlat_bounds(spec.cell_zoom, x, y)
            items = stac.items(base, within=bbox_poly(w, s_, e, n).buffer(1e-3))
            if items:
                c['surveys'].append({
                    'id': base['id'], 'priority': base['priority'], 'minZoom': spec.min_zoom,
                    'maxZoom': spec.max_zoom, 'top': spec.max_zoom, 'resolutionMetres': base['resolutionMetres'],
                    'level': planner.read_level(base['resolutionMetres'], spec.max_zoom, s_),
                    'items': [{'id': it['id'], 'url': it['url'], 'sha256': it['sha256'],
                               'bounds': list(it['geometry'].bounds)} for it in items]})
        c['surveys'].sort(key=lambda s: -s['priority'])
        cells.append(c)
    return lock, cells


def _ds(vrt):
    if vrt not in _open:
        _open[vrt] = rasterio.open(vrt, OVERVIEW_LEVEL='NONE')
    return _open[vrt]


def _centre_lat(z, x, y):
    w, s, e, n = b.tile_lonlat_bounds(z, x, y)
    return (s + n) / 2


def add(h, z, x0, y0, tiles, stats, lat):
    cell.add_tiles(er.terrain_rgb(h), z, x0, y0, tiles, stats, lat, er.encode)


def block_job(args):
    """Composite one block at the max zoom; encode it and the block zoom; return the block-zoom heights."""
    spec, (bx, by), surveys = args
    t0 = time.perf_counter()
    bz, mz = spec.block_zoom, spec.max_zoom
    n = 1 << (mz - bz)
    lat = _centre_lat(bz, bx, by)
    h = np.full((n * b.TILE_PX, n * b.TILE_PX), np.nan, np.float32)
    drew = set()
    for s in surveys:  # priority order, highest first
        heights, valid = er.warp(_ds(s['vrt']), mz, bx * n, by * n, n, s['res'], lat)
        if er.take(h, heights, valid):
            drew.add(s['id'])
        if not np.isnan(h).any():
            break
    tiles, stats = {}, {}
    add(h, mz, bx * n, by * n, tiles, stats, lat)
    for z in range(mz - 1, bz - 1, -1):
        h = er.box(h)
        g = 1 << (z - bz)
        add(h, z, bx * g, by * g, tiles, stats, lat)
    return (bx, by), tiles, stats, drew, h, time.perf_counter() - t0


def build(plan_cell, sources, work, out_dir, workers, spec):
    t_start = time.perf_counter()
    x, y = plan_cell['x'], plan_cell['y']
    work.mkdir(parents=True, exist_ok=True)
    surveys = []
    for s in plan_cell['surveys']:
        vrt = work / f"{s['id']}.vrt"
        res = er.dem_vrt([sources[i['sha256']] for i in s['items']], s['level'], vrt)
        surveys.append({'id': s['id'], 'vrt': str(vrt), 'res': res, 'items': s['items']})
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
    mosaic = np.full((f * b.TILE_PX, f * b.TILE_PX), np.nan, np.float32)
    for (bx, by), t, st, d, hb, secs in cell.run_blocks(block_job, jobs, workers):
        tiles.update(t)
        cell.merge(stats, st)
        drew |= d
        block_s.append(secs)
        ox, oy = (bx - x * f) * b.TILE_PX, (by - y * f) * b.TILE_PX
        mosaic[oy:oy + b.TILE_PX, ox:ox + b.TILE_PX] = hb
    lat = _centre_lat(cz, x, y)
    for z in range(bz - 1, cz - 1, -1):
        mosaic = er.box(mosaic)
        g = 1 << (z - cz)
        add(mosaic, z, x * g, y * g, tiles, stats, lat)
    record = {'x': x, 'y': y, 'tiles': len(tiles), 'perZoom': {str(z): stats[z] for z in sorted(stats)},
              'sourceIds': [s['id'] for s in surveys if s['id'] in drew],
              'wallS': 0.0, 'blockSumS': sum(block_s), 'workers': workers}
    return write(record, tiles, mosaic, out_dir, spec, t_start)


def write_archive(path, tiles, bounds, centre):
    pmtiles_out.write(path, tiles, bounds, centre, {})
    with path.open('r+b') as fh:  # the shared writer stamps AVIF; byte 99 of a PMTiles v3 header is the tile type
        fh.seek(99)
        fh.write(bytes([TileType.WEBP.value]))
        fh.flush()
        os.fsync(fh.fileno())


def write(record, tiles, heights, out_dir, spec, t_start):
    """Cell archive under its SHA-256 name, with the cell-zoom heights beside it for the overview."""
    x, y, cz = record['x'], record['y'], spec.cell_zoom
    if not tiles:
        record['wallS'] = time.perf_counter() - t_start
        return record
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp = out_dir / f'.cell-{x}-{y}-{os.getpid()}.pmtiles'
    bounds = b.tile_lonlat_bounds(cz, x, y)
    write_archive(tmp, tiles, bounds, ((bounds[0] + bounds[2]) / 2, (bounds[1] + bounds[3]) / 2, spec.block_zoom))
    digest = b.sha256_file(tmp)
    final = out_dir / f'{digest}.pmtiles'
    part = out_dir / f'.{digest}.npz.{os.getpid()}'
    with part.open('wb') as fh:
        np.savez_compressed(fh, height=heights)
        fh.flush()
        os.fsync(fh.fileno())
    part.replace(out_dir / f'{digest}.npz')
    tmp.replace(final)
    b.fsync_dir(out_dir)
    record.update(sha256=digest, bytes=final.stat().st_size, path=str(final), wallS=time.perf_counter() - t_start)
    return record


def overview_key(spec, cell_keys):
    return b.sha256(b.canonical({'overviewOf': sorted(cell_keys), 'renderVersion': RENDER_VERSION,
                                 'encoding': encoding(), 'zooms': [spec.min_zoom, spec.cell_zoom - 1]}))


def build_overview(spec, records, out_dir):
    """z5-z9 from the cells' saved z10 heights, by the same valid-children mean."""
    px = b.TILE_PX
    level = {(r['x'], r['y']): np.load(out_dir / f"{r['sha256']}.npz")['height'] for r in records}
    tiles, stats = {}, {}
    for z in range(spec.cell_zoom - 1, spec.min_zoom - 1, -1):
        parents = {}
        for (x, y) in sorted({(x >> 1, y >> 1) for x, y in level}):
            h = np.full((2 * px, 2 * px), np.nan, np.float32)
            for dx in (0, 1):
                for dy in (0, 1):
                    child = level.get((2 * x + dx, 2 * y + dy))
                    if child is not None:
                        h[dy * px:(dy + 1) * px, dx * px:(dx + 1) * px] = child
            p = er.box(h)
            if np.isnan(p).all():
                continue
            parents[(x, y)] = p
            add(p, z, x, y, tiles, stats, _centre_lat(z, x, y))
        level = parents
    tmp = out_dir / '.overview.pmtiles'
    ks = sorted(tiles)
    w = min(b.tile_lonlat_bounds(*k)[0] for k in ks)
    s_ = min(b.tile_lonlat_bounds(*k)[1] for k in ks)
    e = max(b.tile_lonlat_bounds(*k)[2] for k in ks)
    n = max(b.tile_lonlat_bounds(*k)[3] for k in ks)
    write_archive(tmp, tiles, (w, s_, e, n), ((w + e) / 2, (s_ + n) / 2, spec.min_zoom))
    digest = b.sha256_file(tmp)
    final = out_dir / f'{digest}.pmtiles'
    tmp.replace(final)
    b.fsync_dir(out_dir)
    return final, digest, {str(z): {k: v for k, v in s.items() if k in ('tiles', 'bytes')} for z, s in stats.items()}
