# /// script
# requires-python = ">=3.12,<3.13"
# dependencies = ["pmtiles==3.7.0", "mapbox-vector-tile==2.2.0", "shapely==2.1.2"]
# ///
"""Build the small NZ overview for both apps. Run with uv run country_overview.py <tile store>."""
from hashlib import sha256
import gzip
import json
from pathlib import Path
from math import asinh, pi, radians, tan

import mapbox_vector_tile as mvt
from shapely.geometry import shape
import sys

from release_tile import read_tile

RELEASE = "2026.11-nz17"
ARCHIVE = "fd8930ce62776210b336e95ae210e6194d57112e00b304619f7b4f4bfe7ae251"
ASSETS = Path(__file__).resolve().parents[2] / "androidApp/src/main/assets/overview"


def fields(style):
    """The checked-in style is the sole consumer of these draw-only tiles."""
    def keys(v):
        if isinstance(v, list) and v:
            if v[0] in ("get", "has"):
                yield v[1]
            for e in v:
                yield from keys(e)
        if isinstance(v, dict):
            for e in v.values():
                yield from keys(e)

    used = {}
    for layer in style["layers"]:
        if layer.get("source") == "vector":
            used.setdefault(layer["source-layer"], set()).update(keys(layer))
    return used


def pieces(geometry):
    t = geometry["type"]
    if t.startswith("Multi"):
        for coords in geometry["coordinates"]:
            yield {"type": t[5:], "coordinates": coords}
    else:
        yield geometry


def keep(geometry, frame):
    """Cull whole pieces outside NZ, preserving integer grid coordinates and the tile gutter."""
    x1, y1, x2, y2 = shape(geometry).bounds
    if x1 > frame[2] or x2 < frame[0] or y1 > frame[3] or y2 < frame[1]:
        return None
    if geometry["type"] == "Polygon":
        shell, *holes = geometry["coordinates"]
        holes = [ring for ring in holes if keep({"type": "LineString", "coordinates": ring}, frame)]
        return {"type": "Polygon", "coordinates": [shell, *holes]}
    return geometry


OPTIONS = {"y_coord_down": True, "check_winding_order": False}


def overview(data, z, x, y, used):
    # The source extends across Australia in the widest view. Leave more than a degree of
    # bleed beyond the mainland bounds so features on the coast remain exactly as published.
    n = 1 << z
    layers = []
    for name, layer in mvt.decode(data, default_options={"y_coord_down": True}).items():
        if name not in used:
            continue
        assert layer["extent"] == 4096
        def at(lon, lat):
            return ((n * (lon + 180) / 360 - x) * 4096,
                    (n * (1 - asinh(tan(radians(lat))) / pi) / 2 - y) * 4096)
        frame = (*at(165, -33), *at(180, -48.5))
        features = []
        for f in layer["features"]:
            geo = f["geometry"]
            parts = [g for p in pieces(geo) if (g := keep(p, frame)) is not None]
            if not parts:
                continue
            if len(parts) == 1:
                geo = parts[0]
            else:
                geo = {"type": geo["type"], "coordinates": [g["coordinates"] for g in parts]}
            props = {k: v for k, v in f["properties"].items() if k in used[name]}
            features.append({"id": f["id"], "properties": props, "geometry": geo})
        if features:
            layers.append({"name": name, "features": features})
    output = mvt.encode(layers, default_options=OPTIONS)
    # Catch changed winding, lost rings, coordinates or style inputs in the encoder.
    back = mvt.decode(output, default_options={"y_coord_down": True})
    for layer in layers:
        rows = back[layer["name"]]["features"]
        for before, after in zip(layer["features"], rows, strict=True):
            for k in ("id", "properties", "geometry"):
                if before[k] != after[k]:
                    raise ValueError(f"Changed {layer['name']} {before['id']} {k} in {z}/{x}/{y}")
    return output


def build(store: Path):
    layer = json.loads((store / "releases" / RELEASE / "layers/osm.json").read_bytes())
    if layer["bushline"]["overview"]["sha256"] != ARCHIVE:
        raise ValueError("Review the new overview, source credits and CountryOverview before updating")
    if sha256((store / "objects" / (ARCHIVE + ".pmtiles")).read_bytes()).hexdigest() != ARCHIVE:
        raise ValueError("Overview archive checksum mismatch")
    used = fields(json.loads((ASSETS.parent / "style/alidade.json").read_bytes()))
    sizes = []
    for z, xs, ys in [(3, [7], [4, 5]), (4, [15], [9, 10]), (5, [30, 31], [19, 20])]:
        for x in xs:
            for y in ys:
                data = read_tile(store, RELEASE, "osm", z, x, y)
                if not data:
                    raise ValueError(f"Missing map tile {z}/{x}/{y}")
                data = overview(data, z, x, y, used)
                path = ASSETS / str(z) / str(x) / f"{y}.pbf"
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)
                sizes.append(len(gzip.compress(data, 9, mtime=0)))
                print(f"{z}/{x}/{y} {len(data)} B, {sizes[-1]} B compressed, {sha256(data).hexdigest()}")
    print(f"{len(sizes)} tiles, {sum(sizes)} B compressed")


if __name__ == "__main__":
    build(Path(sys.argv[1]))
