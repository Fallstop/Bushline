#!/usr/bin/env python3
"""Check that a server answers every tile of the archives a release was made from with its bytes.

    uv run --no-project tileserver/scripts/check-tiles.py http://127.0.0.1:8088 CONFIG...

The configs are those `assemble` was given with `--config`, and have to name an `input`. The
archives are read by code that is not the publisher's. Archives with gzip or no compression
inside are understood.
"""
import gzip
import http.client
import json
import struct
import sys
import urllib.parse


def varints(data):
    n = shift = 0
    for byte in data:
        n |= (byte & 127) << shift
        shift += 7
        if byte < 128:
            yield n
            n = shift = 0


def entries(read, header, at, length):
    """Id, run, place and length of all tiles below the directory at `at`."""
    root, _, _, _, leaves, _, tiles = header['places']
    data = read(at, length)
    numbers = varints(gzip.decompress(data) if header['packed'] else data)
    count = next(numbers)
    steps, runs, lengths, places = ([next(numbers) for _ in range(count)] for _ in range(4))
    tile = place = 0
    for i in range(count):
        tile += steps[i]
        # 0 stands for "right after the one before".
        place = places[i] - 1 if places[i] else place + lengths[i - 1]
        if runs[i]:
            yield tile, runs[i], tiles + place, lengths[i]
        else:
            yield from entries(read, header, leaves + place, lengths[i])


def spot(tile):
    """Zoom, column and row of a tile by its number along the Hilbert curves of all zooms."""
    z = first = 0
    while tile >= first + 4 ** z:
        first += 4 ** z
        z += 1
    rest, x, y = tile - first, 0, 0
    for bit in range(z):
        side = 1 << bit
        right = rest >> 1 & 1
        down = (rest ^ right) & 1
        if not down:
            if right:
                x, y = side - 1 - x, side - 1 - y
            x, y = y, x
        x, y, rest = x + side * right, y + side * down, rest >> 2
    return z, x, y


def main():
    origin, *configs = sys.argv[1:]
    server = http.client.HTTPConnection(urllib.parse.urlsplit(origin).netloc, timeout=60)

    def get(path):
        server.request('GET', path)
        r = server.getresponse()
        return r.status, r.read()

    release = json.loads(get('/v1/release')[1])['release']
    for name in configs:
        config = json.load(open(name))
        with open(config['input'], 'rb') as f:
            def read(at, length):
                f.seek(at)
                return f.read(length)
            head = read(0, 127)
            header = {'places': struct.unpack('<7Q', head[8:64]), 'packed': head[97] == 2}
            tiles = 0
            for tile, run, place, length in entries(read, header, *header['places'][:2]):
                bytes_of = read(place, length)
                for n in range(tile, tile + run):
                    z, x, y = spot(n)
                    path = f"/v1/r/{release}/t/{config['id']}/{z}/{x}/{y}"
                    if get(path) != (200, bytes_of):
                        sys.exit(f'{path} differs from {config["input"]}')
                    tiles += 1
        print(f"{config['id']}: {tiles} tiles are answered as they are in {config['input']}")


if __name__ == '__main__':
    main()
