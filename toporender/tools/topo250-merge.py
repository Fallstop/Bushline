"""Merge LDS's one-layer-per-file Topo250 GeoPackage export into one GeoPackage.

    python3 -I tools/topo250-merge.py EXPORT_DIR OUT.gpkg [CHATHAM_DIR]

EXPORT_DIR holds the unzipped export (<layer>/<layer>.gpkg). CHATHAM_DIR
holds the Chatham Islands export (NZGD2000), which is reprojected to NZTM
and appended to the tables of the same name. Tables are
renamed from `nz_contours_topo_1250k` to `contours`; the R-tree index, the
geometry-column and contents rows come along, which is all the renderer reads.
See "Topo250" in toporender/README.md.
"""
import math
import pathlib
import re
import struct
import sqlite3
import sys

src, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
tmp = out.with_suffix('.part')
tmp.unlink(missing_ok=True)
db = sqlite3.connect(tmp)
db.executescript('''
create table gpkg_spatial_ref_sys (srs_name text not null, srs_id integer primary key, organization text not null,
  organization_coordsys_id integer not null, definition text not null, description text);
create table gpkg_contents (table_name text primary key, data_type text not null, identifier text unique, description text default '',
  last_change datetime, min_x double, min_y double, max_x double, max_y double, srs_id integer);
create table gpkg_geometry_columns (table_name text not null, column_name text not null, geometry_type_name text not null,
  srs_id integer not null, z tinyint not null, m tinyint not null, primary key (table_name, column_name));
''')


def to_nztm(lon, lat):
    """NZGD2000 longitude and latitude to NZTM (Kruger series on GRS80, as
    topo_core::proj); west longitudes (the Chatham Islands) wrap east."""
    a, f, k0, lon0, fe, fn = 6378137.0, 1 / 298.257222101, 0.9996, 173.0, 1600000.0, 10000000.0
    n = f / (2 - f)
    big_a = a / (1 + n) * (1 + n ** 2 / 4 + n ** 4 / 64)
    alpha = (n / 2 - 2 * n ** 2 / 3 + 5 * n ** 3 / 16 + 41 * n ** 4 / 180, 13 * n ** 2 / 48 - 3 * n ** 3 / 5 + 557 * n ** 4 / 1440,
             61 * n ** 3 / 240 - 103 * n ** 4 / 140, 49561 * n ** 4 / 161280)
    if lon < 0:
        lon += 360
    phi, lam = math.radians(lat), math.radians(lon - lon0)
    e = 2 * math.sqrt(n) / (1 + n)
    t = math.sinh(math.atanh(math.sin(phi)) - e * math.atanh(e * math.sin(phi)))
    xi1, eta1 = math.atan2(t, math.cos(lam)), math.atanh(math.sin(lam) / math.sqrt(1 + t * t))
    xi = xi1 + sum(al * math.sin(2 * j * xi1) * math.cosh(2 * j * eta1) for j, al in enumerate(alpha, 1))
    eta = eta1 + sum(al * math.cos(2 * j * xi1) * math.sinh(2 * j * eta1) for j, al in enumerate(alpha, 1))
    return fe + k0 * big_a * eta, fn + k0 * big_a * xi


def short(name):
    return re.sub(r'_topo_1250k$', '', re.sub(r'^nz_(chatham_island_)?', '', name))


