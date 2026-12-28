#!/usr/bin/env python3
"""Write three tiny archives and the layer configs to assemble a release from them.

    uv run --no-project tileserver/scripts/small-inputs.py FOLDER

Each archive has the first tile of zooms 11 to 13. The tiles are texts: neither the publisher
nor the server looks into them. The paths in the configs count from the folder.
"""
import gzip
import json
import pathlib
import struct
import sys

ZOOMS = (11, 12, 13)
# Compression and type of the tiles, as numbered in PMTiles, and what the config says of them.
LAYERS = {
    'osm': (2, 1, {'tileSize': 512, 'schema': {'name': 'test', 'version': '1'}}),
    'topo50': (1, 2, {'tileSize': 256, 'schema': None}),
    'aerial': (1, 5, {'tileSize': 512, 'schema': None}),
}


def varint(n):
    out = bytearray()
    while n >= 128:
        out.append(n % 128 + 128)
        n //= 128
    return bytes([*out, n])


def archive(compression, kind, name):
    tiles = [f'{name} tile of zoom {z}'.encode() * 9 for z in ZOOMS]
    if compression == 2:
        tiles = [gzip.compress(t, mtime=0) for t in tiles]
    # Tiles are numbered through all zooms, so the first of zoom z comes after 1 + 4 + ... others.
    ids = [(4 ** z - 1) // 3 for z in ZOOMS]
    steps = [ids[0], *(b - a for a, b in zip(ids, ids[1:]))]
    # The number of tiles, then of all of them the step in id, the run, the length, and the place: 0 for "right after".
    root = b''.join(map(varint, [len(ids), *steps, *([1] * len(ids)), *map(len, tiles), 1, *([0] * (len(ids) - 1))]))
    metadata = json.dumps({'vector_layers': [{'id': 'roads', 'fields': {}}]} if kind == 1 else {}).encode()
    data = b''.join(tiles)
    head, sections = b'PMTiles\x03', b''
    at = 127
    for part in (root, metadata, b'', data):
        sections += struct.pack('<QQ', at, len(part))
        at += len(part)
    counts = struct.pack('<QQQ', *([len(ids)] * 3))
    # In order of id, nothing packed but the tiles, and the whole of New Zealand.
    rest = bytes([1, 1, compression, kind, min(ZOOMS), max(ZOOMS)]) + struct.pack('<4iB2i', 1660000000, -480000000, 1790000000, -340000000, 11, 1725000000, -410000000)
    return head + sections + counts + rest + root + metadata + data


def main():
    folder = pathlib.Path(sys.argv[1])
    for name, (compression, kind, more) in LAYERS.items():
        (folder / f'{name}.pmtiles').write_bytes(archive(compression, kind, name))
        source = {'id': 'test', 'title': 'Test', 'licence': 'CC0-1.0', 'licenceUrl': 'https://example.org/', 'licensors': [], 'producers': []}
        config = {'id': name, 'name': f'{name} for a test', 'input': f'{name}.pmtiles', 'cellZoom': 12, 'attribution': 'Nobody',
                  'sources': [source], 'encoding': {}, **more}
        (folder / f'{name}.json').write_text(json.dumps(config))


if __name__ == '__main__':
    main()
