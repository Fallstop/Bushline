"""Plan aerial cells: which surveys are visible per zoom, which items to read, and at which COG level.

  plan.py REGION   reads tooling/coverage/regions/REGION.json, writes STATE/plans/REGION.json
"""
import json
import math
import sys
import shapely
from shapely.geometry import box as bbox_poly
import base as b
import stac

# Hiders are shrunk and the survey's own footprint grown before pruning, so generalised capture
# areas cannot drop pixels that the per-pixel composite would have shown (~20 m at NZ latitudes).
HIDE_MARGIN_DEG = 2e-4
MIN_AREA_DEG2 = 1e-9
MAX_SATELLITE_RES_M = 5.0  # the 10 m satellite mosaic is its own layer, not part of aerial


def active_range(s):
    """Zooms where a survey claims pixels: basemaps minZoom is for 256 px tiles, ours are 512 px."""
    lo = max(b.CELL_ZOOM, s['basemapsMinZoom'] - 1)
    return lo, b.nominal_max_zoom(s['resolutionMetres'])


def read_level(res, zoom, south_lat):
    """Coarsest COG level (-1 native, k = k-th overview, factor 2^(k+1)) still finer than the zoom's pixels."""
    target = b.ground_m_per_px(zoom, south_lat)
    level = -1
    while res * 2 ** (level + 2) <= target * (1 + 1e-9):
        level += 1
    return level


def cells_for(region):
    out = {}
    for entry in region['cells']:
        lon, lat = entry['lonlat']
        x0, y0 = b.lonlat_to_tile(lon, lat, b.CELL_ZOOM)
        n = entry.get('n', 1)
        for dx in range(n):
            for dy in range(n):
                out[(x0 + dx, y0 + dy)] = {'label': entry['label'], 'terrain': entry['terrain'],
                                           'tier': entry.get('tier', 0)}
    return out


def plan_cell(x, y, meta, surveys):
    w, s, e, n = b.tile_lonlat_bounds(b.CELL_ZOOM, x, y)
    cell = bbox_poly(w, s, e, n)
    cands = []
    for sv in surveys:
        lo, hi = active_range(sv)
        if sv['resolutionMetres'] >= MAX_SATELLITE_RES_M or hi < 15 or lo > hi:
            continue
        bw, bs, be, bn = sv['bbox']
        if be < w or bw > e or bn < s or bs > n:
            continue
        cap = stac.capture_area(sv).intersection(cell.buffer(1e-3))
        if cap.area > MIN_AREA_DEG2:
            cands.append((sv, lo, hi, cap))
    cands.sort(key=lambda c: -c[0]['priority'])
    chosen = []
    for i, (sv, lo, hi, cap) in enumerate(cands):
        grown = cap.buffer(HIDE_MARGIN_DEG)
        draw, union = [], None
        for z in range(lo, hi + 1):
            hiders = [c[3].buffer(-HIDE_MARGIN_DEG) for c in cands[:i] if c[1] <= z]
            vis = grown.difference(shapely.union_all(hiders)) if hiders else grown
            if vis.area > MIN_AREA_DEG2:
                draw.append(z)
                union = vis if union is None else union.union(vis)
        if not draw:
            continue
        items = stac.items(sv, within=union)
        if not items:
            continue
        level = read_level(sv['resolutionMetres'], max(draw), s)
        chosen.append({
            'id': sv['id'], 'priority': sv['priority'], 'minZoom': lo, 'maxZoom': hi, 'top': max(draw),
            'resolutionMetres': sv['resolutionMetres'], 'level': level,
            'items': [{'id': it['id'], 'url': it['url'], 'sha256': it['sha256'],
                       'bounds': list(it['geometry'].bounds)} for it in items],
        })
    return {'x': x, 'y': y, **meta, 'hilbert': b.hilbert(x, y), 'surveys': chosen}


def main():
    name = sys.argv[1]
    region = json.loads((b.REPO / 'tooling/coverage/regions' / f'{name}.json').read_text())
    lock = stac.load_lock(region['lock'])
    cells = [plan_cell(x, y, meta, lock['surveys']) for (x, y), meta in sorted(cells_for(region).items())]
    cells.sort(key=lambda c: (c['tier'], c['hilbert']))
    for c in cells:
        print(f"{c['x']}/{c['y']} {c['terrain']:<12} " + ', '.join(
            f"{s['id']}[z{s['minZoom']}-{s['top']} L{s['level']} {len(s['items'])} items]" for s in c['surveys']),
            file=sys.stderr)
    b.save_json(b.STATE / 'plans' / f'{name}.json', {'region': name, 'lock': region['lock'],
                                                     'lockSha256': b.sha256_file(b.LOCKS / f"{region['lock']}.json"),
                                                     'cells': cells})


if __name__ == '__main__':
    main()
