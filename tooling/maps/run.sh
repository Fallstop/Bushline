#!/usr/bin/env bash
set -euo pipefail
export UV_PYTHON_DOWNLOADS=never
cd "$(dirname "$0")/../.."
uv run --no-project --python 3.12 python tooling/maps/prepare.py
uv sync --project tooling/maps --locked
for step in bootstrap vector topo doc pack; do
  uv run --project tooling/maps --locked python "tooling/maps/$step.py"
done
uv run --project tooling/maps --locked python -m unittest discover -s tooling/maps -v
