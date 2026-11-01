#!/usr/bin/env bash
# Builds and validates the bounded Anchorage aerial pack from the retained original LINZ COGs.
#   run.sh            rebuild pack, manifest and provenance, then validate and test
#   run.sh --restore  rebuild into scratch and install only if it matches the committed manifest
#   run.sh --check    validate and test the existing pack only
set -euo pipefail
cd "$(dirname "$0")/../.."
export UV_PYTHON_DOWNLOADS=never OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1
mkdir -p data/native-imagery/work
export TMPDIR="$PWD/data/native-imagery/work"
run() { uv run --offline --no-sync --project tooling/maps python "$@"; }
case "${1:-}" in
  --restore) run tooling/native-imagery/build.py --restore ;;
  --check) ;;
  "") run tooling/native-imagery/build.py ;;
  *) echo "usage: $0 [--restore|--check]" >&2; exit 2 ;;
esac
run tooling/native-imagery/validate.py
run -m unittest discover -s tooling/native-imagery -v