def header(b, i):
    """Byte order, geometry kind and coordinates per point of the WKB at `i`
    (ISO codes: +1000 Z, +2000 M, +3000 ZM)."""
    order = '<' if b[i] == 1 else '>'
    code = struct.unpack_from(order + 'I', b, i + 1)[0]
    return order, code % 1000, 2 + (code // 1000 in (1, 3)) + (code // 1000 in (2, 3))


def rings(blob):
    """Exterior rings of a GeoPackage (Multi)Polygon blob, as flat x, y tuples."""
    env = {0: 0, 1: 32, 2: 48, 3: 48, 4: 64}[(blob[3] >> 1) & 7]
    b, out = memoryview(blob)[8 + env:], []

    def geometry(i):
        order, kind, dims = header(b, i)
        i += 5
        if kind == 6:
            (n,) = struct.unpack_from(order + 'I', b, i)
            i += 4
            for _ in range(n):
                i = geometry(i)
            return i
        assert kind == 3, f'unexpected WKB type {kind}'
        (n,) = struct.unpack_from(order + 'I', b, i)
        i += 4
        for r in range(n):
            (m,) = struct.unpack_from(order + 'I', b, i)
            pts = struct.unpack_from(order + f'{dims * m}d', b, i + 4)
            if r == 0:
                out.append(tuple(v for k in range(m) for v in pts[dims * k:dims * k + 2]))
            i += 4 + 8 * dims * m
        return i

    geometry(0)
    return out


def inside(x, y, ring):
    """Whether (x, y) is inside a flat x, y ring (even-odd)."""
    hit = False
    for i in range(0, len(ring) - 2, 2):
        x0, y0, x1, y1 = ring[i], ring[i + 1], ring[i + 2], ring[i + 3]
        if (y0 > y) != (y1 > y) and x < (x1 - x0) * (y - y0) / (y1 - y0) + x0:
            hit = not hit
    return hit


def reproject(blob):
    """A GeoPackage geometry blob in NZGD2000 rewritten in NZTM, with no
    envelope, and its NZTM bounding box."""
    env = {0: 0, 1: 32, 2: 48, 3: 48, 4: 64}[(blob[3] >> 1) & 7]
    b, out, xs, ys = memoryview(blob)[8 + env:], bytearray(), [], []

    def geometry(i):
        order, kind, dims = header(b, i)
        out.extend(struct.pack('<BI', 1, struct.unpack_from(order + 'I', b, i + 1)[0]))
        i += 5

        def points(i, n):
            for k in range(n):
                v = struct.unpack_from(order + f'{dims}d', b, i + 8 * dims * k)
                x, y = to_nztm(v[0], v[1])
                xs.append(x)
                ys.append(y)
                out.extend(struct.pack(f'<{dims}d', x, y, *v[2:]))
            return i + 8 * dims * n

        if kind == 1:
            return points(i, 1)
        (n,) = struct.unpack_from(order + 'I', b, i)
        out.extend(struct.pack('<I', n))
        i += 4
        if kind == 2:
            return points(i, n)
        for _ in range(n):
            if kind == 3:
                (m,) = struct.unpack_from(order + 'I', b, i)
                out.extend(struct.pack('<I', m))
                i = points(i + 4, m)
            else:
                i = geometry(i)
        return i

    geometry(0)
    return b'GP' + struct.pack('<BBi', 0, 1, 2193) + bytes(out), (min(xs), max(xs), min(ys), max(ys))


def append_chatham(db, path):
    """Append a Chatham Islands GeoPackage's table, reprojected, to the merged
    table of the same name (created if the mainland has none). Returns the
    table name and the NZTM boxes of its features."""
    db.execute('attach ? as s', (str(path),))
    (table, geom, gtype) = db.execute('select table_name, column_name, geometry_type_name from s.gpkg_geometry_columns').fetchone()
    name = short(table)
    have = [r[1] for r in db.execute(f'pragma main.table_info("{name}")')]
    if not have:
        sql = db.execute("select sql from s.sqlite_master where type = 'table' and name = ?", (table,)).fetchone()[0]
        db.execute(sql.replace(f'"{table}"', f'"{name}"', 1).replace(f'CREATE TABLE {table}', f'CREATE TABLE "{name}"', 1))
        db.execute(f'create virtual table "rtree_{name}_{geom}" using rtree(id, minx, maxx, miny, maxy)')
        db.execute('insert into gpkg_geometry_columns values (?, ?, ?, 2193, 0, 0)', (name, geom, gtype))
        db.execute("insert into gpkg_contents (table_name, data_type, identifier, srs_id) values (?, 'features', ?, 2193)", (name, name))
        have = [r[1] for r in db.execute(f'pragma main.table_info("{name}")')]
    (mgeom,) = db.execute('select column_name from gpkg_geometry_columns where table_name = ?', (name,)).fetchone()
    pk = [r[1] for r in db.execute(f'pragma main.table_info("{name}")') if r[5] == 1][0]
    src = [r[1] for r in db.execute(f'pragma s.table_info("{table}")')]
    common = [c for c in src if c in have and c not in (geom, mgeom, pk)]
    boxes = []
    for row in db.execute(f'select "{geom}", {", ".join(f"""\"{c}\"""" for c in common) or "null"} from s."{table}" where "{geom}" is not null').fetchall():
        blob, box = reproject(row[0])
        cols = [mgeom] + common
        cur = db.execute(f'insert into "{name}" ({", ".join(f"""\"{c}\"""" for c in cols)}) values ({", ".join("?" * len(cols))})',
                         (blob, *row[1:1 + len(common)]))
        db.execute(f'insert into "rtree_{name}_{mgeom}" values (?, ?, ?, ?, ?)', (cur.lastrowid, *box))
        boxes.append(box)
    db.commit()
    db.execute('detach s')
    return name, boxes


def sea_table(db):
    """`sea`: one polygon, a box far round all the land with every land outline
    as a hole (filled even-odd), so the sea can be printed over the relief."""
    land = [ring for (g,) in db.execute('select geom from coastlines_and_islands_polygons where geom is not null') for ring in rings(g)]
    # Even-odd would turn land inside other land back into sea: leave out any
    # outline that lies within another (an island in a lagoon).
    boxes = [(min(r[0::2]), min(r[1::2]), max(r[0::2]), max(r[1::2])) for r in land]
    nested = {i for i, (r, b) in enumerate(zip(land, boxes))
              if any(j != i and o[0] <= b[0] and o[1] <= b[1] and o[2] >= b[2] and o[3] >= b[3] and inside(r[0], r[1], land[j])
                     for j, o in enumerate(boxes))}
    land = [r for i, r in enumerate(land) if i not in nested]
    # Far beyond the land: overview tiles reach 2,048 km and more, and every
    # bit of a tile the land does not cover must be sea, not paper.
    x0, y0, x1, y1 = -2048000.0, 2048000.0, 6144000.0, 10240000.0
    box = (x0, y0, x1, y0, x1, y1, x0, y1, x0, y0)
    wkb = struct.pack('<BII', 1, 3, 1 + len(land))
    for ring in [box] + land:
        wkb += struct.pack('<I', len(ring) // 2) + struct.pack(f'<{len(ring)}d', *ring)
    blob = b'GP' + struct.pack('<BBi', 0, 1, 2193) + wkb
    db.execute('create table sea (fid integer primary key autoincrement not null, geom POLYGON)')
    db.execute('insert into sea (fid, geom) values (1, ?)', (blob,))
    db.execute('create virtual table rtree_sea_geom using rtree(id, minx, maxx, miny, maxy)')
    db.execute('insert into rtree_sea_geom values (1, ?, ?, ?, ?)', (x0, x1, y0, y1))
    db.execute("insert into gpkg_geometry_columns values ('sea', 'geom', 'POLYGON', 2193, 0, 0)")
    db.execute("insert into gpkg_contents (table_name, data_type, identifier, srs_id) values ('sea', 'features', 'Sea', 2193)")
    db.commit()
    print(f'sea: {len(land)} land outlines as holes, {len(nested)} nested ones left out')


def lines(blob):
    """Parts of a GeoPackage (Multi)LineString blob, as lists of (x, y)."""
    env = {0: 0, 1: 32, 2: 48, 3: 48, 4: 64}[(blob[3] >> 1) & 7]
    b, out = memoryview(blob)[8 + env:], []

    def geometry(i):
        order, kind, dims = header(b, i)
        i += 5
        (n,) = struct.unpack_from(order + 'I', b, i)
        i += 4
        if kind == 5:
            for _ in range(n):
                i = geometry(i)
            return i
        assert kind == 2, f'unexpected WKB type {kind}'
        pts = struct.unpack_from(order + f'{dims * n}d', b, i)
        out.append([(pts[dims * k], pts[dims * k + 1]) for k in range(n)])
        return i + 8 * dims * n

    geometry(0)
    return out


def river_chains(db):
    """`river_chains`: river centrelines joined end to end, through each
    junction along the straightest branch (under 60 degrees of turn), so a name
    can be laid along a long stretch of its river."""
    parts = [p for (g,) in db.execute('select geom from river_centrelines where geom is not null') for p in lines(g) if len(p) >= 2]
    ends = {}
    for i, p in enumerate(parts):
        for end in (p[0], p[-1]):
            ends.setdefault(end, []).append(i)
    used, chains = [False] * len(parts), []
    for start in range(len(parts)):
        if used[start]:
            continue
        used[start] = True
        chain = list(parts[start])
        for forward in (True, False):
            while True:
                tip, before = (chain[-1], chain[-2]) if forward else (chain[0], chain[1])
                heading = math.atan2(tip[1] - before[1], tip[0] - before[0])
                best = None
                for j in ends.get(tip, []):
                    if used[j]:
                        continue
                    seg = parts[j] if parts[j][0] == tip else parts[j][::-1]
                    turn = abs((math.atan2(seg[1][1] - tip[1], seg[1][0] - tip[0]) - heading + math.pi) % (2 * math.pi) - math.pi)
                    if turn < math.radians(60) and (best is None or turn < best[0]):
                        best = (turn, j, seg)
                if best is None:
                    break
                used[best[1]] = True
                seg = best[2]
                chain = chain + seg[1:] if forward else seg[::-1][:-1] + chain
        chains.append(chain)
    db.execute('create table river_chains (fid integer primary key autoincrement not null, geom LINESTRING)')
    db.execute('create virtual table rtree_river_chains_geom using rtree(id, minx, maxx, miny, maxy)')
    for i, c in enumerate(chains, 1):
        wkb = struct.pack('<BII', 1, 2, len(c)) + struct.pack(f'<{2 * len(c)}d', *(v for p in c for v in p))
        db.execute('insert into river_chains values (?, ?)', (i, b'GP' + struct.pack('<BBi', 0, 1, 2193) + wkb))
        xs, ys = [p[0] for p in c], [p[1] for p in c]
        db.execute('insert into rtree_river_chains_geom values (?, ?, ?, ?, ?)', (i, min(xs), max(xs), min(ys), max(ys)))
    db.execute("insert into gpkg_geometry_columns values ('river_chains', 'geom', 'LINESTRING', 2193, 0, 0)")
    db.execute("insert into gpkg_contents (table_name, data_type, identifier, srs_id) values ('river_chains', 'features', 'River chains', 2193)")
    db.commit()
    print(f'river_chains: {len(parts)} parts joined into {len(chains)} chains')


tables = []
for path in sorted(src.glob('*/*.gpkg')):
    db.execute('attach ? as s', (str(path),))
    for (table, geom, gtype, srs, z, m) in db.execute('select table_name, column_name, geometry_type_name, srs_id, z, m from s.gpkg_geometry_columns').fetchall():
        name = short(table)
        sql = db.execute("select sql from s.sqlite_master where type = 'table' and name = ?", (table,)).fetchone()[0]
        db.execute(sql.replace(f'"{table}"', f'"{name}"', 1).replace(f'CREATE TABLE {table}', f'CREATE TABLE "{name}"', 1))
        db.execute(f'insert into "{name}" select * from s."{table}"')
        db.execute(f'create virtual table "rtree_{name}_{geom}" using rtree(id, minx, maxx, miny, maxy)')
        db.execute(f'insert into "rtree_{name}_{geom}" select id, minx, maxx, miny, maxy from s."rtree_{table}_{geom}"')
        db.execute('insert or ignore into gpkg_spatial_ref_sys select * from s.gpkg_spatial_ref_sys where srs_id = ?', (srs,))
        db.execute('insert into gpkg_geometry_columns values (?, ?, ?, ?, ?, ?)', (name, geom, gtype, srs, z, m))
        db.execute('insert into gpkg_contents select ?, data_type, identifier, description, last_change, min_x, min_y, max_x, max_y, srs_id '
                   'from s.gpkg_contents where table_name = ?', (name, table))
        count = db.execute(f'select count(*) from "{name}"').fetchone()[0]
        tables.append((name, gtype, count))
    db.commit()
    db.execute('detach s')
# The NZTM coastline layer already includes the Chatham Islands, so the sea
# is cut from it alone; their island polygons would only duplicate it.
chatham_box = None
if len(sys.argv) > 3:
    for path in sorted(pathlib.Path(sys.argv[3]).glob('*/*.gpkg')):
        name, boxes = append_chatham(db, path)
        tables.append((f'{name} (Chatham)', '', len(boxes)))
        if name == 'island_polygons':
            chatham_box = (min(b[0] for b in boxes), min(b[2] for b in boxes), max(b[1] for b in boxes), max(b[3] for b in boxes))
sea_table(db)
river_chains(db)
db.execute('pragma application_id = 1196444487')  # 'GPKG'
db.execute('pragma user_version = 10300')
db.commit()
db.execute('vacuum')
db.close()
tmp.replace(out)
for name, gtype, count in tables:
    print(f'{name:32} {gtype:16} {count:>8}')
print(f'{len(tables)} tables -> {out}')
if chatham_box:
    print('Chatham Islands NZTM extent: ' + ','.join(f'{v:.0f}' for v in chatham_box))
