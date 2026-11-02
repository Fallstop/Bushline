"""National Topo50 layer: sheet claims, planning, build keys and encoding (rendering is topo50_render.py).

Each sheet claims a disjoint part of the union of sheet footprints, so compositing is a sum and does not
depend on order. A sheet claims its footprint inside its home grid squares (the sheet codes before
"pt"/"pts", e.g. BM25 for BM25ptBN25) first; extensions into other squares claim only what no home
part covers, in code order. So where an extended sheet overlaps the regular sheet of that square,
the regular sheet wins.
"""
import io
import json
import re
from dataclasses import asdict
import numpy as np
import rasterio
import shapely
from PIL import Image, _avif, features
from shapely import wkt
from rasterio.warp import transform_geom
from shapely.geometry import Polygon, box as bbox_poly, mapping, shape
import base as b
import stac

# Bump when Topo50 pixels or archive bytes change; test_topo50's golden cell enforces this.
RENDER_VERSION = 'topo50-2'
# User decision 2026-11-03: q75 4:2:0 at every zoom "for now". 4:4:4 (topo50-1) was chosen first, but Android
# 16's platform AV1 decoder outputs only 4:2:0, so full chroma cost 40% more bytes for no visible gain there.
OPTIONS = dict(quality=75, subsampling='4:2:0', speed=8, max_threads=1, codec='aom', range='full',
               autotiling=False, tile_rows=0, tile_cols=0)
ALPHA = {'a:lossless': '1'}  # only edge tiles of the sheet union carry alpha
# Each sheet's neat line (1-2 px plus anti-aliasing) runs along its footprint edge. Measured with
# topo50_frame.py, the deepest line pixel centre lies 4.23 m inside at the top and left, 8.2 m at the
# bottom and 9.7 m at the right on all 445 locked sheets; the next pixels in are clean. Pixels whose
# centres lie within these bands (midway to the first clean pixel) are replaced by the nearest clean
# pixel of the same sheet, so joins show no grid of frame lines.
FRAME_M = {'top': 6.35, 'left': 6.35, 'bottom': 10.3, 'right': 11.8}
SHEET_CODE = re.compile(r'[A-HJ-NP-Z]{2}\d{2}')
LAYER_URL = 'https://data.linz.govt.nz/layer/50767-nz-topo50-maps/'


def load_lock(name):
    return json.loads((b.LOCKS / f'{name}.json').read_text())


def home_squares(code):
    """Grid squares a sheet is named for: BM25ptBN25 → [BM25]; CJ07CK07 → [CJ07, CK07]."""
    head = re.split(r'pts?', code)[0]
    return [bbox_poly(*stac.sheet_bounds(c)) for c in SHEET_CODE.findall(head)]


def claims(sheets):
    """{code: NZTM polygon}: disjoint claims whose union is the union of all footprints."""
    feet = {s['code']: Polygon(s['footprintNztm']) for s in sheets}
    home = {c: shapely.union_all(home_squares(c)) for c in feet}
    out = {c: feet[c].intersection(home[c]) for c in sorted(feet)}
    taken = None
    for c in sorted(out):  # home parts are disjoint because grid squares are
        if taken is not None and out[c].intersection(taken).area > 0:
            raise ValueError(f'{c}: home parts overlap')
        taken = out[c] if taken is None else taken.union(out[c])
    for c in sorted(feet):
        ext = feet[c].difference(home[c]).difference(taken)
        if not ext.is_empty:
            out[c] = out[c].union(ext)
            taken = taken.union(ext)
    return {c: shapely.normalize(g) for c, g in out.items() if g.area > 0}


def lonlat_bounds(bounds_nztm):
    return list(stac.lonlat(bounds_nztm).bounds)


def plan(region, spec):
    """Plan cells: every cell meeting a sheet claim (region 'cover': 'sheets'), or the listed cells."""
    lock = load_lock(region['lock'])
    sheets = {s['code']: s for s in lock['sheets']}
    owned = claims(lock['sheets'])
    ll = {c: _lonlat(g) for c, g in owned.items()}
    tree_codes = sorted(ll)
    tree = shapely.STRtree([ll[c] for c in tree_codes])
    if region.get('cover') == 'sheets':
        w, s, e, n = shapely.union_all(list(ll.values())).bounds
        x0, y0 = b.lonlat_to_tile(w, n, spec.cell_zoom)
        x1, y1 = b.lonlat_to_tile(e, s, spec.cell_zoom)
        xy = {(x, y): {'label': region['name'], 'terrain': 'all'} for x in range(x0, x1 + 1) for y in range(y0, y1 + 1)}
    else:
        xy = {}
        for entry in region['cells']:
            x0, y0 = b.lonlat_to_tile(*entry['lonlat'], spec.cell_zoom)
            for dx in range(entry.get('n', 1)):
                for dy in range(entry.get('n', 1)):
                    xy[(x0 + dx, y0 + dy)] = {'label': entry['label'], 'terrain': entry.get('terrain', 'all')}
    cells = []
    for (x, y), meta in sorted(xy.items()):
        cell = bbox_poly(*b.tile_lonlat_bounds(spec.cell_zoom, x, y)).buffer(1e-3)  # ~100 m: edge pixels' sources
        hit = sorted(tree_codes[i] for i in tree.query(cell, predicate='intersects'))
        if not hit and region.get('cover') == 'sheets':
            continue
        cells.append({'x': x, 'y': y, **meta, 'tier': 0, 'hilbert': b.hilbert(x, y, spec.cell_zoom),
                      'surveys': [source(sheets[c], owned[c], i, spec) for i, c in enumerate(hit)]})
    return lock, cells


