#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export UV_PYTHON_DOWNLOADS=never
export TMPDIR="$PWD/data/abel-tasman-avif/work"
export OMP_NUM_THREADS=1
export OPENBLAS_NUM_THREADS=1
run() { uv run --offline --no-sync --project tooling/maps python "$@"; }
if [[ ${1:-} == --acquire ]]; then
  run tooling/avif-benchmark/download.py
fi
run tooling/avif-benchmark/pilot.py
run -m unittest discover -s tooling/avif-benchmark -v
run tooling/avif-benchmark/encode.py
run tooling/avif-benchmark/validate.py
run tooling/avif-benchmark/pairs.py
run tooling/avif-benchmark/summarize.py
