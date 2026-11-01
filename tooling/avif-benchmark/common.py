"""Paths and immutable metadata acquisition for the park experiment."""
import hashlib
import json
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / 'data/abel-tasman-avif'
RAW = DATA / 'provenance/raw'
RAW.mkdir(parents=True, exist_ok=True)


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + '.tmp')
    tmp.write_text(json.dumps(value, indent=2) + '\n')
    tmp.replace(path)


def sha(path):
    h = hashlib.sha256()
    with path.open('rb') as f:
        for b in iter(lambda: f.read(4 * 1024 * 1024), b''):
            h.update(b)
    return h.hexdigest()


def fetch(url, name, checksum=None):
    p = RAW / name
    receipt = p.with_suffix(p.suffix + '.receipt.json')
    if p.exists():
        r = json.loads(receipt.read_text())
        assert r['url'] == url and r['sha256'] == sha(p)
    else:
        start = time.time()
        with urllib.request.urlopen(url, timeout=120) as f:
            b = f.read()
            headers = dict(f.headers)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(b)
        save(receipt, dict(url=url, bytes=len(b), sha256=sha(p), headers=headers,
                           retrieved_unix=start))
    if checksum:
        assert checksum.startswith('1220') and sha(p) == checksum[4:]
    return json.loads(p.read_text())
