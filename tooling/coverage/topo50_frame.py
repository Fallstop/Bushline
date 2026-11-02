"""Measure how far each sheet's neat line reaches inside its footprint (checks topo50.FRAME_M).

  topo50_frame.py LOCK | CRAWL.json   reads sheets from SOURCES/topo50 (missing files are skipped)

Per sheet and side, rows (or columns) from the raster edge inwards are compared over the middle 60%
of that side: a row whose median red is below 60% of the median red of rows 20-40 is neat line (the
line is cyan, red 0; medians ignore map content that happens to run along the edge). The reach is the
distance from the footprint edge to the centre of the deepest such row; topo50_render.deframe
replaces pixels whose centres lie within FRAME_M[side] of that edge.
"""
import json
import sys
from collections import Counter
import numpy as np
import rasterio
from shapely.geometry import Polygon, box
import base as b
import topo50

DEPTH = 41


def reach(red, start_m, res):
    """red: (DEPTH,) median red per row from the edge inwards; start_m: footprint edge to row 0's centre."""
    ref = np.median(red[20:DEPTH])
    dark = [k for k in range(20) if red[k] < 0.6 * ref]
    return None if not dark else round(max(dark) * res + start_m, 2)


def sides(path, foot):
    l, bot, r, t = foot
    with rasterio.open(path) as d:
        a = d.read(1)
        res, bd = d.res[0], d.bounds
    h, w = a.shape
    mid_c, mid_r = slice(w // 5, 4 * w // 5), slice(h // 5, 4 * h // 5)
    out = {
        'top': reach(np.median(a[:DEPTH, mid_c], axis=1), (t - bd.top) + res / 2, res),
        'bottom': reach(np.median(a[::-1][:DEPTH, mid_c], axis=1), (bd.bottom - bot) + res / 2, res),
        'left': reach(np.median(a[mid_r, :DEPTH], axis=0), (bd.left - l) + res / 2, res),
        'right': reach(np.median(a[mid_r, ::-1][:, :DEPTH], axis=0), (r - bd.right) + res / 2, res),
    }
    return out


def main():
    lock = json.loads(open(sys.argv[1]).read()) if sys.argv[1].endswith('.json') else topo50.load_lock(sys.argv[1])
    rows = []
    for s in lock['sheets']:
        foot = Polygon(s['footprintNztm'])
        if not foot.equals(box(*foot.bounds)):
            continue  # irregular outline: its sides are not all raster edges
        path = b.SOURCES / 'topo50' / s['url'].rsplit('/', 1)[-1]
        if path.exists():
            rows.append({'code': s['code'], **sides(path, foot.bounds)})
    sides_ = ('top', 'bottom', 'left', 'right')
    print(json.dumps({'sheets': len(rows), 'frameM': topo50.FRAME_M,
                      'reachM': {k: dict(Counter(str(r[k]) for r in rows)) for k in sides_},
                      'overFrame': [r for r in rows if any(r[k] is not None and r[k] > topo50.FRAME_M[k] for k in sides_)]}))


if __name__ == '__main__':
    main()
