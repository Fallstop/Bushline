#!/usr/bin/env bash
# Build what the Pebble apps read (pebble/docs/formats.md) and publish it beside
# the Topo packs: the map, the heights and the walks, each an immutable file
# named by its content, and a pointer to the first two, /topo/watch.json, replaced
# by a rename. It also puts the new places.json, which names the walks, into
# pebble/app/phone: new walks come with the next build of the app.
#
#   tools/watch.sh [--no-publish]
#
# The whole country takes some 10 minutes. Environment: TOPO_BUILD (work area),
# TOPO_PACKS (served directory), WATCH_THREADS (default: half the processors).
set -euo pipefail
cd "$(dirname "$0")/.."
build=${TOPO_BUILD:-$HOME/.local/share/bushline/topo-build}/watch
packs=${TOPO_PACKS:-$HOME/.local/share/bushline/topo-packs}
threads=${WATCH_THREADS:-$(($(nproc) / 2))}
publish=1
[[ ${1:-} == --no-publish ]] && publish=0
python() { uv run --project ../tooling/maps --locked python "$@"; }

mkdir -p "$build" "$packs"
work=$(mktemp -d "$build/work.XXXXXX")
trap 'rm -rf "$work"' EXIT

mkdir "$work/places" "$work/heights"
python ../tooling/maps/watch_places.py "$work/places" --workers "$threads" >"$work/places.log"
python ../tooling/maps/watch_heights.py "$work/heights" >"$work/heights.log"
cargo build --release -p topo-watch
RAYON_NUM_THREADS=$threads nice ./target/release/topo-watch build \
  --date "$(date +%F)" --places "$work/places/places.json" -o "$work/map.tpk"

# Before anything is published: the files are whole, and hold what they should.
python - "$work" <<'PY' >"$work/watch.json"
import hashlib, json, pathlib, shutil, struct, sys
sys.path.insert(0, "../tooling/maps")
import gridpack

work = pathlib.Path(sys.argv[1])
one = lambda pattern: next(work.glob(pattern))
def entry(path, name=None):
    sha = hashlib.file_digest(path.open("rb"), "sha256").hexdigest()
    if name:
        path = path.rename(work / f"{name}-{sha[:12]}.tpk")
    out = {"url": "/topo/" + path.name, "bytes": path.stat().st_size, "sha256": sha}
    with path.open("rb") as f:
        head = f.read(16)
    if head[:8] == b"BUSHGRID":
        out["headBytes"] = struct.unpack_from("<I", head, 12)[0]
    return out

pack = gridpack.GridPack(work / "map.tpk")
built = pack.info["built"].replace("-", "")
# Routeburn Falls Hut, at every level.
e, n = 1219832, 5036269
for metres in (4, 8, 16, 32, 64, 128, 256, 512):
    if len(pack.block(metres, e // metres >> 9, (8192000 - n) // metres >> 9)) < 100:
        raise SystemExit(f"no map at {metres} m: not publishing")
places = json.loads((work / "places/places.json").read_text())
walks = entry(one("places/*.tpk"))
if "/topo/" + places["walksFile"] != walks["url"] or len(places["walks"]) < 1300 or len(places["stays"]) < 1500:
    raise SystemExit("the places are not whole: not publishing")
print(json.dumps({"schemaVersion": 1, "map": entry(work / "map.tpk", f"nz-watch-map-{built}"),
                  "heights": entry(one("heights/*.tpk"))}, separators=(",", ":")))
PY
cat "$work/watch.json"
[[ $publish == 1 ]] || { mv "$work"/*.tpk "$work"/*/*.tpk "$work/places/places.json" "$work/watch.json" "$build/"; exit 0; }

# Every version of the walks stays: apps out there name them.
previous=$(grep -o 'nz-watch-[^"]*\.tpk' "$packs/watch.json" 2>/dev/null || true)
for file in "$work"/*.tpk "$work"/*/*.tpk; do
  name=$(basename "$file")
  [[ -e "$packs/$name" ]] && continue
  mv "$file" "$packs/.$name.tmp"
  mv "$packs/.$name.tmp" "$packs/$name"
done
cp "$work/watch.json" "$packs/.watch.json.tmp"
mv "$packs/.watch.json.tmp" "$packs/watch.json"
cp "$work/places/places.json" ../pebble/app/phone/places.json
echo "published /topo/watch.json"

# A phone asks for the pointer once a day, so the files it named stay for three.
for name in $previous; do
  grep -qF "$name" "$packs/watch.json" && continue
  systemd-run --user --quiet --on-active=72h --unit="topo-watch-retire-${name%.tpk}" \
    sh -c 'grep -qF "$1" "$2/watch.json" || rm -f -- "$2/$1"' sh "$name" "$packs" ||
    echo "warning: could not schedule deletion of $name" >&2
done
