"""Elevation pixels: DEM mosaics, full-support warps, priority composite, box levels, Terrain-RGB WebP.

Heights are float32 metres with NaN for no data. A pixel takes the highest-priority survey whose source
pixels are all valid under it (a support mask warped with `min`), so survey edges never blend with the
gap beyond them. Coarser levels average the valid children (coastlines and small islands keep their
heights); a parent is no data only when all four children are.
"""
import io
import math
from xml.sax.saxutils import escape
import numpy as np
import rasterio
from affine import Affine
from PIL import Image
from rasterio.enums import Resampling
from rasterio.warp import reproject, transform_bounds
from rasterio.windows import Window
import base as b

NODATA = -9999.0  # LINZ DEM COGs
PAD = 2
# Mapbox Terrain-RGB, MapLibre's `mapbox` raster-dem encoding: h = -10000 + (R*65536 + G*256 + B) * 0.1.
BASE_SHIFT, INTERVAL = -10000.0, 0.1
WEBP = dict(lossless=True, quality=80, method=4, exact=True)  # exact keeps the 0 m RGB under alpha 0


def dem_vrt(paths, level, path):
    """One-band float32 mosaic of a survey's local COGs at overview `level` (-1 = native)."""
    infos = []
    oo = '' if level < 0 else f'<OpenOptions><OOI key="OVERVIEW_LEVEL">{level}</OOI></OpenOptions>'
    for p in paths:
        kw = {} if level < 0 else {'OVERVIEW_LEVEL': level}
        with rasterio.open(p, **kw) as d:
            if d.crs.to_epsg() != 2193 or d.count != 1 or d.dtypes[0] != 'float32' or d.nodata != NODATA:
                raise RuntimeError(f'{p}: expected 1-band float32 EPSG:2193 nodata {NODATA}, got '
                                   f'{d.count} {d.dtypes} {d.crs} {d.nodata}')
            infos.append((p, d.bounds, d.width, d.height, d.res, d.crs.to_wkt()))
    res = infos[0][4]
    if any(abs(i[4][0] - res[0]) > 1e-9 or abs(i[4][1] - res[1]) > 1e-9 for i in infos):
        raise RuntimeError(f'{path}: items differ in resolution')
    left = min(i[1].left for i in infos) - PAD * res[0]
    top = max(i[1].top for i in infos) + PAD * res[1]
    width = round((max(i[1].right for i in infos) - left) / res[0]) + PAD
    height = round((top - min(i[1].bottom for i in infos)) / res[1]) + PAD

    def px(v, r):
        n = round(v / r)
        if abs(v / r - n) > 1e-3:
            raise RuntimeError(f'{path}: items are not on one pixel grid')
        return n

    parts = ''.join(
        f'<ComplexSource><SourceFilename relativeToVRT="0">{escape(str(p))}</SourceFilename>{oo}'
        f'<SourceBand>1</SourceBand><SrcRect xOff="0" yOff="0" xSize="{w}" ySize="{h}"/>'
        f'<DstRect xOff="{px(bd.left - left, res[0])}" yOff="{px(top - bd.top, res[1])}" xSize="{w}" ySize="{h}"/>'
        f'<NODATA>{NODATA}</NODATA></ComplexSource>' for p, bd, w, h, *_ in infos)
    path.write_text(f'<VRTDataset rasterXSize="{width}" rasterYSize="{height}"><SRS>{escape(infos[0][5])}</SRS>'
                    f'<GeoTransform>{left!r}, {res[0]!r}, 0, {top!r}, 0, {-res[1]!r}</GeoTransform>'
                    f'<VRTRasterBand dataType="Float32" band="1"><NoDataValue>{NODATA}</NoDataValue>{parts}'
                    '</VRTRasterBand></VRTDataset>\n')
    return res[0]


