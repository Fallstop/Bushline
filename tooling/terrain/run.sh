#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p data/anchorage-terrain/{raw,work,objects}
export UV_PYTHON_DOWNLOADS=never
export TERRAIN_OFFLINE=1
if [[ "${1:-}" == '--acquire' ]]; then
  export TERRAIN_OFFLINE=0
elif [[ -n "${1:-}" ]]; then
  echo 'Usage: tooling/terrain/run.sh [--acquire]' >&2
  exit 2
fi
run() { uv run --offline --no-sync --project tooling/maps python "$@"; }
run tooling/terrain/toolchain.py
run tooling/terrain/inputs.py
# All subsequent reads must replay pinned local cache, including COG range requests.
export TERRAIN_OFFLINE=1
run tooling/terrain/acquire.py
run tooling/terrain/verify_geoid.py
run tooling/terrain/grids.py
run tooling/terrain/imagery.py
run tooling/terrain/pack.py
run -m unittest discover -s tooling/terrain -v
