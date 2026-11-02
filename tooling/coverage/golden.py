"""Synthetic two-survey cell for the render regression test (no network or real imagery)."""
import numpy as np
import rasterio
from rasterio.transform import from_origin
from rasterio.warp import transform_bounds
import base as b
from stac import TOPO50_RES_M

ORIGIN = (1604352.0, 5465700.0)  # NZTM, inside aerial cell 4016/2559 near Anchorage


def raster(path, res, width, height, seed, offset=(0.0, 0.0)):
    rng = np.random.default_rng(seed)
    data = rng.integers(0, 256, (4, height, width), dtype=np.uint8)
    data[3] = 255
    data[3, :, : width // 8] = 0  # a strip of missing source pixels
    left, top = ORIGIN[0] + offset[0], ORIGIN[1] + offset[1]
    with rasterio.open(path, 'w', driver='GTiff', width=width, height=height, count=4, dtype='uint8',
                       crs='EPSG:2193', transform=from_origin(left, top, res, res), photometric='RGB',
                       alpha='YES', tiled=True, blockxsize=256, blockysize=256) as d:
        d.write(data)
    w, s, e, n = transform_bounds('EPSG:2193', 'EPSG:4326', left, top - height * res, left + width * res, top)
    return {'id': path.stem, 'sha256': b.sha256_file(path), 'bounds': [w, s, e, n]}


def plan_cell(tmp):
    fine = raster(tmp / 'fine.tif', 0.25, 768, 512, 1)
    coarse = raster(tmp / 'coarse.tif', 0.5, 512, 512, 2, offset=(-60.0, 40.0))
    cell = {'x': 4016, 'y': 2559, 'surveys': [
        {'id': 'fine', 'priority': 9, 'minZoom': 12, 'maxZoom': 18, 'top': 18, 'level': -1,
         'resolutionMetres': 0.25, 'items': [fine]},
        {'id': 'coarse', 'priority': 3, 'minZoom': 12, 'maxZoom': 17, 'top': 17, 'level': -1,
         'resolutionMetres': 0.5, 'items': [coarse]},
    ]}
    sources = {fine['sha256']: str(tmp / 'fine.tif'), coarse['sha256']: str(tmp / 'coarse.tif')}
    return cell, sources


TOPO_ORIGIN = (1748000.0, 5428000.0)  # NZTM top-left of the synthetic sheets, Wellington (z10 cell 1009/641)
FRAME = (0, 130, 180)  # a Topo50 neat line's colour


def ground(x, y):
    """Synthetic map colour at NZTM (x, y), the same in every sheet, so joins can be checked."""
    return (164 + 64 * np.sin(x / 97), 150 + 60 * np.cos(y / 131), 180 + 50 * np.sin((x + y) / 211))


def topo_sheet(path, foot, shift):
    """3-band GeoTIFF covering footprint `foot` (NZTM l, b, r, t) on its own grid, with a neat line."""
    res = TOPO50_RES_M
    left, top = foot[0] - shift[0], foot[3] + shift[1]
    w, h = int((foot[2] + 5 - left) // res) + 1, int((top - foot[1] + 3) // res) + 1
    xs = left + (np.arange(w) + 0.5) * res
    ys = top - (np.arange(h) + 0.5) * res
    gx, gy = np.meshgrid(xs, ys)
    data = np.stack([np.floor(c + 0.5) for c in ground(gx, gy)]).clip(0, 255).astype(np.uint8)
    edge = ((np.abs(gx - foot[0]) < 4) | (np.abs(gx - foot[2]) < 4) | (np.abs(gy - foot[1]) < 4) | (np.abs(gy - foot[3]) < 4))
    data[:, edge] = np.array(FRAME, np.uint8)[:, None]
    with rasterio.open(path, 'w', driver='GTiff', width=w, height=h, count=3, dtype='uint8', crs='EPSG:2193',
                       transform=from_origin(left, top, res, res), photometric='RGB') as d:
        d.write(data)
    return b.sha256_file(path)


def topo_plan_cell(tmp):
    """Two abutting sheets on different pixel grids, plus an extension overlapping the second."""
    from shapely.geometry import box as poly
    l, t = TOPO_ORIGIN
    feet = {'AA01': (l, t - 1800, l + 1200, t), 'AA02': (l + 1200, t - 1800, l + 2400, t),
            'AA03ptAA02': (l + 1800, t - 2600, l + 2400, t - 1200)}
    shifts = {'AA01': (2.117, 2.117), 'AA02': (1.0, 3.3), 'AA03ptAA02': (0.4, 0.9)}
    claims = {'AA01': poly(*feet['AA01']), 'AA02': poly(*feet['AA02']),
              'AA03ptAA02': poly(*feet['AA03ptAA02']).difference(poly(*feet['AA02']))}
    surveys, sources = [], {}
    for i, code in enumerate(sorted(feet)):
        digest = topo_sheet(tmp / f'{code}.tif', feet[code], shifts[code])
        sources[digest] = str(tmp / f'{code}.tif')
        surveys.append({'id': code, 'priority': i, 'minZoom': 0, 'maxZoom': 13, 'top': 13, 'level': -1,
                        'edition': 'v1-00', 'footprint': poly(*feet[code]).wkt, 'claim': claims[code].wkt,
                        'items': [{'id': code, 'sha256': digest, 'url': 'file:', 'bounds': []}]})
    return {'x': 1009, 'y': 641, 'surveys': surveys}, sources
