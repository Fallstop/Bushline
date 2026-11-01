#!/usr/bin/env bash
# Entry point for the coverage tools with the pinned maps environment (offline, no dependency changes).
set -euo pipefail
cd "$(dirname "$0")/.."
export UV_PYTHON_DOWNLOADS=never OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 GDAL_NUM_THREADS=1
tool="$1"; shift
exec uv run --offline --no-sync --project maps python "coverage/$tool.py" "$@"
