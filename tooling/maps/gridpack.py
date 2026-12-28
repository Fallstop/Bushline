"""Grid packs: blocks on a square lattice in one file, read by range (pebble/docs/formats.md)."""
from collections.abc import Iterator
from itertools import accumulate
import json
from pathlib import Path
from struct import pack, unpack_from

MAGIC = b"BUSHGRID"
VERSION = 1
PAGE = 32
CELLS = [(x, y) for y in range(PAGE) for x in range(PAGE)]


def write(path: Path, what: str, built: str, sources: list[str], layers: dict[float, dict[tuple[int, int], bytes]]) -> int:
    """`layers` maps a unit to its blocks by (x, y); leave empty blocks out. Returns headBytes."""
    tables = []
    for blocks in layers.values():
        xs, ys = {x // PAGE for x, _ in blocks} or {0}, {y // PAGE for _, y in blocks} or {0}
        tables.append((min(xs), min(ys), max(xs) - min(xs) + 1, max(ys) - min(ys) + 1))
    sizes = [4 * cols * rows for _, _, cols, rows in tables]

    def describe(length):
        starts = accumulate(sizes, initial=20 + length)
        listed = [{"unit": unit, "x0": x0, "y0": y0, "cols": cols, "rows": rows, "table": at}
                  for unit, (x0, y0, cols, rows), at in zip(layers, tables, starts)]
        return json.dumps({"what": what, "built": built, "sources": sources, "layers": listed},
                          ensure_ascii=False, separators=(",", ":")).encode()

    # The JSON names offsets that depend on its own length, so it is padded to a fixed one.
    length = len(describe(0)) + 64 & ~3
    head = 20 + length + sum(sizes)
    offsets, pages, at = [], [], head
    for blocks, (x0, y0, cols, rows) in zip(layers.values(), tables):
        for page_y in range(y0, y0 + rows):
            for page_x in range(x0, x0 + cols):
                held = [blocks.get((page_x * PAGE + x, page_y * PAGE + y), b"") for x, y in CELLS]
                if not any(held):
                    offsets.append(0)
                    continue
                pages.append(pack("<1024H", *map(len, held)) + b"".join(held))
                offsets.append(at)
                at += len(pages[-1])
    with path.open("wb") as out:
        out.write(MAGIC + pack("<3I", VERSION, head, length) + describe(length).ljust(length))
        out.write(pack(f"<{len(offsets)}I", *offsets))
        out.writelines(pages)
    return head


class GridPack:
    def __init__(self, path: Path):
        self.data = path.read_bytes()
        version, self.head_bytes, length = unpack_from("<3I", self.data, 8)
        if self.data[:8] != MAGIC or version != VERSION:
            raise ValueError(f"{path} is not a grid pack this can read")
        self.info = json.loads(self.data[20:20 + length])
        self.layers = {layer["unit"]: layer for layer in self.info["layers"]}

    def block(self, unit: float, x: int, y: int) -> bytes:
        layer = self.layers[unit]
        column, row = x // PAGE - layer["x0"], y // PAGE - layer["y0"]
        if not (0 <= column < layer["cols"] and 0 <= row < layer["rows"]):
            return b""
        page, = unpack_from("<I", self.data, layer["table"] + 4 * (row * layer["cols"] + column))
        if not page:
            return b""
        lengths = unpack_from("<1024H", self.data, page)
        slot = y % PAGE * PAGE + x % PAGE
        start = page + 2048 + sum(lengths[:slot])
        return self.data[start:start + lengths[slot]]

    def blocks(self, unit: float) -> Iterator[tuple[tuple[int, int], bytes]]:
        """Every block of a layer that has something in it, by (x, y)."""
        layer = self.layers[unit]
        pages = unpack_from(f"<{layer['cols'] * layer['rows']}I", self.data, layer["table"])
        for page, start in enumerate(pages):
            if not start:
                continue
            row, column = divmod(page, layer["cols"])
            lengths = unpack_from("<1024H", self.data, start)
            for (x, y), length, at in zip(CELLS, lengths, accumulate(lengths, initial=start + 2048)):
                if length:
                    yield ((layer["x0"] + column) * PAGE + x, (layer["y0"] + row) * PAGE + y), self.data[at:at + length]
