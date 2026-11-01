#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/../.."
export UV_PYTHON_DOWNLOADS=never OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1
if [ ! -f data/imagery-lab/work/prepared.json ]; then
  uv run --offline --no-sync --project tooling/maps python tooling/imagery-lab/prepare.py
fi
uv run --offline --no-sync --project tooling/maps python tooling/imagery-lab/run.py "$@"
uv run --offline --no-sync --project tooling/maps python tooling/imagery-lab/publish.py
uv run --offline --no-sync --project tooling/maps python tooling/imagery-lab/validate.py
