#!/usr/bin/env python3
"""Compare two folders of .rgba dumps (TOPO_DUMP) picture by picture.

For each name in both: the greatest difference of a channel, the share of pixels with a channel
differing by more than 2, 8 and 32, and the mean absolute difference of a channel. With --pictures,
the worst are also written as PNGs of both and of their difference, side by side.
"""

import argparse
from collections import Counter
from concurrent.futures import ProcessPoolExecutor
from functools import partial
import math
from pathlib import Path
import struct
import sys
import zlib

LIMITS = (2, 8, 32)
CELL_WIDTH = 1088


def width_of(data):
    """Tiles are square and cells are not."""
    pixels = len(data) // 4
    side = math.isqrt(pixels)
    return side if side * side == pixels else CELL_WIDTH


def compare(old, new, name):
    a, b = (old / name).read_bytes(), (new / name).read_bytes()
    if len(a) != len(b):
        raise ValueError(f"{name}: {len(a)} bytes against {len(b)}")
    # The greatest channel difference of each pixel, counted.
    worst = Counter()
    total = 0
    stride = width_of(a) * 4
    for at in range(0, len(a), stride):
        row, other = a[at:at + stride], b[at:at + stride]
        if row == other:
            continue
        diff = [abs(x - y) for x, y in zip(row, other)]
        total += sum(diff)
        worst.update(map(max, diff[::4], diff[1::4], diff[2::4], diff[3::4]))
    pixels = len(a) // 4
    shares = [sum(n for d, n in worst.items() if d > limit) / pixels for limit in LIMITS]
    return name, max(worst, default=0), *shares, total / len(a)


def on_white(data):
    """Rows of RGB from premultiplied RGBA."""
    out = bytearray(len(data) // 4 * 3)
    gaps = [255 - a for a in data[3::4]]
    for c in range(3):
        out[c::3] = bytes(min(255, v + g) for v, g in zip(data[c::4], gaps))
    return out


def png(path, width, rgb):
    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    stride = width * 3
    rows = b"".join(b"\0" + rgb[at:at + stride] for at in range(0, len(rgb), stride))
    head = struct.pack(">IIBBBBB", width, len(rgb) // stride, 8, 2, 0, 0, 0)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", head) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def triptych(old, new, folder, name):
    """Old, new and their difference, four times as strong, on white."""
    a, b = (old / name).read_bytes(), (new / name).read_bytes()
    width = width_of(a)
    diff = bytes(255 - min(255, 4 * abs(x - y)) for x, y in zip(on_white(a), on_white(b)))
    parts = [on_white(a), on_white(b), diff]
    stride = width * 3
    joined = b"".join(bytes(p[at:at + stride]) for at in range(0, len(diff), stride) for p in parts)
    png(folder / Path(name).with_suffix(".png").name, width * 3, joined)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--pictures", type=Path, metavar="DIR", help="write the worst as PNGs here")
    parser.add_argument("--worst", type=int, default=6, help="how many pictures to write (default 6)")
    args = parser.parse_args()
    names = [{p.name for p in d.glob("*.rgba")} for d in (args.old, args.new)]
    both = sorted(names[0] & names[1])
    if not both:
        parser.error("no picture is in both folders")
    with ProcessPoolExecutor(6) as pool:
        rows = list(pool.map(partial(compare, args.old, args.new), both))
        print("name,max," + ",".join(f"over_{limit}_pct" for limit in LIMITS) + ",mean")
        for name, most, *shares, mean in rows:
            print(f"{Path(name).stem},{most}," + ",".join(f"{100 * s:.3f}" for s in shares) + f",{mean:.4f}")
        if args.pictures:
            args.pictures.mkdir(parents=True, exist_ok=True)
            ranked = sorted(rows, key=lambda r: r[4], reverse=True)[:args.worst]
            list(pool.map(partial(triptych, args.old, args.new, args.pictures), [r[0] for r in ranked]))
    for name in sorted(names[0] ^ names[1]):
        print(f"only in one folder: {name}", file=sys.stderr)


if __name__ == "__main__":
    main()
