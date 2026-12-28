# /// script
# dependencies = ["freetype-py==2.5.1"]
# ///
"""Makes the large figures of the time that watchface/src/c/figures.c draws.

    uv run figures.py FONT.ttf SIZE OUT [--gap N]

With --gap the figures stand that many pixels apart, and otherwise as the font has them.

The file: for each of 0 to 9 and the colon, u16 where its picture starts, u8 width, u8 height,
i8 left of it from the pen, i8 its first row from the middle of the figures, u8 advance, u8 the
row from which a hole is its second one, or 0; then the pictures. A picture has MARGIN pixels
round the figure. It is runs, row by row, none longer than a row: the low 5 bits are how many
pixels, and the high 3 what they are. That is worked out here, so that the watch need not.
"""

import argparse
import struct
from pathlib import Path

import freetype

# As in figures.h.
FAR, NEAR, RIM, CLEAR, CLEAR_RIM, EDGE, CORE, DOT = range(8)
MARGIN = 4  # pixels, on both sides of an edge
QUIET = 3   # round the colon
LONGEST = 31


def picture(face, letter):
    """Its pixels, with the margin, and how far left of the pen and over the line it starts."""
    face.load_char(letter, freetype.FT_LOAD_RENDER | freetype.FT_LOAD_NO_HINTING)
    slot, bitmap = face.glyph, face.glyph.bitmap
    rows = [[v >= 128 for v in bitmap.buffer[y * bitmap.pitch : y * bitmap.pitch + bitmap.width]] for y in range(bitmap.rows)]
    # A column or row that is hardly touched is none of the figure's.
    top = next(y for y, row in enumerate(rows) if any(row))
    bottom = next(y for y in range(len(rows), 0, -1) if any(rows[y - 1]))
    left = min(row.index(True) for row in rows[top:bottom] if any(row))
    right = max(len(row) - row[::-1].index(True) for row in rows[top:bottom] if any(row))
    side = [False] * MARGIN
    whole = [[False] * (right - left + 2 * MARGIN)] * MARGIN
    whole += [side + row[left:right] + side for row in rows[top:bottom]]
    whole += whole[:MARGIN]
    return whole, slot.bitmap_left + left - MARGIN, slot.bitmap_top - top + MARGIN, slot.advance.x / 64


def within(rows, y, x, reach, what):
    """Whether a pixel that is `what` lies at most `reach` away."""
    for dy in range(-reach, reach + 1):
        for dx in range(-reach, reach + 1):
            if dx * dx + dy * dy <= reach * reach and 0 <= y + dy < len(rows) and 0 <= x + dx < len(rows[0]) and rows[y + dy][x + dx] == what:
                return True
    return False


def holes(rows):
    """The pixels that a figure closes in, hole by hole from the top."""
    left = {(y, x) for y, row in enumerate(rows) for x, on in enumerate(row) if not on}
    found = []
    while left:
        ends, piece = [min(left)], set()
        while ends:
            at = ends.pop()
            if at not in left:
                continue
            left.remove(at)
            piece.add(at)
            y, x = at
            ends += [(y - 1, x), (y + 1, x), (y, x - 1), (y, x + 1)]
        found.append(piece)
    return found[1:]  # the first is what is round the figure


def zones(rows, colon):
    inner = holes(rows)
    split = min(y for y, _ in inner[1]) if len(inner) > 1 else 0
    if split and max(y for y, _ in inner[0]) >= split:
        raise SystemExit("Two holes side by side")
    closed = set().union(*inner)
    out = []
    for y, row in enumerate(rows):
        line = []
        for x, on in enumerate(row):
            if on:
                line.append(DOT if colon else EDGE if within(rows, y, x, MARGIN, False) else CORE)
                continue
            rim = within(rows, y, x, 1, True)
            if (y, x) in closed or (colon and within(rows, y, x, QUIET, True)):
                line.append(CLEAR_RIM if rim else CLEAR)
            else:
                line.append(RIM if rim else NEAR if within(rows, y, x, MARGIN, True) else FAR)
        out.append(line)
    return out, split


def runs(rows):
    for row in rows:
        at = 0
        while at < len(row):
            end = at
            while end < len(row) and row[end] == row[at] and end - at < LONGEST:
                end += 1
            yield row[at] << 5 | end - at
            at = end


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("font", type=Path)
    parser.add_argument("size", type=int)
    parser.add_argument("out", type=Path)
    parser.add_argument("--gap", type=int)
    args = parser.parse_args()

    face = freetype.Face(str(args.font))
    face.set_pixel_sizes(0, args.size)
    made = [picture(face, letter) for letter in "0123456789:"]
    # Round figures reach over the line and under it alike.
    middle = (len(made[0][0]) - 2 * MARGIN) // 2 - (made[0][2] - MARGIN)
    table, pictures = b"", b""
    for i, (rows, left, over, advance) in enumerate(made):
        if args.gap is not None:
            left, advance = -MARGIN, len(rows[0]) - 2 * MARGIN + args.gap
        first = -over - middle
        if i == 10:
            first = -(len(rows) // 2)
        cut, split = zones(rows, i == 10)
        table += struct.pack("<HBBbbBB", 11 * 8 + len(pictures), len(rows[0]), len(rows), left, first, round(advance), split)
        pictures += bytes(runs(cut))
    args.out.write_bytes(table + pictures)
    sizes = [struct.unpack_from("<H", table, i * 8)[0] for i in range(11)] + [len(table) + len(pictures)]
    print(f"{args.out.name}: {len(table) + len(pictures)} bytes, the largest figure {max(b - a for a, b in zip(sizes, sizes[1:]))}")


main()
