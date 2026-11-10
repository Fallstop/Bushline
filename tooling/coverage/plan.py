"""Plan aerial cells: which surveys are visible per zoom, which items to read, and at which COG level.

  plan.py REGION   reads tooling/coverage/regions/REGION.json, writes STATE/plans/REGION.json
"""
import json
import math
import sys
import time
import shapely
from shapely.geometry import box as bbox_poly
import base as b
import cell as cellmod
import stac
import tiers
import topo50

# Hiders are shrunk and the survey's own footprint grown before pruning, so generalised capture
# areas cannot drop pixels that the per-pixel composite would have shown (~20 m at NZ latitudes).
HIDE_MARGIN_DEG = 2e-4
MIN_AREA_DEG2 = 1e-9
MAX_AERIAL_RES_M = 5.0  # the 10 m satellite mosaic is its own layer, not part of aerial


def active_range(s, spec=cellmod.AERIAL):
    """Zooms where a survey claims pixels: basemaps minZoom is for 256 px tiles, ours are 512 px."""
    lo = max(spec.min_zoom, s['basemapsMinZoom'] - 1)
    return lo, min(spec.max_zoom, b.nominal_max_zoom(s['resolutionMetres']))


def eligible(sv, region, spec):
    if 'surveys' in region:
        return sv['id'] in region['surveys']
    if spec.layer == 'elevation':
        return True
    return spec.layer == 'aerial' and sv['resolutionMetres'] < MAX_AERIAL_RES_M


def read_level(res, zoom, south_lat):
    """Coarsest COG level (-1 native, k = k-th overview, factor 2^(k+1)) still finer than the zoom's pixels."""
    target = b.ground_m_per_px(zoom, south_lat)
    level = -1
    while res * 2 ** (level + 2) <= target * (1 + 1e-9):
        level += 1
    return level


def cells_for(region, spec, surveys):
    out = {}
    if region.get('cover') in ('capture', 'tiers'):
        # coverSurveys picks cells by those surveys' captures only; every eligible survey still draws in them.
        picks = [sv for sv in surveys if sv['id'] in region['coverSurveys']] if 'coverSurveys' in region else surveys
        if not picks:
            raise SystemExit('coverSurveys names no survey in the lock')
        area = shapely.union_all([stac.capture_area(sv) for sv in picks])
        areas = tiers.tier_areas(region['docSnapshot']) if region['cover'] == 'tiers' else None
        w, s, e, n = area.bounds
        x0, y0 = b.lonlat_to_tile(w, n, spec.cell_zoom)
        x1, y1 = b.lonlat_to_tile(e, s, spec.cell_zoom)
        for x in range(x0, x1 + 1):
            for y in range(y0, y1 + 1):
                poly = bbox_poly(*b.tile_lonlat_bounds(spec.cell_zoom, x, y))
                if not area.intersects(poly):
                    continue
                t = tiers.tier(poly, areas) if areas else 0
                if areas is None or t in region['tiers']:
                    out[(x, y)] = {'label': region['name'], 'terrain': 'all', 'tier': t}
        return out
    for entry in region['cells']:
        lon, lat = entry['lonlat']
        x0, y0 = b.lonlat_to_tile(lon, lat, spec.cell_zoom)
        n = entry.get('n', 1)
        for dx in range(n):
            for dy in range(n):
                out[(x0 + dx, y0 + dy)] = {'label': entry['label'], 'terrain': entry['terrain'],
                                           'tier': entry.get('tier', 0)}
    return out


