#!/usr/bin/env bash
# Checks an image of the tile server, run the way tileserver/compose.yaml runs it:
#   tileserver/scripts/docker-smoke.sh [IMAGE]
# The store is that in BUSHLINE_DATA_DIR, which is only read, or else a tiny one that the
# image itself assembles.
set -euo pipefail
image="${1:-bushline-tiles:local}"
here="$(cd "$(dirname "$0")" && pwd)"
options=(--read-only --cap-drop ALL --security-opt no-new-privileges:true)
work="$(mktemp -d)"
container=""
finish() {
  [ -z "$container" ] || docker rm --force "$container" >/dev/null
  rm -rf -- "$work"
}
trap finish EXIT
store="${BUSHLINE_DATA_DIR:-$work/store}"
if [ -z "${BUSHLINE_DATA_DIR:-}" ]; then
  uv run --no-project "$here/small-inputs.py" "$work"
  mkdir "$store"
  docker run --rm "${options[@]}" --network none --user "$(id -u):$(id -g)" -v "$work:/work" -w /work "$image" \
    --data-dir /work/store assemble --release smoke --published 2026-11-01T00:00:00Z \
    --config osm.json --config topo50.json --config aerial.json
fi
container="$(docker run -d "${options[@]}" -v "$store:/data:ro" -p 127.0.0.1::8088 "$image")"
uv run --no-project python3 - "$(docker port "$container" 8088/tcp)" <<'PY'
import gzip, hashlib, json, sys, time, urllib.error, urllib.request
origin = 'http://' + sys.argv[1]
def get(path, headers={}, method='GET'):
    try:
        with urllib.request.urlopen(urllib.request.Request(origin + path, headers=headers, method=method)) as r:
            return r.status, r.headers, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.headers, e.read()
def sha256(data):
    return hashlib.sha256(data).hexdigest()
for _ in range(100):
    try:
        assert get('/healthz')[0] == 200
        break
    except OSError:
        time.sleep(0.05)
else:
    sys.exit('the server does not answer')
status, headers, pointer = get('/v1/release')
assert status == 200 and headers['Cache-Control'] == 'no-cache'
assert get('/v1/release', {'If-None-Match': headers['ETag']})[0] == 304
status, headers, packed = get('/v1/release', {'Accept-Encoding': 'gzip'})
assert headers['Content-Encoding'] != 'gzip' or gzip.decompress(packed) == pointer
release = json.loads(pointer)
assert get('/v1/none')[0] == 404
tiles = 0
for ref in release['layers']:
    raw = get(ref['url'])[2]
    assert sha256(raw) == ref['sha256'] and len(raw) == ref['bytes']
    layer = json.loads(raw)
    cell = min(json.loads(get(layer['bushline']['cells']['url'])[2])['cells'], key=lambda c: c['bytes'])
    path = f"/v1/o/{cell['sha256']}.pmtiles"
    status, headers, raw = get(path)
    assert status == 200 and headers['Content-Encoding'] is None and sha256(raw) == cell['sha256']
    status, headers, part = get(path, {'Range': 'bytes=0-126'})
    assert status == 206 and part == raw[:127]
    status, headers, body = get(path, method='HEAD')
    assert status == 200 and int(headers['Content-Length']) == len(raw) and not body
    tile = layer['tiles'][0].format(z=layer['bushline']['cellZoom'], x=cell['x'], y=cell['y'])
    status, headers, body = get(tile)
    # The smallest cell of a real layer may have no tile of this zoom.
    assert status == 204 or status == 200 and headers['ETag'] == f'"sha256-{sha256(body)}"'
    tiles += status == 200
assert tiles
print(f"{len(release['layers'])} layers of release {release['release']} are served: metadata, archives, ranges and tiles")
PY
began=$(date +%s%N)
docker stop "$container" >/dev/null
took=$((($(date +%s%N) - began) / 1000000))
code="$(docker inspect -f '{{.State.ExitCode}}' "$container")"
[ "$code" = 0 ] && [ "$took" -lt 5000 ] || { docker logs "$container" | tail -20 >&2; echo "stopped with code $code after $took ms" >&2; exit 1; }
echo "$image passed, and stopped in $took ms"
