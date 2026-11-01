"""Coverage, device probes and the committed manifest/provenance for a finished build."""
import datetime
import json
import numpy as np
from affine import Affine
from rasterio.features import shapes
from shapely.geometry import mapping, shape
from shapely.ops import transform as shp_transform, unary_union
import common as c
from build import decode

CHECK_WINDOW = 15


def z18_mosaic(tiles):
    keys = [k for k in tiles if k[0] == c.MAX_ZOOM]
    xs, ys = [k[1] for k in keys], [k[2] for k in keys]
    x0, y0 = min(xs), min(ys)
    m = np.zeros(((max(ys) - y0 + 1) * c.TILE_PX, (max(xs) - x0 + 1) * c.TILE_PX, 4), np.uint8)
    for (z, x, y) in keys:
        m[(y - y0) * c.TILE_PX:(y - y0 + 1) * c.TILE_PX, (x - x0) * c.TILE_PX:(x - x0 + 1) * c.TILE_PX] = decode(tiles[(z, x, y)])
    left, _, right, top = c.tile_bounds(c.MAX_ZOOM, x0, y0)
    step = (right - left) / c.TILE_PX
    return m, Affine(step, 0, left, 0, -step, top)


def coverage(alpha, tf):
    """Union of opaque z18 pixel squares, in lon/lat. Pixel edges may sit up to half a z18 pixel past the bbox."""
    polys = [shape(g) for g, v in shapes((alpha == 255).astype(np.uint8), mask=alpha == 255, transform=tf) if v == 1]
    merc = unary_union(polys)
    if len(mapping(merc)['coordinates'][0]) > 400:
        merc = merc.buffer(-1.0, join_style=2).simplify(1.0)  # stays inside: shrink 1 m, then move at most 1 m
    ll = shp_transform(lambda x, y: (np.degrees(x / c.R), np.degrees(2 * np.arctan(np.exp(y / c.R)) - np.pi / 2)), merc)
    return ll, merc.area


def colour_checks(m, tf):
    """Flat, distinct patches the device test can sample without depending on sub-metre registration."""
    rgb, a = m[:, :, :3].astype(np.float32), m[:, :, 3]
    h = CHECK_WINDOW // 2
    picks = {}
    for cy in range(200, m.shape[0] - 200, 24):
        for cx in range(200, m.shape[1] - 200, 24):
            win = rgb[cy - h:cy + h + 1, cx - h:cx + h + 1]
            if a[cy - 40:cy + 41, cx - 40:cx + 41].min() < 255 or win.std(axis=(0, 1)).max() > 3.0:
                continue
            mean = win.mean(axis=(0, 1))
            for name, score in (('bright', mean.sum()), ('dark', -mean.sum()), ('blue', mean[2] - mean[0])):
                if name not in picks or score > picks[name][0]:
                    picks[name] = (score, cx, cy, mean)
    out = []
    for name, (_, cx, cy, mean) in sorted(picks.items()):
        mx, my = tf * (cx + 0.5, cy + 0.5)
        lon, lat = c.merc_to_lonlat(mx, my)
        out.append(dict(name=name, lon=round(lon, 8), lat=round(lat, 8), rgb=[int(round(v)) for v in mean],
                        windowPx=CHECK_WINDOW, maxChannelStd=3.0))
    return out


def probe(r):
    """A z18 tile with both opaque and transparent pixels: devices must decode its alpha exactly."""
    best = None
    for (z, x, y), data in sorted(r['tiles'].items()):
        s = r['stats'][f'{z}/{x}/{y}']
        frac = s['opaque'] / c.TILE_PX ** 2
        if z == c.MAX_ZOOM and 0.25 < frac < 0.75 and (best is None or abs(frac - 0.5) < best[0]):
            best = (abs(frac - 0.5), z, x, y, s)
    _, z, x, y, s = best
    return dict(z=z, x=x, y=y, sha256=s['sha256'], bytes=s['bytes'], width=c.TILE_PX, height=c.TILE_PX,
                opaquePixels=s['opaque'], alphaSha256=s['alpha_sha256'])


