"""Synthetic two-survey cell for the render regression test (no network or real imagery)."""
import numpy as np
import rasterio
from rasterio.transform import from_origin
from rasterio.warp import transform_bounds
import base as b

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
