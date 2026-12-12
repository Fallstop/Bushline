"""Independently check an Android area receipt against a release and (optionally) a file snapshot."""
import argparse
import hashlib
import json
from io import BytesIO
from math import asinh, floor, pi, radians, tan
from pathlib import Path
import struct
import tarfile

from rasterio.warp import transform
from shapely.geometry import Polygon, box

from release_tile import read_tile


def verify(condition, context):
    if not condition:
        raise ValueError(context)


def varints(src):
    def uint():
        value = 0
        for shift in range(0, 64, 7):
            b = src.read(1)
            verify(b, "Truncated Topo record")
            value |= (b[0] & 127) << shift
            if b[0] < 128:
                return value
        raise ValueError("Oversized varint")

    def signed():
        n = uint()
        return (n >> 1) ^ -(n & 1)

    return uint, signed


def topo_receipt(data):
    """Read an existing text plan or the compact Android BPN2 list."""
    packs = []
    if not data.startswith(b"BPN2"):
        src = BytesIO(data)
        magic, version, fetch = src.readline().split()
        verify((magic, version) == (b"bushline-topo-pins", b"1"), "Invalid Topo receipt")
        for line in src:
            name, count = line.decode().split()
            verify(0 <= int(count) <= 262144, "Invalid Topo block count")
            packs.append((name, [tuple(map(int, src.readline().split())) for _ in range(int(count))]))
        return int(fetch), packs

    verify(hashlib.sha256(data[:-32]).digest() == data[-32:], "Damaged Topo receipt")
    src = BytesIO(data[4:-32])
    uint, signed = varints(src)
    fetch, count = uint(), uint()
    verify(count in (1, 2), "Invalid Topo pack count")
    budget = 262144
    for _ in range(count):
        length = uint()
        verify(1 <= length <= 121, "Invalid Topo pack name length")
        name = src.read(length).decode("ascii")
        end, rows = 0, []
        n = uint()
        budget -= n
        verify(budget >= 0, "Excessive Topo block count")
        for _ in range(n):
            level, x, y, address, size = uint(), signed(), signed(), uint(), uint()
            at = address - 1 if address else end
            end = at + size
            rows.append((level, x, y, at, size))
        packs.append((name, rows))
    verify(not src.read(1), "Extra Topo receipt data")
    return fetch, packs


def topo_index(pack, shape):
    """Read the V4 directory directly and intersect with an independent NZTM polygon."""
    magic, size = struct.unpack("<8sI", pack.read(12))
    verify(magic == b"TOPOPACK" and 12 < size <= 32 << 20, "Invalid Topo pack")
    head = magic + struct.pack("<I", size) + pack.read(size - 12)
    src = BytesIO(head)
    src.seek(12)

    uint, signed = varints(src)
    verify(uint() == 4, "Unexpected Topo pack version")
    x0, y0, tile = struct.unpack("<ddd", src.read(24))
    src.seek(uint(), 1)  # style
    entries, required = {}, set()
    west, south, east, north = shape.bounds
    for _ in range(uint()):
        level, x, y = key = uint(), signed(), signed()
        entries[key] = uint(), uint()
        step = tile * (1 << level)
        u, v = x0 + x * step, y0 + y * step
        if u < east and v < north and u + step > west and v + step > south:
            if shape.intersects(box(u, v, u + step, v + step)):
                required.add(key)
    verify(src.tell() == size, "Wrong Topo directory length")
    return head, entries, required


