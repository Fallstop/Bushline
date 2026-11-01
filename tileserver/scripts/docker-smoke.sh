#!/usr/bin/env bash
set -euo pipefail
: "${BUSHLINE_DATA_DIR:?Set BUSHLINE_DATA_DIR to the assembled fixture}"
smoke_container="$(docker run -d --rm --read-only --cap-drop ALL --security-opt no-new-privileges:true \
  -v "$BUSHLINE_DATA_DIR:/data:ro" -p 127.0.0.1::8088 bushline-tiles:local)"
trap 'docker stop "$smoke_container" >/dev/null' EXIT
smoke_port="$(docker port "$smoke_container" 8088/tcp)"
python3 - "$smoke_port" <<'PY'
import hashlib, json, sys, urllib.request
origin = 'http://' + sys.argv[1]
def get(path, headers=None):
    return urllib.request.urlopen(urllib.request.Request(origin + path, headers=headers or {}))
assert get('/healthz').status == 200
with get('/v1/release') as r:
    release = json.load(r)
assert len(release['layers']) == 3
for ref in release['layers']:
    with get(ref['url']) as r:
        raw = r.read()
    assert hashlib.sha256(raw).hexdigest() == ref['sha256'] and len(raw) == ref['bytes']
    layer = json.loads(raw)
    with get(layer['bushline']['cells']['url']) as r:
        cells = json.load(r)['cells']
    cell = cells[0]
    path = '/v1/o/' + cell['sha256'] + '.pmtiles'
    with get(path) as r:
        raw = r.read()
        assert r.headers.get('Content-Encoding') is None
    assert hashlib.sha256(raw).hexdigest() == cell['sha256']
    with get(path, {'Range':'bytes=0-126'}) as r:
        assert r.status == 206 and r.read() == raw[:127]
    tile = layer['tiles'][0].replace('{z}',str(layer['bushline']['cellZoom'])).replace('{x}',str(cell['x'])).replace('{y}',str(cell['y']))
    with get(tile) as r:
        assert r.status == 200 and r.read()
print('Docker smoke passed: health, release, 3 layers, SHA-256, full/range archives and tiles')
PY
