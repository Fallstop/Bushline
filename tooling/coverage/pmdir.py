"""Read PMTiles v3 directories with either internal compression: the Python pmtiles reader assumes gzip,
but the tile server's canonical objects store directories uncompressed."""
import collections
import gzip
import struct

_FIRST_ID = [0]
for _z in range(32):
    _FIRST_ID.append(_FIRST_ID[-1] + 4 ** _z)


def zoom(tile_id):
    return next(z for z in range(32) if tile_id < _FIRST_ID[z + 1])


def zxy(tile_id):
    """PMTiles tile id to (z, x, y): position along the zoom's Hilbert curve."""
    z = zoom(tile_id)
    n, d, x, y, s = 1 << z, tile_id - _FIRST_ID[z], 0, 0, 1
    while s < n:
        rx = 1 & (d // 2)
        ry = 1 & (d ^ rx)
        if ry == 0:
            if rx == 1:
                x, y = s - 1 - x, s - 1 - y
            x, y = y, x
        x += s * rx
        y += s * ry
        d //= 4
        s *= 2
    return z, x, y


def _varints(buf):
    i = 0
    while i < len(buf):
        v = shift = 0
        while True:
            byte = buf[i]
            i += 1
            v |= (byte & 0x7F) << shift
            shift += 7
            if byte < 0x80:
                break
        yield v


def _directory(f, offset, length, compression):
    f.seek(offset)
    raw = f.read(length)
    if compression == 2:
        raw = gzip.decompress(raw)
    elif compression != 1:
        raise ValueError(f'unsupported internal compression {compression}')
    it = _varints(raw)
    n = next(it)
    ids, t = [], 0
    for _ in range(n):
        t += next(it)
        ids.append(t)
    runs = [next(it) for _ in range(n)]
    lengths = [next(it) for _ in range(n)]
    offsets = []
    for k in range(n):
        o = next(it)
        offsets.append(offsets[-1] + lengths[k - 1] if o == 0 and k > 0 else o - 1)
    return zip(ids, runs, lengths, offsets)


def entries(path):
    """(tile_id, run_length, length, data offset) for every tile entry, leaf directories followed."""
    with open(path, 'rb') as f:
        h = f.read(127)
        if h[:7] != b'PMTiles' or h[7] != 3:
            raise ValueError(f'{path}: not PMTiles v3')
        root_off, root_len, _, _, leaf_off, _, data_off = struct.unpack('<7Q', h[8:64])
        stack, out = [(root_off, root_len)], []
        while stack:
            o, ln = stack.pop()
            for tid, run, length, off in _directory(f, o, ln, h[97]):
                if run == 0:
                    stack.append((leaf_off + off, length))
                else:
                    out.append((tid, run, length, data_off + off))
        return sorted(out)


def tiles(path, want_zoom=None):
    """Yield (z, tile_id, bytes) for stored tiles, optionally of one zoom."""
    with open(path, 'rb') as f:
        for tid, _, length, off in entries(path):
            z = zoom(tid)
            if want_zoom is None or z == want_zoom:
                f.seek(off)
                yield z, tid, f.read(length)


def signature(path):
    """Tile ids with their stored lengths: equal for an archive and its canonical rewrite."""
    out = collections.Counter()
    for tid, run, length, _ in entries(path):
        for k in range(run):
            out[tid + k] = length
    return out
