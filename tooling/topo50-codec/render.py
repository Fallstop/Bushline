"""Render lossless 512 px Web Mercator reference tiles from Topo50 sheets by area averaging.

Only tiles lying wholly inside a sheet are kept, so every tile is fully covered by one source."""
import sys
from pathlib import Path

import numpy as np
import rasterio
from PIL import Image
from rasterio.crs import CRS
from rasterio.transform import from_bounds
from rasterio.warp import Resampling, reproject, transform_geom
from shapely.geometry import box, shape

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import (BASE_URL, OUT, RAW, SHEETS, SOURCE_RES_M, TILE_PX, ZOOMS, ground_m_per_px,  # noqa: E402
                    ref_path, save_json, sha256_file, tile_bounds)
from base import SHIFT, merc_to_lonlat  # noqa: E402

NZTM, MERC = CRS.from_epsg(2193), CRS.from_epsg(3857)


def sheet_tiles(bounds_nztm, z):
    # One source pixel inset so no edge tile averages pixels outside the sheet.
    l, b, r, t = bounds_nztm
    inset = (l + SOURCE_RES_M, b + SOURCE_RES_M, r - SOURCE_RES_M, t - SOURCE_RES_M)
    poly = shape(transform_geom(NZTM, MERC, densified(inset)))
    size = 2 * SHIFT / (1 << z)
    l, b, r, t = poly.bounds
    xs = range(int((l + SHIFT) // size), int((r + SHIFT) // size) + 1)
    ys = range(int((SHIFT - t) // size), int((SHIFT - b) // size) + 1)
    return [(x, y) for y in ys for x in xs if poly.contains(box(*tile_bounds(z, x, y)))]


def densified(bounds, n=32):
    l, b, r, t = bounds
    pts = ([(l + (r - l) * i / n, t) for i in range(n)] + [(r, t - (t - b) * i / n) for i in range(n)]
           + [(r - (r - l) * i / n, b) for i in range(n)] + [(l, b + (t - b) * i / n) for i in range(n)])
    return {'type': 'Polygon', 'coordinates': [pts + [pts[0]]]}


def tile_area_km2(z, x, y):
    return shape(transform_geom(MERC, NZTM, densified(tile_bounds(z, x, y)))).area / 1e6


def render_sheet(sheet, meta):
    path = RAW / meta['file']
    with rasterio.open(path) as src:
        assert src.count == 3 and src.dtypes == ('uint8',) * 3, src.profile
        res = src.res
        assert abs(res[0] - SOURCE_RES_M) < 1e-6 and abs(res[1] - SOURCE_RES_M) < 1e-6, res
        bounds, transform = tuple(src.bounds), src.transform
        rgb = src.read()
        profile = dict(width=src.width, height=src.height, tags=src.tags())
    tiles = []
    for z in ZOOMS:
        for x, y in sheet_tiles(bounds, z):
            dst = np.full((3, TILE_PX, TILE_PX), np.nan, np.float32)
            # Source CRS is explicit: the GeoTIFF WKT labels its NZGD2000 datum 'unnamed'.
            reproject(rgb, dst, src_transform=transform, src_crs=NZTM, src_nodata=None,
                      dst_transform=from_bounds(*tile_bounds(z, x, y), TILE_PX, TILE_PX), dst_crs=MERC,
                      dst_nodata=np.nan, resampling=Resampling.average, num_threads=1)
            assert not np.isnan(dst).any(), (sheet, z, x, y)
            out = np.floor(dst + 0.5).clip(0, 255).astype(np.uint8).transpose(1, 2, 0)
            p = ref_path(z, sheet, x, y)
            p.parent.mkdir(parents=True, exist_ok=True)
            Image.fromarray(out, 'RGB').save(p, 'PNG', optimize=True)
            l, b, r, t = tile_bounds(z, x, y)
            lat = merc_to_lonlat((l + r) / 2, (b + t) / 2)[1]
            tiles.append(dict(sheet=sheet, z=z, x=x, y=y, areaKm2=tile_area_km2(z, x, y),
                              groundMPerPx=ground_m_per_px(z, lat), centreLat=lat))
    return profile, bounds, tiles


def main():
    acquired = (RAW / 'acquired-at.txt').read_text().strip()
    sheets, tiles = {}, []
    for sheet, meta in SHEETS.items():
        hdr = (RAW / meta['file'].replace('.tif', '.headers')).read_text().splitlines()
        headers = {k.strip().lower(): v.strip() for k, _, v in (h.partition(':') for h in hdr[1:]) if v}
        profile, bounds, t = render_sheet(sheet, meta)
        tiles += t
        sheets[sheet] = dict(meta, url=BASE_URL + meta['file'], sha256=sha256_file(RAW / meta['file']),
                             bytes=(RAW / meta['file']).stat().st_size, lastModified=headers.get('last-modified'),
                             acquiredAt=acquired, boundsNztm=bounds, pixels=[profile['width'], profile['height']],
                             tiffTags=profile['tags'], resolutionM=SOURCE_RES_M)
        print(sheet, {z: sum(1 for x in t if x['z'] == z) for z in ZOOMS}, flush=True)
    save_json(OUT / 'tiles.json', dict(sheets=sheets, tiles=tiles, sourceResolutionM=SOURCE_RES_M,
                                       resampling='GDAL warp average (area-weighted), EPSG:2193 -> EPSG:3857',
                                       zoomRule='finest z whose 512 px ground spacing is >= source spacing over NZ'))
    for z in ZOOMS:
        g = [t['groundMPerPx'] for t in tiles if t['z'] == z]
        print(f'z{z}: ground m/px {min(g):.3f}-{max(g):.3f}; downsample {min(g)/SOURCE_RES_M:.2f}-'
              f'{max(g)/SOURCE_RES_M:.2f}x; z{z+1} would be {min(g)/2/SOURCE_RES_M:.2f}-{max(g)/2/SOURCE_RES_M:.2f}x')
    print('z14 ground spacing / source at lat -34.4, -47.3:',
          [round(ground_m_per_px(14, la) / SOURCE_RES_M, 3) for la in (-34.4, -47.3)])


if __name__ == '__main__':
    main()
