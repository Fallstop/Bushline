"""Merge LDS's one-layer-per-file Topo250 GeoPackage export into one GeoPackage.

    python3 -I tools/topo250-merge.py EXPORT_DIR OUT.gpkg

EXPORT_DIR holds the unzipped export (<layer>/<layer>.gpkg). Tables are
renamed from `nz_contours_topo_1250k` to `contours`; the R-tree index, the
geometry-column and contents rows come along, which is all the renderer reads.
See "Topo250" in toporender/README.md.
"""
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


def short(name):
    return re.sub(r'_topo_1250k$', '', re.sub(r'^nz_(chatham_island_)?', '', name))


def rings(blob):
    """Exterior rings of a GeoPackage (Multi)Polygon blob, as flat x, y tuples."""
    env = {0: 0, 1: 32, 2: 48, 3: 48, 4: 64}[(blob[3] >> 1) & 7]
    b, out = memoryview(blob)[8 + env:], []

    def geometry(i):
        order = '<' if b[i] == 1 else '>'
        kind = struct.unpack_from(order + 'I', b, i + 1)[0] % 1000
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
            pts = struct.unpack_from(order + f'{2 * m}d', b, i + 4)
            if r == 0:
                out.append(pts)
            i += 4 + 16 * m
        return i

    geometry(0)
    return out


def sea_table(db):
    """`sea`: one polygon, a box round all the land with every land outline as
    a hole (filled even-odd), so the sea can be printed over the relief."""
    land = [ring for (g,) in db.execute('select geom from coastlines_and_islands_polygons') for ring in rings(g)]
    xs = [v for ring in land for v in ring[0::2]]
    ys = [v for ring in land for v in ring[1::2]]
    x0, y0, x1, y1 = min(xs) - 50000, min(ys) - 50000, max(xs) + 50000, max(ys) + 50000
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
    print(f'sea: {len(land)} land outlines as holes')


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
sea_table(db)
db.execute('pragma application_id = 1196444487')  # 'GPKG'
db.execute('pragma user_version = 10300')
db.commit()
db.execute('vacuum')
db.close()
tmp.replace(out)
for name, gtype, count in tables:
    print(f'{name:32} {gtype:16} {count:>8}')
print(f'{len(tables)} tables -> {out}')
