"""Deterministic PMTiles v3 writer: tiles in tile-id order, gzip directories/metadata with mtime 0."""
import gzip
import json
import math
import types
import pmtiles.tile as pt
from pmtiles.tile import Compression, Entry, TileType, serialize_header, zxy_to_tileid
from pmtiles.writer import optimize_directories

# pmtiles 3.7 calls gzip.compress without mtime, which stamps the build time into directories.
pt.gzip = types.SimpleNamespace(compress=lambda b: gzip.compress(b, mtime=0), decompress=gzip.decompress)


def write(path, tiles, bounds, center, metadata):
    """tiles: {(z, x, y): bytes}. Identical tile bodies are stored once. Returns the header dict."""
    entries, blobs, offsets, offset = [], [], {}, 0
    for tid, data in sorted((zxy_to_tileid(*k), v) for k, v in tiles.items()):
        if data in offsets:
            last = entries[-1]
            if last.offset == offsets[data] and tid == last.tile_id + last.run_length:
                last.run_length += 1
            else:
                entries.append(Entry(tid, offsets[data], len(data), 1))
            continue
        offsets[data] = offset
        entries.append(Entry(tid, offset, len(data), 1))
        blobs.append(data)
        offset += len(data)
    root, leaves, _ = optimize_directories(entries, 16384 - 127)
    meta = gzip.compress(json.dumps(metadata, sort_keys=True, ensure_ascii=False).encode(), mtime=0)
    zs = [k[0] for k in tiles]
    w, s, e, n = bounds
    header = dict(
        specVersion=3, root_offset=127, root_length=len(root), metadata_offset=127 + len(root),
        metadata_length=len(meta), leaf_directory_offset=127 + len(root) + len(meta), leaf_directory_length=len(leaves),
        tile_data_offset=127 + len(root) + len(meta) + len(leaves), tile_data_length=offset,
        addressed_tiles_count=len(tiles), tile_entries_count=len(entries), tile_contents_count=len(blobs),
        clustered=True, internal_compression=Compression.GZIP, tile_compression=Compression.NONE,
        tile_type=TileType.AVIF, min_zoom=min(zs), max_zoom=max(zs),
        min_lon_e7=math.floor(w * 1e7), min_lat_e7=math.floor(s * 1e7), max_lon_e7=math.ceil(e * 1e7), max_lat_e7=math.ceil(n * 1e7),
        center_zoom=center[2], center_lon_e7=int(center[0] * 1e7), center_lat_e7=int(center[1] * 1e7),
    )
    tmp = path.with_suffix('.tmp')
    with tmp.open('wb') as f:
        f.write(serialize_header(header))
        f.write(root)
        f.write(meta)
        f.write(leaves)
        for b in blobs:
            f.write(b)
    tmp.replace(path)
    return header
