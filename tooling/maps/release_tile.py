"""Read a tile from an installed Bushline release, for asset preparation and test fixtures."""
import gzip
import json
from pathlib import Path
import sys

from pmtiles.reader import MmapSource, Reader
from pmtiles.tile import Compression, deserialize_directory, find_tile, zxy_to_tileid


def read_tile(store: Path, release: str, layer: str, z: int, x: int, y: int, *, raw=False) -> bytes:
    """By default return render-ready bytes. raw=True preserves the archive's exact encoding."""
    if not all(val.replace("-", "").replace(".", "").isalnum() and ".." not in val for val in (release, layer)):
        raise ValueError("Invalid release or layer")
    root = store / "releases" / release / "layers"
    info = json.loads((root / (layer + ".json")).read_bytes())["bushline"]
    shift = z - info["cellZoom"]
    if shift < 0:
        tile = info.get("overview")
    else:
        cells = json.loads((root / layer / "cells.json").read_bytes())["cells"]
        tile = next((c for c in cells if c["x"] == x >> shift and c["y"] == y >> shift), None)
    if tile and tile["minzoom"] <= z <= tile["maxzoom"]:
        with (store / "objects" / (tile["sha256"] + ".pmtiles")).open("rb") as source:
            read = MmapSource(source)
            header = Reader(read).header()
            offset, length = header["root_offset"], header["root_length"]
            content = None
            for _ in range(4):
                block = read(offset, length)
                # The Python library's directory reader assumes gzip. Bushline also uses plain
                # PMTiles directories for small cells to avoid inflating them on the device.
                if header["internal_compression"] == Compression.NONE:
                    block = gzip.compress(block, compresslevel=0)
                hit = find_tile(deserialize_directory(block), zxy_to_tileid(z, x, y))
                if not hit:
                    break
                if hit.run_length:
                    content = read(header["tile_data_offset"] + hit.offset, hit.length)
                    break
                offset, length = header["leaf_directory_offset"] + hit.offset, hit.length
            if content:
                if not raw and content.startswith(b"\x1f\x8b"):
                    content = gzip.decompress(content)
                return content
    return b""


if __name__ == "__main__":
    sys.stdout.buffer.write(read_tile(Path(sys.argv[1]), sys.argv[2], sys.argv[3], *map(int, sys.argv[4:7])))