def check_topo(snapshot, id_, ring, packs):
    """Keep the original full-archive baseline, including levels the app no longer draws."""
    points = Polygon(ring).segmentize(0.01).exterior.xy
    shape = Polygon(zip(*transform("EPSG:4326", "EPSG:2193", *points)))
    path = f"no_backup/topo-pins/areas/{id_}.have"
    fetch, listed = topo_receipt(snapshot.extractfile(path).read())
    full = kept = checked = 0
    seen = set()
    for name, rows in listed:
        verify(name.endswith(".tpk") and Path(name).name == name and name not in seen, "Invalid pack name")
        seen.add(name)
        tiles = {}
        for level, x, y, at, size in rows:
            verify(0 <= level <= 8 and 0 <= at and 0 < size <= 64 << 20, "Invalid Topo block")
            tiles[level, x, y] = at, size
            kept += size
        verify(len(tiles) == len(rows), "Duplicate Topo block")
        if packs is None:
            full = kept
            continue
        base = f"no_backup/topo-pins/packs/{name}"
        with (packs / name).open("rb") as pack:
            head, entries, required = topo_index(pack, shape)
            verify(snapshot.extractfile(base + "/head").read() == head, f"Bad index for {name}")
            missing = {key for key in required if key[0] <= 4} - tiles.keys()
            verify(not missing, f"Gap in {name} at {missing}")
            for key, (at, size) in tiles.items():
                verify(entries.get(key) == (at, size), f"Wrong range for {name} {key}")
                level, x, y = key
                data = snapshot.extractfile(f"{base}/b/{level}/{x}_{y}").read(size + 1)
                pack.seek(at)
                verify(len(data) == size and data == pack.read(size), f"Damaged block {name} {key}")
                checked += 1
            full += sum(entries[key][1] for key in required | tiles.keys())
    verify(seen and kept > 0 and 0 <= fetch <= kept, "Missing Topo packs or invalid transfer size")
    print(f"Topo: {checked} blocks compared, {kept:,} bytes retained, {int(fetch):,} bytes planned for transfer")
    return full, kept