def warp(ds, z, x0, y0, n, source_res, lat):
    """(heights, valid) for the n×n tiles of zoom z whose north-west tile is (x0, y0)."""
    left, _, _, top = b.tile_bounds(z, x0, y0)
    step = (b.tile_bounds(z, x0, y0)[2] - left) / b.TILE_PX
    size = n * b.TILE_PX
    dst_t = Affine(step, 0, left, 0, -step, top)
    l2, b2, r2, t2 = transform_bounds('EPSG:3857', 'EPSG:2193', left, top - step * size, left + step * size, top,
                                      densify_pts=21)
    g, m = ds.transform, 3 * source_res
    col0, row0 = math.floor((l2 - m - g.c) / g.a), math.floor((g.f - (t2 + m)) / -g.e)
    win = Window(col0, row0, math.ceil((r2 + m - g.c) / g.a) - col0, math.ceil((g.f - (b2 - m)) / -g.e) - row0)
    src = ds.read(1, window=win, boundless=True, fill_value=NODATA)
    src_t = ds.window_transform(win)
    heights = np.full((size, size), np.nan, np.float32)
    upsample = b.ground_m_per_px(z, lat) < source_res
    reproject(src, heights, src_transform=src_t, src_crs=ds.crs, src_nodata=NODATA, dst_transform=dst_t,
              dst_crs='EPSG:3857', dst_nodata=np.nan,
              resampling=Resampling.bilinear if upsample else Resampling.average, num_threads=1, warp_mem_limit=256)
    ok = ((src != NODATA) & np.isfinite(src)).astype(np.uint8)
    support = np.zeros((size, size), np.uint8)
    reproject(ok, support, src_transform=src_t, src_crs=ds.crs, src_nodata=None, dst_transform=dst_t,
              dst_crs='EPSG:3857', dst_nodata=None, resampling=Resampling.min, init_dest_nodata=False,
              num_threads=1, warp_mem_limit=256)
    valid = (support == 1) & np.isfinite(heights)
    heights[~valid] = np.nan
    return heights, valid


def take(into, heights, valid):
    """Fill no-data pixels of `into` from a lower-priority survey; returns whether any were filled."""
    fill = valid & np.isnan(into)
    into[fill] = heights[fill]
    return bool(fill.any())


def box(h):
    """2×2 mean of the valid children; NaN only where all four are no data."""
    rows, cols = h.shape
    a = h.reshape(rows // 2, 2, cols // 2, 2)
    v = ~np.isnan(a)
    count = v.sum(axis=(1, 3))
    total = np.where(v, a, np.float32(0)).sum(axis=(1, 3), dtype=np.float64)
    with np.errstate(invalid='ignore', divide='ignore'):
        return np.where(count > 0, total / np.maximum(count, 1), np.nan).astype(np.float32)


def terrain_rgb(h):
    """uint8 RGBA: Mapbox Terrain-RGB heights, alpha 0 (over the 0 m colour) where there is no data."""
    valid = ~np.isnan(h)
    v = np.floor((np.where(valid, h, 0.0) - BASE_SHIFT) / INTERVAL + 0.5).astype(np.int64)
    v = np.clip(v, 0, (1 << 24) - 1)
    rgba = np.empty(h.shape + (4,), np.uint8)
    rgba[..., 0], rgba[..., 1], rgba[..., 2] = v >> 16, (v >> 8) & 255, v & 255
    rgba[..., 3] = np.where(valid, 255, 0)
    return rgba


def decode_height(rgba):
    rgb = rgba[..., :3].astype(np.int64)
    h = BASE_SHIFT + ((rgb[..., 0] << 16) + (rgb[..., 1] << 8) + rgb[..., 2]) * INTERVAL
    return np.where(rgba[..., 3] == 255, h, np.nan)


def encode(rgba, z):
    buf = io.BytesIO()
    Image.fromarray(rgba, 'RGBA').save(buf, format='WEBP', **WEBP)
    data = buf.getvalue()
    with Image.open(io.BytesIO(data)) as im:
        back = np.asarray(im.convert('RGBA'))
    if not np.array_equal(back, rgba):
        raise RuntimeError(f'z{z}: lossless WebP did not round-trip')
    return data
