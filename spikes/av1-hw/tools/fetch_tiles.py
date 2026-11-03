"""Fetch a small, fixed sample of real Bushline raster tiles for the AV1 decode benchmark.

Tiles go to an ignored directory outside the repository. The sample is about 260 tiles in viewport-sized
blocks, so it resembles what a map session requests. Uses the local dev server unless BUSHLINE_TILE_BASE is set.
"""
import json, math, os, sys, urllib.request, hashlib

BASE = os.environ.get("BUSHLINE_TILE_BASE", "http://127.0.0.1:8088")
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.expanduser("~/.cache/bushline-av1/tiles")

# (layer, zoom, lon, lat, block size, label)
BLOCKS = [
    ("aerial", 18, 172.9989, -40.8567, 6, "anchorage"),
    ("aerial", 17, 172.9989, -40.8567, 5, "anchorage"),
    ("aerial", 17, 174.7762, -41.2865, 4, "wellington"),
    ("aerial", 16, 172.9989, -40.8567, 5, "anchorage"),
    ("aerial", 15, 172.9989, -40.8567, 4, "anchorage"),
    ("aerial", 14, 172.9989, -40.8567, 4, "anchorage"),
    ("aerial", 13, 172.9989, -40.8567, 3, "anchorage"),
    ("topo50", 13, 172.9989, -40.8567, 6, "anchorage"),
    ("topo50", 13, 170.1418, -43.5950, 4, "aoraki"),
    ("topo50", 12, 172.9989, -40.8567, 4, "anchorage"),
    ("topo50", 11, 172.9989, -40.8567, 3, "anchorage"),
    ("satellite", 12, 172.9989, -40.8567, 4, "anchorage"),
    ("satellite", 10, 173.0500, -40.9000, 4, "tasman-coast"),
    ("satellite", 8, 172.5000, -41.0000, 3, "nelson-region"),
]


def tile(lon, lat, z):
    n = 2 ** z
    x = int((lon + 180) / 360 * n)
    y = int((1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * n)
    return x, y


def main():
    release = json.load(urllib.request.urlopen(f"{BASE}/v1/release"))["release"]
    os.makedirs(OUT, exist_ok=True)
    manifest = {"release": release, "tiles": []}
    for layer, z, lon, lat, size, label in BLOCKS:
        cx, cy = tile(lon, lat, z)
        for dy in range(size):
            for dx in range(size):
                x, y = cx - size // 2 + dx, cy - size // 2 + dy
                name = f"{layer}-{z}-{x}-{y}.avif"
                path = os.path.join(OUT, name)
                if not os.path.exists(path):
                    with urllib.request.urlopen(f"{BASE}/v1/r/{release}/t/{layer}/{z}/{x}/{y}") as r:
                        if r.status == 204:
                            continue
                        body = r.read()
                    with open(path, "wb") as f:
                        f.write(body)
                body = open(path, "rb").read()
                manifest["tiles"].append({"file": name, "layer": layer, "z": z, "x": x, "y": y, "label": label,
                                          "bytes": len(body), "sha256": hashlib.sha256(body).hexdigest()})
    with open(os.path.join(OUT, "manifest.json"), "w") as f:
        json.dump(manifest, f, indent=1)
    print(len(manifest["tiles"]), "tiles,", sum(t["bytes"] for t in manifest["tiles"]), "bytes, release", release)


if __name__ == "__main__":
    main()
