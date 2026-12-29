"""Build the watch's national grid of heights from the current release's elevation tiles (pebble/docs/formats.md).

    watch_heights.py <out dir>             the country, checked against the finest tiles; prints its watch.json entry
    watch_heights.py <out dir> --golden    the small pack and sample heights the tests read
"""
from functools import lru_cache
from hashlib import sha256
import io
from itertools import islice
import json
from multiprocessing import Pool
from pathlib import Path
import sys

import numpy as np
from PIL import Image
from rasterio.warp import transform, transform_bounds

from gridpack import GridPack, write
from release_tile import read_tile

STORE = Path.home() / ".local/share/bushline/tiles"
PROCESSES = 8
NORTH = 8_192_000
SPACING, SIDE, EDGE = 62.5, 8000, 128
STEP = 2
SOURCE_ZOOM, FINEST_ZOOM, TILE = 11, 13, 512
ESCAPE, RAW_BITS = 24, 16
CHUNK = 4
# Either side of a page corner at Westport: sea, beach, river flats and the Denniston plateau.
GOLDEN = [(x, y) for y in (351, 352) for x in (184, 185, 186)]


def release():
    current = json.loads((STORE / "current.json").read_bytes())
    layers = STORE / "releases" / current["release"] / "layers"
    info = json.loads((layers / "elevation.json").read_bytes())
    cells = json.loads((layers / "elevation/cells.json").read_bytes())["cells"]
    return current, info, {(cell["x"], cell["y"]) for cell in cells}


@lru_cache(maxsize=32)
def tile(name, zoom, x, y):
    """Metres above sea level, or None where the release has no tile."""
    data = read_tile(STORE, name, "elevation", zoom, x, y)
    if not data:
        return None
    red, green, blue, alpha = np.moveaxis(np.asarray(Image.open(io.BytesIO(data)).convert("RGBA"), np.int32), 2, 0)
    metres = ((red << 16 | green << 8 | blue) / 10 - 10_000).astype(np.float32)
    # Every hole in the national coverage is sea.
    return np.where(alpha == 255, metres, 0).astype(np.float32)