def plan_cell(x, y, meta, surveys, spec=cellmod.AERIAL):
    w, s, e, n = b.tile_lonlat_bounds(spec.cell_zoom, x, y)
    cell = bbox_poly(w, s, e, n)
    cands = []
    for sv in surveys:
        lo, hi = active_range(sv, spec)
        if hi < spec.block_zoom or lo > hi:
            continue
        bw, bs, be, bn = sv['bbox']
        if be < w or bw > e or bn < s or bs > n:
            continue
        full = stac.capture_area(sv)
        cap = full.intersection(cell.buffer(1e-3))
        if cap.area > MIN_AREA_DEG2:
            # As a hider, clip wider than the grown survey so shrinking it cannot open a false ring.
            hider = full.intersection(cell.buffer(1e-3 + 3 * HIDE_MARGIN_DEG)).buffer(-HIDE_MARGIN_DEG)
            cands.append((sv, lo, hi, cap, hider))
    cands.sort(key=lambda c: -c[0]['priority'])
    chosen = []
    for i, (sv, lo, hi, cap, _) in enumerate(cands):
        grown = cap.buffer(HIDE_MARGIN_DEG)
        draw, union = [], None
        for z in range(lo, hi + 1):
            hiders = [c[4] for c in cands[:i] if c[1] <= z]
            vis = grown.difference(shapely.union_all(hiders)) if hiders else grown
            if vis.area > MIN_AREA_DEG2:
                draw.append(z)
                union = vis if union is None else union.union(vis)
        if not draw:
            continue
        items = stac.items(sv, within=union)
        if not items:
            continue
        # cell.block_job renders at least at the block zoom, so read a level fine enough for it.
        level = read_level(sv['resolutionMetres'], max(max(draw), spec.block_zoom), s)
        chosen.append({
            'id': sv['id'], 'priority': sv['priority'], 'minZoom': lo, 'maxZoom': hi, 'top': max(draw),
            'resolutionMetres': sv['resolutionMetres'], 'level': level,
            'items': [{'id': it['id'], 'url': it['url'], 'sha256': it['sha256'],
                       'bounds': list(it['geometry'].bounds)} for it in items],
        })
    return {'x': x, 'y': y, **meta, 'hilbert': b.hilbert(x, y, spec.cell_zoom), 'surveys': chosen}


def main():
    name = sys.argv[1]
    region = json.loads((b.REPO / 'tooling/coverage/regions' / f'{name}.json').read_text())
    spec = cellmod.SPECS[region.get('layer', 'aerial')]
    if spec.layer == 'topo50':  # sheets, not STAC surveys: each sheet is a source with one GeoTIFF item
        _, cells = topo50.plan(region, spec)
    elif spec.layer == 'elevation':
        import elevation
        _, cells = elevation.plan(region, spec)
    else:
        lock = stac.load_lock(region['lock'])
        surveys = [sv for sv in lock['surveys'] if eligible(sv, region, spec)]
        todo = sorted(cells_for(region, spec, surveys).items())
        cells, start, said = [], time.monotonic(), time.monotonic()
        for (x, y), meta in todo:
            cells.append(plan_cell(x, y, meta, surveys, spec))
            # National tiers take hours of STAC item reads, and nothing else shows how far along they are.
            if time.monotonic() - said >= 60 or len(cells) == len(todo):
                said = time.monotonic()
                print(f'planned {len(cells)}/{len(todo)} cells in {said - start:.0f} s', file=sys.stderr, flush=True)
    # Cells with no surveys stay in the plan: building them records an empty cell, which retires
    # imagery an earlier lock produced there.
    cells.sort(key=lambda c: (c['tier'], c['hilbert']))
    for c in cells:
        print(f"{c['x']}/{c['y']} {c['terrain']:<12} " + ', '.join(
            f"{s['id']}[z{s['minZoom']}-{s['top']} L{s['level']} {len(s['items'])} items]" for s in c['surveys']),
            file=sys.stderr)
    b.save_json(b.STATE / 'plans' / f'{name}.json', {'region': name, 'layer': spec.layer, 'lock': region['lock'],
                                                     'lockSha256': b.sha256_file(b.LOCKS / f"{region['lock']}.json"),
                                                     'cells': cells})


if __name__ == '__main__':
    main()
