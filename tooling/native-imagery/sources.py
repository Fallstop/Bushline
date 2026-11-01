"""Select, checksum-verify and mosaic the original LINZ 0.25 m COGs that intersect the pack."""
import json
from xml.sax.saxutils import escape
import rasterio
from rasterio.warp import transform_bounds
from common import BBOX, SELECTION, SOURCE_DIR, SOURCE_RES_M, WORK, sha


def selected(bbox=BBOX):
    """Sources whose STAC footprint meets the bbox, densified in NZTM so curved edges are not missed."""
    w, s, e, n = transform_bounds('EPSG:4167', 'EPSG:2193', *bbox, densify_pts=41)
    out = []
    for src in json.loads(SELECTION.read_text())['sources']:
        ring = src['geometry']['coordinates'][0]
        xs, ys = [p[0] for p in ring], [p[1] for p in ring]
        if min(xs) < e and max(xs) > w and min(ys) < n and max(ys) > s:
            out.append(src)
    if not out:
        raise SystemExit('No retained source intersects the bbox')
    return out


def verify(sources):
    """Whole-file SHA-256 and length against the STAC-pinned selection; fails closed."""
    for src in sources:
        p = SOURCE_DIR / f"{src['id']}.tiff"
        if not p.is_file():
            raise SystemExit(f"Missing {p}; restore with ./tooling/avif-benchmark/run.sh --acquire")
        if p.stat().st_size != src['bytes'] or sha(p) != src['sha256']:
            raise SystemExit(f"{src['id']} does not match its pinned length/SHA-256")
    return [dict(id=s['id'], url=s['url'], bytes=s['bytes'], sha256=s['sha256'], etag=s['etag'],
                 capture_start=s['capture_start'], capture_end=s['capture_end']) for s in sources]


def mosaic_vrt(sources, path=None):
    """A plain 4-band VRT of the native grids. Opened with OVERVIEW_LEVEL=NONE so no source overview is read."""
    path = path or WORK / 'sources.vrt'
    infos = []
    for src in sources:
        with rasterio.open(SOURCE_DIR / f"{src['id']}.tiff") as d:
            assert d.crs.to_epsg() == 2193 and d.count == 4 and set(d.dtypes) == {'uint8'}
            assert abs(d.res[0] - SOURCE_RES_M) < 1e-9 and abs(d.res[1] - SOURCE_RES_M) < 1e-9
            infos.append((src['id'], d.bounds, d.width, d.height, d.crs.to_wkt()))
    left = min(b.left for _, b, *_ in infos)
    top = max(b.top for _, b, *_ in infos)
    right = max(b.right for _, b, *_ in infos)
    bottom = min(b.bottom for _, b, *_ in infos)

    def px(v):
        r = round(v / SOURCE_RES_M)
        assert abs(v / SOURCE_RES_M - r) < 1e-4, 'Sources are not on one 0.25 m grid'
        return int(r)

    width, height = px(right - left), px(top - bottom)
    bands = []
    for band, interp in enumerate(['Red', 'Green', 'Blue', 'Alpha'], start=1):
        parts = []
        for sid, b, w, h, _ in infos:
            f = escape(str(SOURCE_DIR / f'{sid}.tiff'))
            parts.append(f'<SimpleSource><SourceFilename relativeToVRT="0">{f}</SourceFilename>'
                         f'<SourceBand>{band}</SourceBand><SrcRect xOff="0" yOff="0" xSize="{w}" ySize="{h}"/>'
                         f'<DstRect xOff="{px(b.left - left)}" yOff="{px(top - b.top)}" xSize="{w}" ySize="{h}"/></SimpleSource>')
        bands.append(f'<VRTRasterBand dataType="Byte" band="{band}"><ColorInterp>{interp}</ColorInterp>'
                     + ''.join(parts) + '</VRTRasterBand>')
    xml = (f'<VRTDataset rasterXSize="{width}" rasterYSize="{height}"><SRS>{escape(infos[0][4])}</SRS>'
           f'<GeoTransform>{left!r}, {SOURCE_RES_M}, 0, {top!r}, 0, {-SOURCE_RES_M}</GeoTransform>'
           + ''.join(bands) + '</VRTDataset>\n')
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(xml)
    return path


def open_native(vrt):
    return rasterio.open(vrt, OVERVIEW_LEVEL='NONE')
