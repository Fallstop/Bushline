"""Warp one XYZ tile directly from the native mosaic: conservative binary alpha, exact bbox clip."""
import math
import numpy as np
import rasterio
from affine import Affine
from rasterio.enums import Resampling
from rasterio.warp import reproject
from common import BBOX, MAX_ZOOM, R, TILE_PX, tile_bounds

# z18 is a 1.108x upsample of the 0.25 m grid; coarser levels average every native pixel they cover.
RESAMPLING = {MAX_ZOOM: Resampling.cubic}


def pixel_centres(z, x, y, n=TILE_PX):
    """Longitude per column and latitude per row of pixel centres (Web Mercator is separable)."""
    left, bottom, right, top = tile_bounds(z, x, y)
    step = (right - left) / n
    mx = left + (np.arange(n) + 0.5) * step
    my = top - (np.arange(n) + 0.5) * step
    lon = np.degrees(mx / R)
    lat = np.degrees(2 * np.arctan(np.exp(my / R)) - math.pi / 2)
    return lon, lat


def bbox_mask(z, x, y, bbox=BBOX):
    lon, lat = pixel_centres(z, x, y)
    w, s, e, n = bbox
    return ((lat >= s) & (lat <= n))[:, None] & ((lon >= w) & (lon <= e))[None, :]


def render(ds, z, x, y, bbox=BBOX):
    """RGBA uint8 (rows north to south). Alpha is 255 only where the warp had full source support."""
    left, bottom, right, top = tile_bounds(z, x, y)
    step = (right - left) / TILE_PX
    dst = np.zeros((4, TILE_PX, TILE_PX), dtype=np.uint8)
    reproject(
        source=rasterio.band(ds, [1, 2, 3, 4]), destination=dst,
        src_transform=ds.transform, src_crs=ds.crs, src_alpha=4,
        dst_transform=Affine(step, 0, left, 0, -step, top), dst_crs='EPSG:3857', dst_alpha=4,
        resampling=RESAMPLING.get(z, Resampling.average), num_threads=1, warp_mem_limit=256,
    )
    a = np.moveaxis(dst, 0, -1).copy()
    keep = (a[:, :, 3] == 255) & bbox_mask(z, x, y, bbox)
    a[:, :, 3] = np.where(keep, 255, 0).astype(np.uint8)
    # RGB under alpha 0 must be black. Android 16's AVIF decode (API 36 emulator, measured) marks bitmaps
    # premultiplied but keeps colour in alpha-0 pixels, and MapLibre's GL filtering then bleeds that colour
    # into the edge texel: nearest-colour padding cut codec ringing but left an ~50-level halo there.
    a[~keep, :3] = 0
    return a