def sample(name, zoom, easting, northing):
    """Bilinear heights at NZTM positions, NaN where the release has no tile."""
    longitude, latitude = map(np.asarray, transform("EPSG:2193", "EPSG:4326", easting.ravel(), northing.ravel()))
    world = TILE << zoom
    u = (longitude + 180) / 360 * world - 0.5
    v = (1 - np.arcsinh(np.tan(np.radians(latitude))) / np.pi) / 2 * world - 0.5
    left, top = np.floor(u).astype(np.int64), np.floor(v).astype(np.int64)
    x0, y0 = left.min() // TILE, top.min() // TILE
    rows = [[tile(name, zoom, int(x), int(y)) for x in range(x0, (left.max() + 1) // TILE + 1)]
            for y in range(y0, (top.max() + 1) // TILE + 1)]
    gap = np.full((TILE, TILE), np.nan, np.float32)
    ground = np.block([[gap if part is None else part for part in row] for row in rows])
    right, down = u - left, v - top
    left, top = left - x0 * TILE, top - y0 * TILE
    upper = ground[top, left] * (1 - right) + ground[top, left + 1] * right
    lower = ground[top + 1, left] * (1 - right) + ground[top + 1, left + 1] * right
    return (upper * (1 - down) + lower * down).reshape(easting.shape)


def posts(name, x, y, blocks):
    """Coded posts for `blocks` by `blocks` blocks from block (x, y)."""
    steps = np.arange(blocks * EDGE + 1) * SPACING
    easting, northing = np.meshgrid(x * SIDE + steps, NORTH - y * SIDE - steps)
    # The source is about twice as fine, and itself a mean of finer tiles, so a narrow mean is enough: one as wide
    # as the spacing adds 8% to the error.
    near = SPACING / 8
    around = np.stack([sample(name, SOURCE_ZOOM, easting + dx, northing + dy)
                       for dx in (-near, near) for dy in (-near, near)])
    known = np.isfinite(around)
    metres = np.where(known, around, 0).sum(0) / np.maximum(known.sum(0), 1)
    return np.where(known.any(0), np.maximum(np.rint(metres / STEP), 0) + 1, 0).astype(np.int32)


def encode(block):
    """One block's bytes; none if it has no land."""
    if block.max() <= 1:
        return b""
    a, b, c = np.zeros((3, *block.shape), np.int32)
    a[:, 1:], b[1:], c[1:, 1:] = block[:, :-1], block[:-1], block[:-1, :-1]
    low, high = np.minimum(a, b), np.maximum(a, b)
    guess = np.where(c >= high, low, np.where(c <= low, high, a + b - c))
    guess[0], guess[:, 0] = a[0], b[:, 0]
    rest = block - guess
    rest = np.where(rest < 0, -2 * rest - 1, 2 * rest)

    ks = np.arange(16)[:, None, None]
    ones = rest >> ks
    costs = np.where(ones < ESCAPE, ones + 1 + ks, ESCAPE + RAW_BITS)
    k = costs.sum(2).argmin(0)
    rows, columns = np.indices(block.shape)
    ones, widths = np.minimum(ones[k[:, None], rows, columns], ESCAPE), costs[k[:, None], rows, columns]
    low_bits = np.where(ones < ESCAPE, k[:, None], RAW_BITS)

    ends = (np.cumsum(widths) + 4 * (rows.ravel() + 1)).reshape(block.shape)
    bits = np.zeros(ends[-1, -1] + 1, np.int32)
    starts = ends - widths
    # Each unary run is a +1 and a -1 before a running sum.
    np.add.at(bits, starts, 1)
    np.add.at(bits, starts + ones, -1)
    bits = np.cumsum(bits)
    for shift in range(RAW_BITS):
        held = shift < low_bits
        bits[ends[held] - 1 - shift] = rest[held] >> shift & 1
    for shift in range(4):
        bits[starts[:, 0] - 1 - shift] = k >> shift & 1
    return np.packbits(bits[:-1].astype(np.uint8)).tobytes()


def decode(data):
    bits = np.unpackbits(np.frombuffer(data, np.uint8)).tolist()
    at = 0

    def number(width):
        nonlocal at
        at += width
        return int("".join(map(str, bits[at - width:at])) or "0", 2)

    block = np.zeros((EDGE + 1, EDGE + 1), np.int32).tolist()
    for j, row in enumerate(block):
        k = number(4)
        for i in range(EDGE + 1):
            ones = 0
            while ones < ESCAPE and bits[at]:
                ones, at = ones + 1, at + 1
            if ones == ESCAPE:
                rest = number(RAW_BITS)
            else:
                at += 1
                rest = ones << k | number(k)
            a, b = row[i - 1] if i else 0, block[j - 1][i] if j else 0
            if not (i and j):
                guess = a + b
            else:
                c = block[j - 1][i - 1]
                guess = min(a, b) if c >= max(a, b) else max(a, b) if c <= min(a, b) else a + b - c
            row[i] = guess + (-(rest + 1 >> 1) if rest & 1 else rest >> 1)
    return np.array(block)


def height(path, easting, northing):
    """Metres by bilinear interpolation in a pack, or None."""
    x, y = int(easting // SIDE), int((NORTH - northing) // SIDE)
    block = decoded(path, x, y)
    if block is None:
        return None
    u, v = (easting - x * SIDE) / SPACING, (NORTH - y * SIDE - northing) / SPACING
    i, j = int(u), int(v)
    corners = block[j:j + 2, i:i + 2]
    if not corners.all():
        return None
    u, v = u - i, v - j
    return float((1 - v, v) @ ((corners - 1) * STEP) @ (1 - u, u))


opened = lru_cache(maxsize=1)(GridPack)


@lru_cache(maxsize=64)
def decoded(path, x, y):
    data = opened(path).block(SPACING, x, y)
    return decode(data) if data else None


def chunk(job):
    name, x, y = job
    grid = posts(name, x, y, CHUNK)
    cut = {(x + i, y + j): encode(grid[j * EDGE:(j + 1) * EDGE + 1, i * EDGE:(i + 1) * EDGE + 1])
           for j in range(CHUNK) for i in range(CHUNK)}
    return {place: data for place, data in cut.items() if data}


def chunks(cells, zoom):
    """Every chunk that touches a cell of the release."""
    found = set()
    for x, y in cells:
        west, east = (edge / 2**zoom * 360 - 180 for edge in (x, x + 1))
        north, south = (np.degrees(np.arctan(np.sinh(np.pi * (1 - 2 * edge / 2**zoom)))) for edge in (y, y + 1))
        left, bottom, right, top = transform_bounds("EPSG:4326", "EPSG:2193", west, south, east, north)
        size = CHUNK * SIDE
        found |= {(i * CHUNK, j * CHUNK) for i in range(int(left // size), int(right // size) + 1)
                  for j in range(int((NORTH - top) // size), int((NORTH - bottom) // size) + 1)}
    return sorted(found)


def both(job):
    path, name, easting, northing = job
    finest = float(sample(name, FINEST_ZOOM, np.array([easting]), np.array([northing]))[0])
    return (easting, northing, height(path, easting, northing), finest) if finest > 0 else None


def compare(pool, path, name, places, count):
    """`count` random positions on land in `places`: (E, N, the pack's height, the finest tile's)."""
    random, tries = np.random.default_rng(1), count * 3 // 2
    jobs = [(path, name, int(x * SIDE + e), int(NORTH - y * SIDE - n)) for (x, y), (e, n) in
            zip(random.choice(places, tries), random.integers(0, SIDE, (tries, 2)))]
    return list(islice(filter(None, pool.imap(both, jobs, chunksize=16)), count))


def main():
    out, golden = Path(sys.argv[1]), sys.argv[2:] == ["--golden"]
    out.mkdir(parents=True, exist_ok=True)
    current, info, cells = release()
    name = current["release"]
    with Pool(PROCESSES) as pool:
        jobs = [(name, x, y) for x, y in chunks(cells, info["bushline"]["cellZoom"])]
        if golden:
            jobs = [job for job in jobs if {(x // CHUNK * CHUNK, y // CHUNK * CHUNK) for x, y in GOLDEN} >= {job[1:]}]
        blocks = {}
        for part in pool.imap_unordered(chunk, jobs):
            blocks |= {place: data for place, data in part.items() if not golden or place in GOLDEN}
        built = out / "heights.tpk"
        head = write(built, "heights", current["published"][:10], [info["attribution"]], {SPACING: blocks})
        rows = compare(pool, built, name, sorted(blocks), 100 if golden else 2000)
    error = np.abs([row[2] - row[3] for row in rows])
    print(f"{len(blocks)} blocks; {len(rows)} positions on land: median error {np.median(error):.1f} m, "
          f"95th percentile {np.percentile(error, 95):.1f} m", file=sys.stderr)
    if np.median(error) > 4:
        raise SystemExit("The heights do not match the tiles they came from.")
    if golden:
        lines = ",\n ".join(json.dumps([e, n, round(got, 3), round(true, 1)]) for e, n, got, true in rows)
        (out / "heights.json").write_text(f"[{lines}]\n")
        return
    digest = sha256(built.read_bytes()).hexdigest()
    final = f"nz-watch-heights-{current['published'][:10].replace('-', '')}-{digest[:12]}.tpk"
    built.rename(out / final)
    print(json.dumps({"url": f"/topo/{final}", "bytes": (out / final).stat().st_size, "sha256": digest, "headBytes": head}))


if __name__ == "__main__":
    main()
