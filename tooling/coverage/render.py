"""Render one survey into a Web Mercator block, box-average it down, and composite surveys by priority.

Rules (docs/coverage-pipeline.md): the highest-priority survey that has full-support pixels claims
them at every zoom where it is active (basemaps minZoom shifted for 512 px tiles). It draws them up to
its own nominal maximum zoom; above that its claim stays transparent instead of exposing older
imagery beneath or upsampling. Alpha is binary; any missing child makes a box-averaged parent
transparent. Colour under alpha 0 is black (Android 16 AVIF decode bleeds hidden colour at edges).
"""
from xml.sax.saxutils import escape
import numpy as np
import rasterio
from affine import Affine
from rasterio.enums import Resampling
from rasterio.warp import reproject
import base as b


PAD = 2
# LINZ tile origins jitter by up to 0.25 mm within a survey (Hawke's Bay 2024-25), so items snap to the shared grid.
GRID_TOLERANCE_M = 0.001


def survey_vrt(paths, level, path):
    """Mosaic VRT of one survey's local COGs at overview `level` (-1 = native). One grid per survey."""
    infos = []
    oo = '' if level < 0 else f'<OpenOptions><OOI key="OVERVIEW_LEVEL">{level}</OOI></OpenOptions>'
    for p in paths:
        kw = {} if level < 0 else {'OVERVIEW_LEVEL': level}
        with rasterio.open(p, **kw) as d:
            if d.crs.to_epsg() != 2193 or d.count != 4 or set(d.dtypes) != {'uint8'}:
                raise RuntimeError(f'{p}: expected 4-band uint8 EPSG:2193, got {d.count} {d.dtypes} {d.crs}')
            infos.append((p, d.bounds, d.width, d.height, d.res, d.crs.to_wkt()))
    res = infos[0][4]
    if any(abs(i[4][0] - res[0]) > 1e-9 or abs(i[4][1] - res[1]) > 1e-9 for i in infos):
        raise RuntimeError(f'{path}: items differ in resolution')
    # A border of empty (alpha 0) pixels makes output pixels that overhang the mosaic edge count as
    # unsupported in warp()'s `min` support mask; resampling otherwise just ignores area off the raster.
    left = min(i[1].left for i in infos) - PAD * res[0]
    top = max(i[1].top for i in infos) + PAD * res[1]
    width = round((max(i[1].right for i in infos) - left) / res[0]) + PAD
    height = round((top - min(i[1].bottom for i in infos)) / res[1]) + PAD

    def px(v, r):
        n = round(v / r)
        if abs(v - n * r) > GRID_TOLERANCE_M:
            raise RuntimeError(f'{path}: items are not on one pixel grid')
        return n

    bands = []
    for band, interp in enumerate(['Red', 'Green', 'Blue', 'Alpha'], start=1):
        parts = ''.join(
            f'<SimpleSource><SourceFilename relativeToVRT="0">{escape(str(p))}</SourceFilename>{oo}'
            f'<SourceBand>{band}</SourceBand><SrcRect xOff="0" yOff="0" xSize="{w}" ySize="{h}"/>'
            f'<DstRect xOff="{px(bd.left - left, res[0])}" yOff="{px(top - bd.top, res[1])}" xSize="{w}" ySize="{h}"/>'
            '</SimpleSource>' for p, bd, w, h, *_ in infos)
        bands.append(f'<VRTRasterBand dataType="Byte" band="{band}"><ColorInterp>{interp}</ColorInterp>{parts}</VRTRasterBand>')
    path.write_text(f'<VRTDataset rasterXSize="{width}" rasterYSize="{height}"><SRS>{escape(infos[0][5])}</SRS>'
                    f'<GeoTransform>{left!r}, {res[0]!r}, 0, {top!r}, 0, {-res[1]!r}</GeoTransform>'
                    + ''.join(bands) + '</VRTDataset>\n')
    return res[0]


def warp(ds, z, x0, y0, n, source_res, lat):
    """uint8 RGBA for the n×n tiles of zoom z whose north-west tile is (x0, y0); binary alpha."""
    left, _, _, top = b.tile_bounds(z, x0, y0)
    step = (b.tile_bounds(z, x0, y0)[2] - left) / b.TILE_PX
    size = n * b.TILE_PX
    dst = np.zeros((4, size, size), dtype=np.uint8)
    upsample = b.ground_m_per_px(z, lat) < source_res
    reproject(
        source=rasterio.band(ds, [1, 2, 3, 4]), destination=dst,
        src_transform=ds.transform, src_crs=ds.crs, src_alpha=4,
        dst_transform=Affine(step, 0, left, 0, -step, top), dst_crs='EPSG:3857', dst_alpha=4,
        resampling=Resampling.cubic if upsample else Resampling.average, num_threads=1, warp_mem_limit=256,
    )
    # GDAL's alpha-aware resampling averages only valid source pixels, so its output alpha can be 255
    # for a pixel only partly covered. Warp the alpha band as plain data with `min` as well: 255 only
    # when every contributing source pixel is valid (full support, the documented rule).
    support = np.zeros((size, size), dtype=np.uint8)
    reproject(
        source=rasterio.band(ds, 4), destination=support,
        src_transform=ds.transform, src_crs=ds.crs, src_nodata=None,
        dst_transform=Affine(step, 0, left, 0, -step, top), dst_crs='EPSG:3857', dst_nodata=None,
        resampling=Resampling.min, num_threads=1, warp_mem_limit=256, init_dest_nodata=False,
    )
    a = np.moveaxis(dst, 0, -1).copy()
    keep = (a[:, :, 3] == 255) & (support == 255)
    a[:, :, 3] = np.where(keep, 255, 0)
    a[~keep, :3] = 0
    return a


def to_float(a):
    """uint8 RGBA → float32 RGB and bool alpha."""
    return a[:, :, :3].astype(np.float32), a[:, :, 3] == 255


def box(rgb, alpha):
    """2×2 area average; a parent is valid only if all four children are."""
    h, w = alpha.shape
    rgb = rgb.reshape(h // 2, 2, w // 2, 2, 3).mean(axis=(1, 3), dtype=np.float32)
    alpha = alpha.reshape(h // 2, 2, w // 2, 2).all(axis=(1, 3))
    return rgb, alpha


def upsample_alpha(alpha, factor):
    """Claim mask only (never imagery): nearest-neighbour repeat of a coarser alpha."""
    return np.repeat(np.repeat(alpha, factor, axis=0), factor, axis=1)


def composite(layers):
    """layers: priority-descending (survey_id, rgb or None, claim alpha) for one zoom.

    rgb None means the survey claims but cannot draw at this zoom. Returns uint8 RGBA and the IDs that drew."""
    h, w = layers[0][2].shape
    out = np.zeros((h, w, 4), dtype=np.uint8)
    claimed = np.zeros((h, w), dtype=bool)
    drew = []
    for sid, rgb, alpha in layers:
        take = alpha & ~claimed
        if rgb is not None and take.any():
            src = rgb if rgb.dtype == np.uint8 else np.floor(rgb + 0.5).clip(0, 255).astype(np.uint8)
            out[take, :3] = src[take]
            out[take, 3] = 255
            drew.append(sid)
        claimed |= alpha
    return out, drew


def split(a, z, x0, y0):
    """Yield ((z, x, y), tile RGBA) for every 512 px tile of a block array."""
    n = a.shape[0] // b.TILE_PX
    for j in range(n):
        for i in range(n):
            yield (z, x0 + i, y0 + j), a[j * b.TILE_PX:(j + 1) * b.TILE_PX, i * b.TILE_PX:(i + 1) * b.TILE_PX]
