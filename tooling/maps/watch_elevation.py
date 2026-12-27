"""Heights at any number of NZTM positions, from the elevation release's z13 tiles."""
import io
import json
from multiprocessing import Pool
from pathlib import Path

import numpy as np
from PIL import Image
from rasterio.warp import transform

from release_tile import read_tile

ZOOM, SIZE = 13, 512


def _read(task) -> np.ndarray:
    """Metres at some pixels of a tile, NaN where it is not opaque or there is none."""
    store, release, x, y, px, py = task
    data = read_tile(store, release, "elevation", ZOOM, x, y)
    if not data:
        return np.full(len(px), np.nan)
    red, green, blue, alpha = np.asarray(Image.open(io.BytesIO(data)).convert("RGBA"))[py, px].astype(np.int32).T
    return np.where(alpha == 255, (red << 16 | green << 8 | blue) * 0.1 - 10000.0, np.nan)


def heights(store: Path, east, north, workers: int = 8) -> np.ndarray:
    """Bilinear, NaN where a height is missing. Every tile is decoded once, however the positions are ordered."""
    release = json.loads((store / "current.json").read_bytes())["release"]
    lon, lat = map(np.asarray, transform("EPSG:2193", "EPSG:4326", list(east), list(north)))
    world = SIZE << ZOOM
    u = (lon + 180) / 360 * world - 0.5
    v = (1 - np.arcsinh(np.tan(np.radians(lat))) / np.pi) / 2 * world - 0.5
    x0, y0 = np.floor(u).astype(np.int64), np.floor(v).astype(np.int64)
    corners = [(dx, dy) for dx in (0, 1) for dy in (0, 1)]
    x = np.concatenate([x0 + dx for dx, _ in corners])
    y = np.concatenate([y0 + dy for _, dy in corners])
    weight = np.concatenate([(u - x0 if dx else 1 - u + x0) * (v - y0 if dy else 1 - v + y0) for dx, dy in corners])
    tile = x // SIZE << ZOOM | y // SIZE
    order = np.argsort(tile, kind="stable")
    groups = np.split(order, np.flatnonzero(np.diff(tile[order])) + 1) if len(order) else []
    tasks = [(store, release, int(x[g[0]] // SIZE), int(y[g[0]] // SIZE), x[g] % SIZE, y[g] % SIZE) for g in groups]
    total = np.zeros(len(u))
    with Pool(workers) as pool:
        for group, values in zip(groups, pool.imap(_read, tasks, chunksize=16)):
            np.add.at(total, group % len(u), np.where(weight[group] > 0, values * weight[group], 0))
    return total
