"""Render one Topo50 cell (z10 tile, zooms 10-13) from local sheet GeoTIFFs.

Sheets are not on one pixel grid, so each is warped on its own into each z12 block's z13 pixels and
the results are summed: colour premultiplied by the sheet's claim mask, and the mask, both
area-averaged with GDAL `average`. Colour is their ratio, an area average of claimed source pixels,
so sheet joins need no seam rule. Claims are disjoint (topo50.claims), so the sum does not depend on
order. A pixel is opaque only if it lies wholly inside the union of claims, decided from geometry;
colour under alpha 0 is black (render.composite). Coarser zooms are 2×2 box averages of the z13 floats.
"""
import math
import time
import numpy as np
import rasterio
import shapely
from affine import Affine
from rasterio import features
from rasterio.enums import Resampling
from rasterio.warp import reproject, transform_geom
from rasterio.windows import Window
from shapely import wkt
from shapely.geometry import box as bbox_poly, mapping, shape
import base as b
import cell
import render as r
import topo50

MARGIN_PX = 16  # source pixels read beyond a block: frame replication plus the warp's source footprint


def merc_bounds(z, x0, y0, n):
    left, _, _, top = b.tile_bounds(z, x0, y0)
    _, bottom, right, _ = b.tile_bounds(z, x0 + n - 1, y0 + n - 1)
    return left, bottom, right, top


def to_nztm(bounds_merc):
    ring = shapely.segmentize(bbox_poly(*bounds_merc), 100)
    return shape(transform_geom('EPSG:3857', 'EPSG:2193', mapping(ring), precision=-1))


def full_support(union_nztm, dst_transform, size):
    """Pixels wholly inside the union: centre inside and not touched by its boundary."""
    geom = transform_geom('EPSG:2193', 'EPSG:3857', mapping(shapely.segmentize(union_nztm, 100)), precision=-1)
    inside = features.geometry_mask([geom], (size, size), dst_transform, invert=True)
    edge = features.geometry_mask([mapping(shape(geom).boundary)], (size, size), dst_transform,
                                  all_touched=True, invert=True)
    return inside & ~edge


def read_window(ds, area):
    """uint8 RGB of the sheet pixels under `area` plus MARGIN_PX, zero outside the raster; and its transform."""
    inv = ~ds.transform
    cols, rows = zip(*(inv @ xy for xy in area.exterior.coords))
    c0, r0 = math.floor(min(cols)) - MARGIN_PX, math.floor(min(rows)) - MARGIN_PX
    c1, r1 = math.ceil(max(cols)) + MARGIN_PX, math.ceil(max(rows)) + MARGIN_PX
    out = np.zeros((3, r1 - r0, c1 - c0), np.uint8)
    rc0, rr0, rc1, rr1 = max(c0, 0), max(r0, 0), min(c1, ds.width), min(r1, ds.height)
    if rc1 > rc0 and rr1 > rr0:
        out[:, rr0 - r0:rr1 - r0, rc0 - c0:rc1 - c0] = ds.read(window=Window(rc0, rr0, rc1 - rc0, rr1 - rr0))
    return out, ds.transform @ Affine.translation(c0, r0)


def shifted(a, dy, dx):
    """out[..., y, x] = a[..., y + dy, x + dx], zero beyond the edge."""
    out = np.zeros_like(a)
    h, w = a.shape[-2:]
    out[..., max(-dy, 0):h - max(dy, 0), max(-dx, 0):w - max(dx, 0)] = \
        a[..., max(dy, 0):h - max(-dy, 0), max(dx, 0):w - max(-dx, 0)]
    return out


def deframe(rgb, transform, footprint, res):
    """Replace neat-line pixels (topo50.FRAME_M) by the nearest clean pixel of the same sheet."""
    have = features.geometry_mask([mapping(topo50.clean_area(footprint))], rgb.shape[1:], transform, invert=True)
    out = rgb.copy()
    for _ in range(math.ceil(max(topo50.FRAME_M.values()) / res) + 2):
        for dy, dx in ((0, 1), (0, -1), (1, 0), (-1, 0)):  # fixed order, so ties resolve the same way
            take = shifted(have, dy, dx) & ~have
            out[:, take] = shifted(out, dy, dx)[:, take]
            have |= take
    return out


def warp_sheet(path, footprint, claim, area, dst_transform, size):
    """(premultiplied RGB sum, claim coverage) of one sheet on the block's pixels, both float32."""
    with rasterio.open(path) as ds:
        rgb, wt = read_window(ds, area)
        res = ds.res[0]
    rgb = deframe(rgb, wt, footprint, res)
    m = features.geometry_mask([mapping(claim)], rgb.shape[1:], wt, invert=True).astype(np.float32)
    src = np.concatenate([rgb.astype(np.float32) * m, m[None]])
    dst = np.zeros((4, size, size), np.float32)
    reproject(source=src, destination=dst, src_transform=wt, src_crs='EPSG:2193', src_nodata=None,
              dst_transform=dst_transform, dst_crs='EPSG:3857', dst_nodata=None, init_dest_nodata=False,
              resampling=Resampling.average, num_threads=1, warp_mem_limit=256)
    return dst[:3], dst[3]


