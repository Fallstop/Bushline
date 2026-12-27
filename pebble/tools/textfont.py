# /// script
# dependencies = ["freetype-py==2.5.1"]
# ///
"""Makes a Pebble font with stems of an even width.

    uv run textfont.py FONT.ttf SIZE OUT.pbf [--letters "0123456789"]

The SDK's own generator leaves hinting to the font, and ours have none, so its
letters come out with stems of one and two pixels in the same word.
"""

import argparse
import sys
from pathlib import Path

import freetype

LETTERS = "".join(map(chr, range(32, 127))) + "°·±½¼¾…’‘āēīōūĀĒĪŌŪéèüöäëïñçÉôâ"
SDKS = Path.home() / ".local/share/pebble-sdk/SDKs"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("font", type=Path)
    parser.add_argument("size", type=int)
    parser.add_argument("out", type=Path)
    parser.add_argument("--letters", default=LETTERS)
    args = parser.parse_args()

    newest = max(p for p in SDKS.iterdir() if (p / "sdk-core").is_dir())
    sys.path.insert(0, str(newest / "sdk-core/pebble/common/tools/font"))
    freetype.FT_LOAD_TARGET_MONO |= freetype.FT_LOAD_FORCE_AUTOHINT
    from fontgen import MAX_GLYPHS, Font

    font = Font(str(args.font), args.size, MAX_GLYPHS, 512, False)
    font.set_regex_filter("[" + "".join("\\" + c if c in "\\]^-[" else c for c in args.letters) + "]")
    font.build_tables()
    args.out.write_bytes(font.bitstring())
    print(f"{args.out.name}: {args.out.stat().st_size} bytes")


main()
