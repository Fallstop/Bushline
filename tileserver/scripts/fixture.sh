#!/usr/bin/env bash
set -euo pipefail
: "${BUSHLINE_FIXTURE_ROOT:?Set BUSHLINE_FIXTURE_ROOT to the main checkout containing data/}"
script_root="$(cd -- "$(dirname -- "$0")/.." && pwd)"
fixture_tmp="$(mktemp -d)"
trap 'rm -rf -- "$fixture_tmp"' EXIT
python3 - "$script_root" "$fixture_tmp" <<'PY'
import hashlib, json, os, pathlib, sys
for p in pathlib.Path(sys.argv[1], 'fixtures').glob('*.json'):
    config = json.loads(p.read_text())
    source = pathlib.Path(os.environ['BUSHLINE_FIXTURE_ROOT'], config['input'])
    assert hashlib.sha256(source.read_bytes()).hexdigest() == source.stem, 'Fixture SHA-256 mismatch'
    config['input'] = str(source)
    pathlib.Path(sys.argv[2], p.name).write_text(json.dumps(config))
PY
cargo run --locked --release --manifest-path "$script_root/Cargo.toml" -- assemble \
  --release "${BUSHLINE_FIXTURE_RELEASE:-2026.11-dev1}" \
  --published 2026-11-01T00:00:00Z \
  --config "$fixture_tmp/osm.json" --config "$fixture_tmp/topo50.json" --config "$fixture_tmp/aerial.json" "$@"
