"""Build Android and browser test fixtures from original published national Terrain-RGB cells.

Run inside tooling/maps' environment. Only opt-in tests consume these files.
The expected pixels come from Pillow. The independent sampler uses the published
Web Mercator grid, opacity mask and per-cell source records.
"""
import argparse
import hashlib
import io
import json
import math
from pathlib import Path
import shutil

import numpy as np
from PIL import Image

from release_tile import read_tile


def fixture(store, output):
    release = json.loads((store / "current.json").read_bytes())["release"]
    layers = store / "releases" / release / "layers"
    dst = output / "national-dem"
    dst.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(layers / "elevation.json", dst / "layer.json")
    shutil.copyfile(layers / "elevation/cells.json", dst / "cells.json")
    layer = json.loads((dst / "layer.json").read_bytes())
    spec = layer["bushline"]
    z, size = layer["maxzoom"], spec["tileSize"]
    world = (1 << z) * size
    span = 1 << (z - spec["cellZoom"])
    assert (z, size, span) == (13, 512, 8)
    assert (spec["dem"]["baseShift"], spec["dem"]["interval"]) == (-10000, 0.1)
    trusted = {s["id"] for s in spec["sources"] if s.get("verticalDatum") == "NZVD2016"}
    cells = json.loads((dst / "cells.json").read_bytes())["cells"]
    datum = {(c["x"], c["y"]): bool(c["sourceIds"]) and set(c["sourceIds"]) <= trusted for c in cells}
    tiles, encoded = {}, {}
    rows, checks, views = [], [], []

    def read(x, y):
        if (x, y) not in tiles:
            b = read_tile(store, release, "elevation", z, x, y)
            encoded[x, y] = b
            if not b:
                tiles[x, y] = None
            else:
                rgba = np.asarray(Image.open(io.BytesIO(b)).convert("RGBA"))
                rgb = (rgba[:, :, 0].astype(np.int32) * 256 + rgba[:, :, 1]) * 256 + rgba[:, :, 2]
                rgb[rgba[:, :, 3] != 255] = -1
                tiles[x, y] = rgb
        return tiles[x, y]

    used = set()

    def sample(case, u, v):
        # u, v are centre-based pixel coordinates, fractional for bilinear probes.
        lon = 360 * (u + 0.5) / world - 180
        lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (v + 0.5) / world))))
        total, verified = 0., True
        for col in [math.floor(u), math.ceil(u)]:
            for row in [math.floor(v), math.ceil(v)]:
                tile = col // size, row // size
                image = read(*tile)
                if image is None:
                    raise ValueError(f"unexpected missing tile at {tile}")
                used.add(tile)
                pixel = image[row % size, col % size]
                height = float(np.float32(pixel * 0.1 - 10000)) if pixel >= 0 else math.nan
                total += (1 - abs(u - col)) * (1 - abs(v - row)) * height
                verified &= datum[tile[0] // span, tile[1] // span]
        what = "NO_DATA" if math.isnan(total) else "NZVD2016" if verified else "UNVERIFIED"
        checks.append((case, lat, lon, what, total if math.isfinite(total) else "-"))

    def tile_at(lon, lat):
        return (int((lon + 180) / 360 * (1 << z)),
                int((1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * (1 << z)))

    def transect(case, x, y, row):
        for i in range(9, size - 10):
            sample(case, x * size + i + 0.25, y * size + row + 0.375)

    # Walk across shorelines in separate parts of the country. The test
    # includes dry land, water and footprints with a single missing corner.
    for name, lon, lat in [("AbelTasman", 173.056, -40.952), ("Wellington", 174.79, -41.28), ("Rakiura", 168.13, -46.9)]:
        a, b = tile_at(lon, lat)
        for dx, dy in [(0, 0), (0, 1), (-1, 0), (1, 0), (0, -1)]:
            x, y = a + dx, b + dy
            data = read(x, y)
            if data is None:
                continue
            solid = data >= 0
            both = (solid[:-1, :] & solid[1:, :]).sum(axis=1)
            row = int(np.argmin(abs(both - size // 2)))
            if 60 < both[row] < size - 60:
                transect(name, x, y, row)
                views.append((name, x + .5, y + .5, 1))
                break
        else:
            raise ValueError(f"no shore at {name}")

    for name, lon, lat in [("Aoraki", 170.14, -43.59), ("Doubtful", 167.04, -45.47)]:
        x, y = tile_at(lon, lat)
        transect(name, x, y, 256)
        if name == 'Aoraki':
            views.append((name, x + .5, y + .5, 1))

    # A mixed-datum cell boundary in each axis. Pick a strip with land on both sides.
    for name, cx, cy, vertical in [("mixed", 1011, 633, True), ("across", 995, 651, False)]:
        assert datum[cx - int(vertical), cy - int(not vertical)] != datum[cx, cy]
        for offset in [4, 3, 5, 2, 6, 1, 7, 0]:
            x, y = cx * span + (0 if vertical else offset), cy * span + (offset if vertical else 0)
            before = read(x - int(vertical), y - int(not vertical))
            after = read(x, y)
            if before is None or after is None:
                continue
            a, b = (before, after) if vertical else (before.T, after.T)
            good = np.all(a[:, -16:] >= 0, axis=1) & np.all(b[:, :16] >= 0, axis=1)
            valid = np.flatnonzero(good[:-1] & good[1:])
            if not len(valid):
                continue
            views.append((name, x + (0 if vertical else .5), y + (.5 if vertical else 0), 2))
            at = valid[len(valid) // 2] + .375
            for delta in [k + .375 for k in range(-15, 15)] + [-.75, -.5, -.25]:
                u, v = (delta, at) if vertical else (at, delta)
                sample(name, x * size + u, y * size + v)
            break
        else:
            raise ValueError(f"no land at {name}")

    for x, y in sorted(used):
        (dst / f"{z}-{x}-{y}.webp").write_bytes(encoded[x, y])
        data = tiles[x, y]
        heights = (data * .1 - 10000).astype("<f4")
        heights[data < 0] = np.nan
        digest = hashlib.sha256(heights.tobytes()).hexdigest()
        # MapLibre's hillshade sees 0 m at missing posts. Profiles keep the mask.
        rgba = np.where(data < 0, 100000, data).astype("<u4") | 0xff000000
        filled = hashlib.sha256(rgba.tobytes()).hexdigest()
        rows.append((z, x, y, digest, filled))
    for filename, table in [("tiles.tsv", rows), ("checks.tsv", checks), ("views.tsv", views)]:
        (dst / filename).write_text("".join("\t".join(map(str, row)) + "\n" for row in table))
    (dst / "release").write_text(release)
    print(release, len(used), "tiles,", len(checks), "samples,", sum(len(encoded[k]) for k in used), "WebP bytes")
    for case in sorted({c[0] for c in checks}):
        counts = [sum(c[0] == case and c[3] == v for c in checks) for v in ("NZVD2016", "UNVERIFIED", "NO_DATA")]
        print(case, "verified, unverified, no data", *counts)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("store", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    fixture(args.store, args.output)