def _lonlat(geom):
    return shape(transform_geom('EPSG:2193', 'EPSG:4326', mapping(shapely.segmentize(geom, 200)), precision=-1))


def source(sheet, claim, rank, spec):
    """A sheet in a plan cell, shaped like an aerial survey with one item so the worker can fetch it."""
    stem = sheet['url'].rsplit('/', 1)[-1].removesuffix('.tif')
    return {'id': sheet['code'], 'priority': rank, 'minZoom': spec.cell_zoom, 'maxZoom': spec.max_zoom,
            'top': spec.max_zoom, 'level': -1,
            'edition': sheet['edition'], 'footprint': Polygon(sheet['footprintNztm']).wkt, 'claim': claim.wkt,
            'items': [{'id': stem, 'url': sheet['url'], 'sha256': sheet['sha256'], 'file': f'{stem}.tif',
                       'bounds': lonlat_bounds(sheet['rasterBoundsNztm'])}]}


def clean_area(footprint):
    """The footprint without the neat-line band along each edge (edges are NZTM-axis-aligned)."""
    ring = shapely.geometry.polygon.orient(footprint).exterior.coords  # counter-clockwise: inside is left
    strips = []
    for (x0, y0), (x1, y1) in zip(ring, ring[1:]):
        lo_x, hi_x, lo_y, hi_y = min(x0, x1), max(x0, x1), min(y0, y1), max(y0, y1)
        if y0 == y1:
            strips.append(bbox_poly(lo_x, y0, hi_x, y0 + FRAME_M['bottom']) if x1 > x0
                          else bbox_poly(lo_x, y0 - FRAME_M['top'], hi_x, y0))
        else:
            strips.append(bbox_poly(x0 - FRAME_M['right'], lo_y, x0, hi_y) if y1 > y0
                          else bbox_poly(x0, lo_y, x0 + FRAME_M['left'], hi_y))
    return footprint.difference(shapely.union_all(strips))


def encoding():
    return {'options': OPTIONS, 'alpha': ALPHA, 'frameM': FRAME_M}


def build_key(plan_cell, spec):
    """Like cell.build_key, plus each sheet's footprint and claim; sorted so the key ignores plan order."""
    ident = {
        'spec': asdict(spec), 'cell': [spec.cell_zoom, plan_cell['x'], plan_cell['y']],
        'renderVersion': RENDER_VERSION,
        'pmtilesWriter': b.sha256((b.REPO / 'tooling/native-imagery/pmtiles_out.py').read_bytes()),
        'codec': {'libavif': features.version('avif'), 'codecs': _avif.codec_versions(),
                  'gdal': rasterio.__gdal_version__, 'numpy': np.__version__},
        'encoding': encoding(), 'tilePx': b.TILE_PX,
        'sheets': sorted(({'id': s['id'], 'footprint': s['footprint'], 'claim': s['claim'],
                           'items': [i['sha256'] for i in s['items']]} for s in plan_cell['surveys']),
                         key=lambda s: s['id']),
    }
    return b.sha256(b.canonical(ident))


def encode(rgba, z):
    """AVIF q75 4:2:0; fully opaque tiles are encoded as RGB without an alpha plane."""
    opaque = bool((rgba[:, :, 3] == 255).all())
    im = Image.fromarray(np.ascontiguousarray(rgba[:, :, :3]) if opaque else rgba)
    buf = io.BytesIO()
    im.save(buf, format='AVIF', **OPTIONS, **({} if opaque else {'advanced': ALPHA}))
    data = buf.getvalue()
    with Image.open(io.BytesIO(data)) as back:
        mode, arr = back.mode, np.asarray(back.convert('RGBA'))
    if (mode == 'RGBA') == opaque or not np.array_equal(arr[:, :, 3], rgba[:, :, 3]):
        raise RuntimeError(f'z{z}: decoded alpha differs from the rendered alpha')
    return data


def av1c(data):
    """(seq_profile, subsampling_x, subsampling_y) from an AVIF's av1C box."""
    i = data.find(b'av1C')
    return data[i + 5] >> 5, (data[i + 6] >> 3) & 1, (data[i + 6] >> 2) & 1


def shapes(plan_cell):
    """(code, footprint, claim) NZTM geometries of a plan cell's sheets."""
    return [(s['id'], wkt.loads(s['footprint']), wkt.loads(s['claim'])) for s in plan_cell['surveys']]
