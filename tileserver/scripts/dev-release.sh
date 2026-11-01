#!/usr/bin/env bash
# Builds the development release: NZ-wide OSM vector plus the Anchorage Topo50 and aerial fixtures.
set -euo pipefail
: "${BUSHLINE_FIXTURE_ROOT:?Set BUSHLINE_FIXTURE_ROOT to the main checkout containing data/ and tooling/}"
script_root="$(cd -- "$(dirname -- "$0")/.." && pwd)"
sources="${BUSHLINE_SOURCES_DIR:-$HOME/.local/share/bushline/sources}"
pmtiles="${PMTILES:-$BUSHLINE_FIXTURE_ROOT/tooling/maps/.tools/pmtiles}"
nz="$sources/protomaps-nz-20261031.pmtiles"
# Re-extracting this build and bbox is byte-identical; a mismatch means a different input.
nz_sha256=58793ec70e2a4e3bd07986d724115581cc240fb2947075d92a077bca5e1a7472

mkdir -p "$sources"
if [[ ! -f "$nz" ]]; then
  "$pmtiles" extract https://build.protomaps.com/20261031.pmtiles "$nz.part" \
    --bbox=166.3,-47.4,178.7,-34.3 --maxzoom=14 --download-threads=4
  mv "$nz.part" "$nz"
fi
echo "$nz_sha256  $nz" | sha256sum --check --quiet

work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
python3 - "$script_root" "$work" "$sources" <<'PY'
import hashlib, json, os, pathlib, sys
root, work, sources = map(pathlib.Path, sys.argv[1:4])
config = json.loads((root / 'releases/dev-nz/osm.json').read_text())
config['input'] = str(sources / config['input'])
(work / 'osm.json').write_text(json.dumps(config))
for name in ('topo50', 'aerial'):
    config = json.loads((root / 'fixtures' / f'{name}.json').read_text())
    source = pathlib.Path(os.environ['BUSHLINE_FIXTURE_ROOT'], config['input'])
    assert hashlib.sha256(source.read_bytes()).hexdigest() == source.stem, 'Fixture SHA-256 mismatch'
    config['input'] = str(source)
    (work / f'{name}.json').write_text(json.dumps(config))
PY
cargo run --locked --release --manifest-path "$script_root/Cargo.toml" -- assemble \
  --release "${BUSHLINE_RELEASE:?Set BUSHLINE_RELEASE, e.g. 2026.11-nz1}" \
  --published "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  --config "$work/osm.json" --config "$work/topo50.json" --config "$work/aerial.json" "$@"
