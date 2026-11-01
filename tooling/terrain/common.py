"""Persistent bounded HTTP acquisition. No implicit retries or cache repair."""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / 'data/anchorage-terrain'
CAP = 500 * 1024**2
BBOX = [173.0, -41.02, 173.1, -40.92]


def dump(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + '.tmp')
    text = json.dumps(value, indent=2, sort_keys=True)
    if text.count('\n') >= 399:
        if isinstance(value, list):
            text = '[\n' + ',\n'.join(json.dumps(v, sort_keys=True) for v in value) + '\n]'
        else:
            text = '{\n' + ',\n'.join(json.dumps(k)+': '+json.dumps(v,sort_keys=True) for k,v in sorted(value.items())) + '\n}'
    tmp.write_text(text + '\n')
    tmp.replace(path)


def sha(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def fetch(url, name, limit, byte_range=None, identity=None, expected=None):
    lock_path = DATA / 'provenance/inputs.lock.json'
    if lock_path.exists():
        pinned = next((r for r in json.loads(lock_path.read_text()) if r['name'] == name), None)
        if pinned:
            if expected and expected != pinned['sha256']:
                raise ValueError('Input revision changed')
            expected = pinned['sha256']
    path = DATA / 'raw' / name
    receipt = path.with_name(path.name + '.receipt.json')
    request = {'url': url, 'range': list(byte_range) if byte_range else None}
    if path.exists() or receipt.exists():
        try:
            record = json.loads(receipt.read_text())
            assert record['request'] == request
            assert record['bytes'] == path.stat().st_size <= limit
            assert record['sha256'] == sha(path)
            assert record['status'] == (206 if byte_range else 200)
            assert record['acquiredAt'] and record['headers']
            if identity:
                assert record['headers']['etag'] == identity['etag']
                assert record['headers']['content-range'].endswith('/' + str(identity['size']))
            if expected:
                assert record['sha256'] == expected
        except (OSError, ValueError, KeyError, TypeError, AssertionError) as error:
            raise ValueError(f'Missing/corrupt cache receipt or input: {path}') from error
        return path
    if os.environ.get('TERRAIN_OFFLINE') == '1':
        raise ValueError(f'Offline cache miss: {name}')
    ledger_path = DATA / 'provenance/transfers.json'
    with (DATA / 'work/acquire.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        ledger = json.loads(ledger_path.read_text()) if ledger_path.exists() else {
            'capBytes': CAP, 'entries': [], 'dependencyDownloadBytes': 0,
            'accounting': 'Measured HTTP entity bytes and response headers; 16KiB additional per-request overhead reservation. TLS/TCP bytes not packet-captured. Interrupted attempts retain full reservation.'}
        ceiling = limit + 16384
        if sum(e['chargedBytes'] for e in ledger['entries']) + ceiling > CAP:
            raise ValueError('500 MiB cap exceeded')
        entry = dict(request, chargedBytes=ceiling, receivedBodyBytes=0, status='incomplete')
        ledger['entries'].append(entry)
        dump(ledger_path, ledger)
        headers = {'Accept-Encoding': 'identity', 'User-Agent': 'Bushline-bounded-terrain/1'}
        if byte_range:
            headers['Range'] = f'bytes={byte_range[0]}-{byte_range[1]}'
        if identity:
            headers['If-Match'] = identity['etag']
        total = 0
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=90) as response:
                rh = {k.lower(): v for k, v in response.headers.items()}
                header_bytes = len(response.headers.as_bytes())
                assert header_bytes <= 16384
                assert int(rh.get('content-length', limit)) <= limit
                if byte_range:
                    assert response.status == 206
                    assert rh['content-range'].startswith(f'bytes {byte_range[0]}-{byte_range[1]}/')
                if identity:
                    assert rh['etag'] == identity['etag']
                    assert rh['content-range'].endswith('/' + str(identity['size']))
                path.parent.mkdir(parents=True, exist_ok=True)
                part = path.with_name(path.name + '.part')
                with part.open('wb') as out:
                    while total < limit:
                        block = response.read(min(65536, limit-total))
                        if not block:
                            break
                        total += len(block)
                        out.write(block)
                if total == limit and 'content-length' not in rh:
                    extra = response.read(1)
                    total += len(extra)
                    assert not extra, 'Response exceeds bound'
                assert total == int(rh.get('content-length', total))
                if byte_range:
                    assert total == byte_range[1] - byte_range[0] + 1
                if expected:
                    assert sha(part) == expected
                record = dict(request=request, bytes=total, sha256=sha(part),
                              acquiredAt=time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
                              status=response.status, headers=rh)
                part.replace(path)
                dump(receipt, record)
                entry.update(status='complete', receivedBodyBytes=total,
                             responseHeaderBytes=header_bytes, chargedBytes=total+16384)
        finally:
            entry['receivedBodyBytes'] = total
            dump(ledger_path, ledger)
    return path


def get_json(url, name, limit=1024*1024, expected=None):
    return json.loads(fetch(url, name, limit, expected=expected).read_text())


def object_file(path):
    digest = sha(path)
    target = DATA / 'objects' / (digest + ''.join(path.suffixes))
    if not target.exists():
        target.write_bytes(path.read_bytes())
    assert sha(target) == digest
    return {'localPath': str(target.relative_to(ROOT)), 'bytes': target.stat().st_size, 'sha256': digest}
