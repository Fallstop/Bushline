#!/usr/bin/env bash
# Restore the pinned Anchorage fixture objects from the private GitHub release, then verify
# each against the committed manifest. Needs `gh` (contents:read) and `uv`.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
tag="data-anchorage-2026.11.01.1"
manifest="$root/data/anchorage/manifest.json"
dest="$root/data/anchorage/objects"
mkdir -p "$dest"

gh release download "$tag" --repo Fallstop/Bushline --dir "$dest" --pattern '[0-9a-f]*.*' --skip-existing

# --skip-existing is not validation: check every manifest entry's size and hash.
uv run --no-project python -I - "$manifest" "$root" <<'PY'
import hashlib, json, pathlib, sys
manifest, root = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
bad = 0
for c in json.loads(manifest.read_text())["components"]:
    p = root / c["localPath"]
    if not p.is_file():
        print(f"MISSING {c['id']}: {p}"); bad += 1; continue
    data = p.read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    ok = len(data) == c["bytes"] and sha == c["sha256"]
    print(f"{'OK ' if ok else 'BAD'} {c['id']:<18} {len(data):>9} B  {sha[:16]}…")
    bad += not ok
sys.exit(1 if bad else 0)
PY
