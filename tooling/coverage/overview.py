"""Build a layer's overview archive (zooms below cellZoom) from its cells' saved cell-zoom composites.

Each parent tile is the 2×2 box average of its four children (a missing child pixel hides the parent
pixel), so overview levels are area averages of source-derived pixels, never of decoded AVIF.
"""
import json
import os
import numpy as np
import base as b
import cell
import render as r
import topo50

pmtiles_out = b.native_imagery('pmtiles_out')


def overview_key(spec, cell_keys):
    if spec.layer == 'elevation':
        import elevation
        return elevation.overview_key(spec, cell_keys)
    if spec.layer == 'topo50':
        return b.sha256(b.canonical({'overviewOf': sorted(cell_keys), 'renderVersion': topo50.RENDER_VERSION,
                                     'encoding': topo50.encoding()}))
    return b.sha256(b.canonical({'overviewOf': sorted(cell_keys), 'renderVersion': cell.RENDER_VERSION,
                                 'quality': {z: b.QUALITY_BY_ZOOM[z] for z in range(spec.min_zoom, spec.cell_zoom)}}))


def build(spec, records, out_dir):
    """records: cell records with 'x', 'y', 'sha256'. Returns (path, sha256, perZoom stats)."""
    px = b.TILE_PX
    level = {}
    for rec in records:
        a = np.load(out_dir / f"{rec['sha256']}.npz")['rgba']
        level[(rec['x'], rec['y'])] = r.to_float(a)
    tiles, stats = {}, {}
    for z in range(spec.cell_zoom - 1, spec.min_zoom - 1, -1):
        parents = {}
        for (x, y) in sorted({(x >> 1, y >> 1) for x, y in level}):
            rgb = np.zeros((2 * px, 2 * px, 3), np.float32)
            alpha = np.zeros((2 * px, 2 * px), bool)
            for dx in (0, 1):
                for dy in (0, 1):
                    child = level.get((2 * x + dx, 2 * y + dy))
                    if child is not None:
                        rgb[dy * px:(dy + 1) * px, dx * px:(dx + 1) * px] = child[0]
                        alpha[dy * px:(dy + 1) * px, dx * px:(dx + 1) * px] = child[1]
            prgb, palpha = r.box(rgb, alpha)
            if not palpha.any():
                continue
            parents[(x, y)] = (prgb, palpha)
            rgba, _ = r.composite([('layer', prgb, palpha)])
            data = (topo50.encode if spec.layer == 'topo50' else cell.encode)(rgba, z)
            tiles[(z, x, y)] = data
            s = stats.setdefault(str(z), {'tiles': 0, 'bytes': 0})
            s['tiles'] += 1
            s['bytes'] += len(data)
        level = parents
    tmp = out_dir / '.overview.pmtiles'
    zs = sorted(tiles)
    w = min(b.tile_lonlat_bounds(*k)[0] for k in zs)
    s_ = min(b.tile_lonlat_bounds(*k)[1] for k in zs)
    e = max(b.tile_lonlat_bounds(*k)[2] for k in zs)
    n = max(b.tile_lonlat_bounds(*k)[3] for k in zs)
    pmtiles_out.write(tmp, tiles, (w, s_, e, n), ((w + e) / 2, (s_ + n) / 2, spec.min_zoom), {})
    digest = b.sha256_file(tmp)
    with tmp.open('rb') as fh:
        os.fsync(fh.fileno())
    final = out_dir / f'{digest}.pmtiles'
    tmp.replace(final)
    b.fsync_dir(out_dir)
    return final, digest, stats


def ensure(con, spec, records):
    """Cached by the set of cell build keys, so an unchanged layer reuses its overview object."""
    con.execute('CREATE TABLE IF NOT EXISTS overviews(key TEXT PRIMARY KEY, layer TEXT, sha256 TEXT, path TEXT, stats TEXT)')
    key = overview_key(spec, [rec['key'] for rec in records])
    row = con.execute('SELECT path, sha256 FROM overviews WHERE key = ?', (key,)).fetchone()
    if row and os.path.isfile(row[0]) and b.sha256_file(row[0]) == row[1]:
        return row[0]
    con.execute('DELETE FROM overviews WHERE key = ?', (key,))
    if spec.layer == 'elevation':
        import elevation
        path, digest, stats = elevation.build_overview(spec, records, b.STATE / 'cells' / spec.layer)
    else:
        path, digest, stats = build(spec, records, b.STATE / 'cells' / spec.layer)
    con.execute('INSERT INTO overviews VALUES (?,?,?,?,?)', (key, spec.layer, digest, str(path), json.dumps(stats)))
    con.commit()
    print(f'{spec.layer} overview {digest}: {stats}')
    return str(path)