def block_job(args):
    spec, (bx, by), sheets = args
    t0 = time.perf_counter()
    bz, mz = spec.block_zoom, spec.max_zoom
    n = 1 << (mz - bz)
    size = n * b.TILE_PX
    bounds = merc_bounds(mz, bx * n, by * n, n)
    step = (bounds[2] - bounds[0]) / size
    dst_transform = Affine(step, 0, bounds[0], 0, -step, bounds[3])
    area = to_nztm(bounds)
    lat = b.merc_to_lonlat(0, (bounds[1] + bounds[3]) / 2)[1]
    claims = [(code, wkt.loads(foot), wkt.loads(claim), path) for code, foot, claim, path in sheets]
    full = full_support(shapely.union_all([c[2] for c in claims]), dst_transform, size)
    premult = np.zeros((3, size, size), np.float32)
    cover = np.zeros((size, size), np.float32)
    drew = set()
    for code, foot, claim, path in claims:
        p, m = warp_sheet(path, foot, claim, area, dst_transform, size)
        if (m[full] > 0).any():
            drew.add(code)
        premult += p
        cover += m
    alpha = full & (cover > 0)
    holes = int(np.count_nonzero(full & ~alpha))  # inside the union yet no claimed source pixel: expected 0
    rgb = np.where(alpha[None], premult / np.where(cover > 0, cover, 1), 0).transpose(1, 2, 0).astype(np.float32)
    tiles, stats = {}, {}
    levels = (rgb, alpha)
    for z in range(mz, bz - 1, -1):
        if z < mz:
            levels = r.box(*levels)
        f = 1 << (z - bz)
        out, _ = r.composite([('topo50', *levels)])
        cell.add_tiles(out, z, bx * f, by * f, tiles, stats, lat, topo50.encode)
    return (bx, by), tiles, stats, drew, levels, holes, time.perf_counter() - t0


def build(plan_cell, sources, work, out_dir, workers, spec):
    """sources: {sheet sha256: local GeoTIFF path}. Returns the cell record like cell.build."""
    t_start = time.perf_counter()
    x, y = plan_cell['x'], plan_cell['y']
    cz, bz = spec.cell_zoom, spec.block_zoom
    sheets = [(code, foot.wkt, claim.wkt, str(sources[s['items'][0]['sha256']]))
              for (code, foot, claim), s in zip(topo50.shapes(plan_cell), plan_cell['surveys'])]
    f = 1 << (bz - cz)
    jobs = []
    for by in range(y * f, (y + 1) * f):
        for bx in range(x * f, (x + 1) * f):
            area = to_nztm(merc_bounds(bz, bx, by, 1)).buffer(50)
            hit = [s for s in sheets if wkt.loads(s[2]).intersects(area)]
            if hit:
                jobs.append((spec, (bx, by), hit))
    size = f * b.TILE_PX
    rgb = np.zeros((size, size, 3), np.float32)
    alpha = np.zeros((size, size), bool)
    tiles, stats, drew, block_s, holes = {}, {}, set(), [], 0
    for (bx, by), t, st, d, (brgb, balpha), h, secs in cell.run_blocks(block_job, jobs, workers):
        holes += h
        tiles.update(t)
        cell.merge(stats, st)
        drew |= d
        block_s.append(secs)
        ox, oy = (bx - x * f) * b.TILE_PX, (by - y * f) * b.TILE_PX
        rgb[oy:oy + b.TILE_PX, ox:ox + b.TILE_PX] = brgb
        alpha[oy:oy + b.TILE_PX, ox:ox + b.TILE_PX] = balpha
    lat = (b.tile_lonlat_bounds(cz, x, y)[1] + b.tile_lonlat_bounds(cz, x, y)[3]) / 2
    composite = None
    for z in range(bz - 1, cz - 1, -1):
        rgb, alpha = r.box(rgb, alpha)
        g = 1 << (z - cz)
        out, _ = r.composite([('topo50', rgb, alpha)])
        cell.add_tiles(out, z, x * g, y * g, tiles, stats, lat, topo50.encode)
        if z == cz and spec.min_zoom < cz and alpha.any():
            composite = out
    record = {'x': x, 'y': y, 'tiles': len(tiles), 'perZoom': {str(z): stats[z] for z in sorted(stats)},
              'sourceIds': sorted(drew), 'editions': {s['id']: s['edition'] for s in plan_cell['surveys'] if s['id'] in drew},
              'holesPx': holes, 'wallS': 0.0, 'blockSumS': sum(block_s), 'workers': workers}
    return cell.write_cell(record, tiles, composite, out_dir, spec, t_start)
