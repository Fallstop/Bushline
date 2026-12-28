"""Checks the watch's base, what a phone keeps of the map for the whole country, against the map that
`topo-watch base` made it from (pebble/docs/formats.md).

    python watch_base.py map.tpk base.tpk
"""
from itertools import accumulate, pairwise
from pathlib import Path
from struct import unpack_from
import sys

import gridpack

# Metres per pixel from which the map is whole.
WHOLE = 32


def tiles(block: bytes) -> list[bytes]:
    ends = list(accumulate(unpack_from("<16H", block), initial=32))
    if ends[-1] != len(block):
        raise ValueError("a block is not as long as its tiles")
    return [block[a:b] for a, b in pairwise(ends)]


def names(block: bytes) -> list[bytes]:
    """The labels of each tile, as they are in the file."""
    return [tile and tile[2 + unpack_from("<H", tile)[0]:] for tile in tiles(block)]


def bare(block: bytes) -> bool:
    """Whether there is nothing but names in it: no pixels, and no tile without a name."""
    return all(not tile or tile[:2] == b"\0\0" and len(tile) > 2 for tile in tiles(block))


def check(whole: gridpack.GridPack, base: gridpack.GridPack) -> dict[float, int]:
    """Fails unless the base holds just what it should. Returns the bytes of blocks at each level."""
    said = [(pack.info["what"], pack.info["built"], pack.info["sources"], list(pack.layers)) for pack in (whole, base)]
    if said[0][0] != "map" or said[1] != ("base", *said[0][1:]):
        raise ValueError(f"not a map and its base: {said}")
    sizes = {}
    for unit in whole.layers:
        held = dict(base.blocks(unit))
        if unit >= WHOLE:
            same = held == dict(whole.blocks(unit))
        else:
            wanted = {place: found for place, block in whole.blocks(unit) if any(found := names(block))}
            same = all(map(bare, held.values())) and {place: names(block) for place, block in held.items()} == wanted
        if not same or not held:
            raise ValueError(f"the base is not as the map at {unit} m")
        sizes[unit] = sum(map(len, held.values()))
    return sizes


if __name__ == "__main__":
    try:
        sizes = check(*(gridpack.GridPack(Path(path)) for path in sys.argv[1:3]))
    except ValueError as error:
        raise SystemExit(str(error)) from None
    print("the base is as the map: " + ", ".join(f"{size / 1e6:.2f} MB at {unit} m" for unit, size in sizes.items()))