def check(store, record, receipt, files=None, packs=None):
    def mercator(lon, lat):
        return (lon + 180) / 360, (1 - asinh(tan(radians(lat))) / pi) / 2

    verify(record["id"] == receipt["packId"], "Different area IDs")
    ring = Polygon(mercator(*point) for point in record["ring"])
    verify(ring.is_valid and not ring.is_empty, "Invalid area")
    archives = {obj["sha256"]: obj["bytes"] for obj in receipt["objects"]}
    before, after = dict(archives), dict(archives)
    sets = receipt.get("tileSets", [])
    if receipt.get("areaVersion") == 3:
        sets = [dict(receipt["elevation"], layer="elevation")]
    verify(sets, "No tile windows to check")

    for group in sets:
        name, release = group["layer"], group["release"]
        root = store / "releases" / release / "layers"
        info = json.loads((root / f"{name}.json").read_bytes())
        spec = info["bushline"]
        cz = spec["cellZoom"]
        cells = {(c["x"], c["y"]): c for c in json.loads((root / name / "cells.json").read_bytes())["cells"]}
        overview = spec.get("overview")
        full = {overview["sha256"]: overview["bytes"]} if overview else {}
        n = 1 << cz
        for (x, y), cell in cells.items():
            if ring.intersects(box(x / n, y / n, (x + 1) / n, (y + 1) / n)):
                full[cell["sha256"]] = cell["bytes"]
        before.update(full)
        packed = {h: v for h, v in full.items() if h in archives}
        coords = set()
        for z, x, y, *meta in group["tiles"]:
            verify((z, x, y) not in coords, "Duplicate address")
            coords.add((z, x, y))
            raw = read_tile(store, release, name, z, x, y, raw=True)
            expected = [hashlib.sha256(raw).hexdigest(), len(raw)] if raw else []
            if len(meta) == 5:
                verify(receipt["areaVersion"] == 5 and 0 <= meta[2] < len(group["archives"]), "Invalid parent index")
                digest = group["archives"][meta[2]]
                parent = overview if z < cz else cells.get((x >> (z - cz), y >> (z - cz)))
                verify(parent and digest == parent["sha256"] and parent["bytes"] == meta[3], "Wrong archive")
                verify(127 <= meta[4] <= meta[3] - meta[1], "Out-of-bounds tile")
                with (store / "objects" / (digest + ".pmtiles")).open("rb") as source:
                    source.seek(meta[4])
                    verify(source.read(meta[1]) == raw, f"Wrong offset at {name}/{z}/{x}/{y}")
                meta = meta[:2]
            verify(meta == expected, f"Incorrect hash, length or no-data at {name}/{z}/{x}/{y}")
            if meta:
                packed[meta[0]] = meta[1]
        # Check all intersections independently of the Kotlin polygon selector.
        for z in range(info["minzoom"], info["maxzoom"] + 1):
            n = 1 << z
            w, s, e, t = (floor(v * n) for v in ring.bounds)
            for x in range(w, e + 1):
                for y in range(s, t + 1):
                    parent = overview if z < cz else cells.get((x >> (z - cz), y >> (z - cz)))
                    if not parent or not parent["minzoom"] <= z <= parent["maxzoom"] or parent["sha256"] in archives:
                        continue
                    if ring.intersects(box(x / n, y / n, (x + 1) / n, (y + 1) / n)):
                        verify((z, x, y) in coords, f"Gap at {name}/{z}/{x}/{y}")
        after.update(packed)
        print(f"{name:12s} {len(coords):3} addresses, {sum(full.values()):,} archive bytes, {sum(packed.values()):,} saved bytes")

    original = topo = 0
    if files:
        with tarfile.open(files, "r:*") as snapshot:
            page_sizes = {}
            for entry in snapshot.getmembers():
                if not entry.name.startswith("no_backup/tile-api/areas/objects/tiles-"):
                    continue
                with snapshot.extractfile(entry) as page:
                    prefix = page.read(8)
                    magic, count = struct.unpack(">4sI", prefix)
                    verify(magic == b"BTP1" and 1 <= count <= 256, "Invalid packed tile count")
                    head = prefix + page.read(count * 36)
                    verify(len(head) == count * 36 + 8 and entry.name.endswith(hashlib.sha256(head).hexdigest()),
                           "Invalid packed tile header")
                    for digest, size in struct.iter_unpack(">32sI", head[8:]):
                        verify(1 <= size <= 256 * 1024, "Invalid packed tile size")
                        data = page.read(size)
                        verify(len(data) == size and hashlib.sha256(data).digest() == digest, "Damaged packed tile")
                        verify(digest.hex() not in page_sizes, "Duplicate packed tile")
                        page_sizes[digest.hex()] = size
                    verify(not page.read(1), "Trailing data in packed tiles")
            if page_sizes:
                print(f"Checked {len(page_sizes)} packed tiles")
            for digest, size in after.items():
                if digest in page_sizes:
                    verify(page_sizes[digest] == size, "Wrong packed tile length")
                    continue
                obj = snapshot.extractfile(f"no_backup/tile-api/areas/objects/{digest}")
                data = obj.read(size + 1)
                verify(len(data) == size and hashlib.sha256(data).hexdigest() == digest, f"Bad stored object {digest}")
            if "topo" in record["layers"]:
                original, topo = check_topo(snapshot, record["id"], record["ring"], packs)
    print(f"Verified {len(after)} unique tile objects")
    print(f"Total archive plan {sum(before.values()) + original:,} bytes, stored {sum(after.values()) + topo:,} bytes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("store", type=Path, help="Tile store with releases/ and objects/")
    parser.add_argument("record", type=Path, help="Area record from no_backup/tile-api/area-info/")
    parser.add_argument("receipt", type=Path, help="Active manifest from no_backup/tile-api/areas/manifests/")
    parser.add_argument("--files", type=Path, help="Tar of no_backup/tile-api/areas/objects and no_backup/topo-pins")
    parser.add_argument("--topo-packs", type=Path, help="Directory of original Topo packs to verify against")
    args = parser.parse_args()
    if args.topo_packs and not args.files:
        parser.error("--topo-packs requires --files")
    check(args.store, json.loads(args.record.read_bytes()), json.loads(args.receipt.read_bytes()), args.files, args.topo_packs)
