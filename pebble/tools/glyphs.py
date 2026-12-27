# /// script
# dependencies = ["freetype-py==2.5.1"]
# ///
"""Makes the bitmap fonts that common/c/glyphs.c draws.

    uv run glyphs.py FONT.ttf SIZE OUT --letters "0123456789:" [--symbols symbols.txt]

The file: u8 count, u8 height of a capital, u8 most rows above the line, u8 most
below; then for each glyph, by code point, u16 code, u16 where its bits start,
u8 width, u8 height, i8 left, i8 rows above the line, u8 advance, u8 0; then the
bits, the left pixel lowest, each row in whole bytes.
"""

import argparse
import struct
from pathlib import Path

import freetype

LETTERS = "".join(map(chr, range(32, 127))) + "°·½¼¾’āēīōūĀĒĪŌŪéèüöäëïñçÉôâ"


def from_font(path, size, letters):
    face = freetype.Face(str(path))
    face.set_pixel_sizes(0, size)
    for letter in sorted(set(letters)):
        if not face.get_char_index(letter):
            raise SystemExit(f"{path} has no {letter!r}")
        face.load_char(letter, freetype.FT_LOAD_RENDER | freetype.FT_LOAD_TARGET_MONO | freetype.FT_LOAD_FORCE_AUTOHINT)
        slot, bitmap = face.glyph, face.glyph.bitmap
        rows = []
        for y in range(bitmap.rows):
            line = bitmap.buffer[y * bitmap.pitch : (y + 1) * bitmap.pitch]
            rows.append([line[x >> 3] >> (7 - (x & 7)) & 1 for x in range(bitmap.width)])
        yield ord(letter), rows, slot.bitmap_left, slot.bitmap_top, slot.advance.x >> 6


def from_symbols(path):
    code, rows = None, []
    for line in [*path.read_text().splitlines(), ""]:
        if line and set(line) <= {".", "#"} and code is not None:
            rows.append([int(c == "#") for c in line])
        elif not line and rows:
            width, height = len(rows[0]), len(rows)
            yield code, rows, -(width // 2), height // 2 + 1, 0
            code, rows = None, []
        elif line and not line.startswith("#"):
            code = int(line.split()[0], 16)


def pack(row):
    row = row + [0] * (-len(row) % 8)
    return bytes(sum(bit << i for i, bit in enumerate(row[at : at + 8])) for at in range(0, len(row), 8))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("font", type=Path)
    parser.add_argument("size", type=int)
    parser.add_argument("out", type=Path)
    parser.add_argument("--letters", default=LETTERS)
    parser.add_argument("--symbols", type=Path)
    args = parser.parse_args()

    glyphs = list(from_font(args.font, args.size, args.letters))
    capital = next(top for code, _, _, top, _ in glyphs if chr(code) in "H0")
    if args.symbols:
        glyphs += from_symbols(args.symbols)
    glyphs.sort()
    table, bits = b"", b""
    for code, rows, left, top, advance in glyphs:
        width = len(rows[0]) if rows else 0
        table += struct.pack("<HHBBbbBB", code, len(bits), width, len(rows), left, top, advance, 0)
        bits += b"".join(map(pack, rows))
    above = max(top for _, rows, _, top, _ in glyphs if rows)
    below = max(len(rows) - top for _, rows, _, top, _ in glyphs if rows)
    args.out.write_bytes(struct.pack("<BBBB", len(glyphs), capital, above, below) + table + bits)
    print(f"{args.out.name}: {len(glyphs)} glyphs, capitals {capital} px, {len(table) + len(bits) + 4} bytes")


main()
