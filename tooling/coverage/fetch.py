"""Source COG acquisition from s3://nz-imagery over HTTPS: whole files (SHA-256 verified) or a sparse
copy holding only the TIFF header plus one overview level, pinned to the object's ETag with If-Match."""
import contextlib
import email.utils
import json
import os
import struct
import threading
import time
import urllib.parse
from concurrent.futures import FIRST_EXCEPTION, ThreadPoolExecutor, wait
import urllib.error
import urllib.request
from pathlib import Path
import base as b

CHUNK = 8 << 20
# The Sydney S3 route limits each connection (measured 0.07-1.5 MB/s) but scales with connections:
# 16 streams 2.8 MB/s, 48 streams 7.1 MB/s on 2026-11-01, so whole files are fetched as parallel ranges.
STREAMS = int(os.environ.get('BUSHLINE_COVERAGE_STREAMS', '48'))
ranges = ThreadPoolExecutor(STREAMS, thread_name_prefix='range')
stats_lock = threading.Lock()
# LINZ's static map site is not the S3 bulk channel; keep its concurrent connections modest.
HOST_STREAMS = {'static.topo.linz.govt.nz': threading.BoundedSemaphore(8)}
STATS = {'bytes': 0, 'seconds': 0.0, 'requests': 0, 'retries': 0}


def _request(url, method='GET', headers=None):
    return urllib.request.Request(url, method=method, headers={'User-Agent': b.USER_AGENT, **(headers or {})})


def head(url, attempts=6):
    """(size, etag, version id, S3 metadata multihash, Last-Modified) of the current object version."""
    for attempt in range(attempts):
        try:
            with urllib.request.urlopen(_request(url, 'HEAD'), timeout=60) as r:
                h = r.headers
                modified = email.utils.parsedate_to_datetime(h['Last-Modified']) if h.get('Last-Modified') else None
                return (int(h['Content-Length']), h['ETag'], h.get('x-amz-version-id'), h.get('x-amz-meta-multihash'),
                        modified)
        except urllib.error.HTTPError as e:
            if e.code not in (429, 500, 502, 503, 504) or attempt == attempts - 1:
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
            if attempt == attempts - 1:
                raise
        with stats_lock:
            STATS['retries'] += 1
        time.sleep(min(120, 3 * 2 ** attempt))


class Unverifiable(RuntimeError):
    """The object has no metadata tying it to the locked checksum, so only a whole-file read will do."""


def pinned(item, require_identity):
    """HEAD the object and pin reads to its immutable S3 version.

    LINZ stores the STAC multihash as object metadata (on all but some 2024-era uploads); a mismatch
    means the object changed after locking. Sparse copies cannot be hashed whole, so they need that
    proof; without it, Unverifiable tells the caller to fetch and SHA-256-check the whole file."""
    size, etag, version, multihash, _ = head(item['url'])
    if multihash is not None and b.multihash_sha256(multihash) != item['sha256']:
        raise RuntimeError(f"{item['id']}: S3 object no longer matches the locked SHA-256; re-lock")
    if require_identity and (multihash is None or version is None):
        raise Unverifiable(f"{item['id']}: no S3 multihash/version to pin a partial read to")
    url = item['url'] + (f'?versionId={urllib.parse.quote(version)}' if version else '')
    return size, etag, url


def gather(futures):
    """Wait for every future before returning or raising, so no writer outlives its descriptor."""
    done, pending = wait(futures, return_when=FIRST_EXCEPTION)
    if pending:
        for f in pending:
            f.cancel()
        wait(pending)
    errors = [f.exception() for f in futures if not f.cancelled() and f.exception() is not None]
    if errors:
        raise errors[0]


def read_range(url, etag, start, end, sink, attempts=6):
    """Write bytes [start, end) to sink(offset, data); resumes within the range after a failure."""
    pos = start
    for attempt in range(attempts):
        t0 = time.perf_counter()
        try:
            req = _request(url, headers={'Range': f'bytes={pos}-{end - 1}', 'If-Match': etag})
            with HOST_STREAMS.get(urllib.parse.urlsplit(url).hostname, contextlib.nullcontext()), \
                    urllib.request.urlopen(req, timeout=120) as r:
                if r.status != 206:
                    raise RuntimeError(f'{url}: expected 206, got {r.status}')
                while pos < end:
                    data = r.read(min(1 << 20, end - pos))
                    if not data:
                        break
                    sink(pos, data)
                    pos += len(data)
                    with stats_lock:
                        STATS['bytes'] += len(data)
            if pos == end:
                return
        except urllib.error.HTTPError as e:
            if e.code == 412:
                raise RuntimeError(f'{url}: object changed (ETag {etag} no longer matches); re-lock') from e
            if e.code not in (429, 500, 502, 503, 504):
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
            pass
        finally:
            with stats_lock:
                STATS['seconds'] += time.perf_counter() - t0
                STATS['requests'] += 1
        with stats_lock:
            STATS['retries'] += 1
        time.sleep(min(120, 3 * 2 ** attempt))
    raise RuntimeError(f'{url}: range {start}-{end} failed after {attempts} attempts')


_dest_locks, _dest_guard = {}, threading.Lock()


def whole(item, dest):
    """One acquisition per destination: different overview levels of an unverifiable item share it."""
    with _dest_guard:
        lock = _dest_locks.setdefault(str(dest), threading.Lock())
    with lock:
        return _whole(item, dest)