def write(r, timing, runtime):
    m, tf = z18_mosaic(r['tiles'])
    cov, area = coverage(m[:, :, 3], tf)
    lat = (c.BBOX[1] + c.BBOX[3]) / 2
    per_zoom = {}
    for (z, x, y), data in r['tiles'].items():
        p = per_zoom.setdefault(str(z), dict(tiles=0, bytes=0, groundMetresPerPx=round(c.ground_m_per_px(z, lat), 4)))
        p['tiles'] += 1
        p['bytes'] += len(data)
    inventory = [dict(z=int(k.split('/')[0]), x=int(k.split('/')[1]), y=int(k.split('/')[2]), **{
        kk: (round(v, 4) if isinstance(v, float) else v) for kk, v in s.items() if not kk.endswith('_s')})
        for k, s in sorted(r['stats'].items(), key=lambda kv: tuple(map(int, kv[0].split('/')))) if 'bytes' in s]
    c.save(c.OUT / 'provenance/tiles.json', inventory)
    lic = json.loads(c.LICENSES.read_text())['imagery']
    sel = json.loads(c.SELECTION.read_text())
    size = r['path'].stat().st_size
    doc = dict(
        manifestVersion=1, packId=c.PACK_ID, revision=c.REVISION, kind='aerial-imagery',
        label='Aerial photos around Anchorage, Abel Tasman (bounded test area, not the whole park)',
        generated=datetime.date.today().isoformat(),
        object=dict(localPath=str(r['path'].relative_to(c.ROOT)), bytes=size, sha256=r['sha256'], format='pmtiles',
                    archiveVersion=3, tileType='avif', tileCompression='none', tileSizePx=c.TILE_PX, styleTileSize=256,
                    minZoom=c.MIN_ZOOM, maxZoom=c.MAX_ZOOM, tileCount=len(r['tiles']), bbox=list(c.BBOX),
                    tileContents=r['header']['tile_contents_count']),
        encoding=dict(**{k: v for k, v in c.OPTIONS.items()}, qualityByZoom={str(z): q for z, q in sorted(c.QUALITY_BY_ZOOM.items())}, bitDepth=8, alpha='lossless, binary 0/255',
                      inputRange='full-range 8-bit RGB'),
        source=dict(title=lic['title'], collection=sel['collection'], collectionId=lic['id'], license=lic['license'],
                    providers=lic['providers'], kind='aerial photographs (not satellite imagery, not current conditions)',
                    crs='EPSG:2193 NZTM2000 (NZGD2000)', resolutionMetres=c.SOURCE_RES_M,
                    captureUtc=[r['pinned'][0]['capture_start'], r['pinned'][0]['capture_end']],
                    captureNz='6 December 2024 – 27 March 2025', items=r['pinned']),
        projection=dict(
            output='EPSG:3857 Web Mercator XYZ, 512 px tiles drawn as 256 px style tiles (@2x)',
            datum='NZGD2000 coordinates are used as WGS84 (EPSG:1565 null transform, LINZ-stated accuracy about 1 m). '
                  'No epoch or deformation model is applied.',
            z18GroundMetresPerPx=round(c.ground_m_per_px(c.MAX_ZOOM, lat), 4), atLatitude=round(lat, 4),
            z18VersusSource=f'{c.SOURCE_RES_M / c.ground_m_per_px(c.MAX_ZOOM, lat):.3f}x linear upsample of the 0.25 m source; no added detail',
            resampling='z18 cubic; z12-z17 area average of every covered native pixel (no source overviews, no lossy intermediate)'),
        coverage=dict(validCoverage=mapping(cov), areaSquareMetresMercator=round(area, 1),
                      note='Opaque where every z18 pixel had full native-source support and its centre lies inside bbox. '
                           'Sea inside bbox is captured imagery. Everything outside is transparent, not imagery.'),
        nodata='Source alpha 0, partial warp support and outside-bbox pixels become alpha 0 with RGB 0.',
        attribution=c.ATTRIBUTION,
        modifications='Reprojected from NZTM to Web Mercator, cropped to bbox, lossy AVIF RGB, lossless alpha.',
        probe=probe(r), colourChecks=colour_checks(m, tf),
        measurements=dict(totalBytes=size, perZoom=per_zoom, buildWallS=round(r['wall'], 2), tiles=timing,
                          runtime=runtime, note='Desktop build-machine timings; not device decode or battery.'),
        provenance=dict(tileInventory='data/native-imagery/provenance/tiles.json',
                        validation='data/native-imagery/provenance/validation.json'),
    )
    c.save(c.MANIFEST, doc)
    return doc