def _whole(item, dest):
    """Full object as parallel ranges into a preallocated .part with a durable chunk map; activated
    only after its SHA-256 matches STAC. A changed ETag discards the partial copy."""
    if dest.exists():
        return dest
    size, etag, url = pinned(item, require_identity=False)
    part = dest.with_name(dest.name + '.part')
    meta = dest.with_name(dest.name + '.json')
    dest.parent.mkdir(parents=True, exist_ok=True)
    try:
        state = json.loads(meta.read_text()) if meta.exists() and part.exists() else {}
    except ValueError:  # a torn checkpoint: start this object again rather than wedge on it
        state = {}
    if state.get('etag') != etag or state.get('size') != size or state.get('url') != url:
        state = {'etag': etag, 'size': size, 'url': url, 'chunk': CHUNK, 'done': []}
        with part.open('wb') as f:
            f.truncate(size)
    done, lock = set(state['done']), threading.Lock()
    fd = os.open(part, os.O_RDWR)
    try:
        def chunk(start):
            read_range(url, etag, start, min(size, start + CHUNK), lambda pos, d: os.pwrite(fd, d, pos))
            os.fsync(fd)
            with lock:
                done.add(start)
                b.save_json(meta, {**state, 'done': sorted(done)}, indent=None)
        gather([ranges.submit(chunk, s) for s in range(0, size, CHUNK) if s not in done])
    finally:
        os.close(fd)
    if b.sha256_file(part) != item['sha256']:
        part.unlink()
        meta.unlink()
        raise RuntimeError(f"{item['id']}: download does not match STAC SHA-256; discarded")
    part.replace(dest)
    meta.unlink()
    b.fsync_dir(dest.parent)
    return dest


def _ifds(read):
    """Parse classic or BigTIFF IFDs: list of {tag: values}."""
    hdr = read(0, 16)
    if hdr[:2] != b'II':
        raise RuntimeError('Only little-endian TIFF is supported')
    big = struct.unpack_from('<H', hdr, 2)[0] == 43
    fmt = {3: 'H', 4: 'I', 16: 'Q', 18: 'Q', 1: 'B', 2: 'B', 7: 'B', 12: 'd', 5: 'II'}
    size = {3: 2, 4: 4, 16: 8, 18: 8, 1: 1, 2: 1, 7: 1, 12: 8, 5: 8}
    off = struct.unpack_from('<Q', hdr, 8)[0] if big else struct.unpack_from('<I', hdr, 4)[0]
    out = []
    while off:
        n = struct.unpack('<Q' if big else '<H', read(off, 8 if big else 2))[0]
        width = 20 if big else 12
        raw = read(off + (8 if big else 2), n * width + (8 if big else 4))
        tags = {}
        for i in range(n):
            e = raw[i * width:(i + 1) * width]
            tag, typ = struct.unpack_from('<HH', e)
            count = struct.unpack_from('<Q' if big else '<I', e, 4)[0]
            nbytes = count * size.get(typ, 1)
            inline = e[12:20] if big else e[8:12]
            data = inline[:nbytes] if nbytes <= len(inline) else read(
                struct.unpack('<Q' if big else '<I', inline)[0], nbytes)
            if tag in (254, 256, 257, 322, 323, 324, 325) and typ in (3, 4, 16):
                tags[tag] = list(struct.unpack(f'<{count}{fmt[typ]}', data))
        out.append(tags)
        off = struct.unpack_from('<Q' if big else '<I', raw, n * width)[0]
    return out


def overview(item, level, dest):
    """Sparse local COG with the header and overview `level` (0 = first overview) at original offsets."""
    if dest.exists():
        return dest
    size, etag, url = pinned(item, require_identity=True)
    part = dest.with_name(dest.name + '.part')
    dest.parent.mkdir(parents=True, exist_ok=True)
    cache = {}

    def read(off, n):
        out, pos = bytearray(), off
        while pos < off + n:
            start = pos - pos % (1 << 20)
            if start not in cache:
                buf = bytearray()
                read_range(url, etag, start, min(size, start + (1 << 20)), lambda _, d: buf.extend(d))
                cache[start] = bytes(buf)
            take = cache[start][pos - start:off + n - start]
            if not take:
                raise RuntimeError(f"{item['id']}: TIFF structure points past the end of the object")
            out += take
            pos += len(take)
        return bytes(out)

    ifds = [d for d in _ifds(read) if not (d.get(254, [0])[0] & 4)]  # drop mask IFDs
    if level + 1 >= len(ifds):
        raise RuntimeError(f"{item['id']}: no overview level {level}")
    tiles = ifds[level + 1]
    pairs = [(o, c) for o, c in zip(tiles[324], tiles[325]) if c]
    with part.open('wb') as f:
        f.truncate(size)
        for start in sorted(cache):
            f.seek(start)
            f.write(cache[start])
        if pairs:
            lo = max(0, min(o for o, _ in pairs) - 4)  # GDAL COG block leaders precede each tile
            hi = min(size, max(o + c for o, c in pairs) + 4)

            f.flush()
            fd = f.fileno()
            gather([ranges.submit(read_range, url, etag, st, min(hi, st + CHUNK), lambda pos, d: os.pwrite(fd, d, pos))
                    for st in range(lo, hi, CHUNK)])
        f.flush()
        os.fsync(f.fileno())
    dest.with_name(dest.name + '.json').write_text(json.dumps({'etag': etag, 'size': size, 'level': level, 'url': url,
                                                               'sha256': item['sha256']}))
    part.replace(dest)
    b.fsync_dir(dest.parent)
    return dest


def seed(item, seeds, verified):
    """A pre-existing SHA-256-verified full copy (never deleted by the pipeline), if any."""
    for d in seeds:
        p = Path(d) / item.get('file', f"{item['id']}.tiff")
        if p.is_file():
            st = p.stat()
            key = f'{p}:{st.st_size}:{st.st_mtime_ns}'
            if verified.get(key) == item['sha256'] or b.sha256_file(p) == item['sha256']:
                verified[key] = item['sha256']
                return p
    return None
