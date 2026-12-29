#!/usr/bin/env bash
# Build what the Pebble apps read (pebble/docs/formats.md) and publish it beside
# the Topo packs: the map, its base for the phone app, the heights and the walks,
# each an immutable file named by its content, and a pointer to the first three,
# /topo/watch.json, replaced by a rename. It also puts the new places.json, which
# names the walks, into pebble/app/phone: new walks come with the next build of
# the app.
#
#   tools/watch.sh [--base] [--no-publish]
#
# --base draws nothing: it makes the base again from the map that is published,
# and names it in watch.json beside what is there. That takes seconds.
#
# The whole country takes about 3 minutes and, with 12 workers, 8 GB of memory.
# Environment: TOPO_BUILD (work area), TOPO_PACKS (served directory),
# WATCH_THREADS (default: half the processors; the heights take 8 besides).
set -euo pipefail
cd "$(dirname "$0")/.."
build=${TOPO_BUILD:-$HOME/.local/share/bushline/topo-build}/watch
packs=${TOPO_PACKS:-$HOME/.local/share/bushline/topo-packs}
threads=${WATCH_THREADS:-$(($(nproc) / 2))}
publish=1 draw=1
for option; do
  case $option in
    --no-publish) publish=0 ;;
    --base) draw=0 ;;
    *) echo "usage: tools/watch.sh [--base] [--no-publish]" >&2; exit 2 ;;
  esac
done
shopt -s nullglob
python() { uv run --project ../tooling/maps --locked python "$@"; }

mkdir -p "$build" "$packs"
work=$(mktemp -d "$build/work.XXXXXX")
# The heights may still be at work when something else fails.
trap 'wait; rm -rf "$work"' EXIT

tools/build.sh topo-watch
if [[ $draw == 1 ]]; then
  mkdir "$work/places" "$work/heights"
  # Nothing else needs the heights, and they take about as long as all the rest.
  python ../tooling/maps/watch_heights.py "$work/heights" >"$work/heights.log" &
  heights=$!
  python ../tooling/maps/watch_places.py "$work/places" --workers "$threads" >"$work/places.log"
  map=$work/map.tpk
  BLOOD_THREADS=$threads nice ./out/bin/topo-watch build \
    --date "$(date +%F)" --places "$work/places/places.json" -o "$map"
  wait "$heights"
else
  map=$packs/$(grep -o 'nz-watch-map-[^"]*\.tpk' "$packs/watch.json")
fi
./out/bin/topo-watch base "$map" -o "$work/base.tpk"

# Before anything is published: the files are whole, and hold what they should.
python ../tooling/maps/watch_base.py "$map" "$work/base.tpk"
python - "$work" "$packs/watch.json" "$draw" <<'PY' >"$work/watch.json"
import hashlib, json, pathlib, shutil, struct, sys
sys.path.insert(0, "../tooling/maps")
import gridpack

work = pathlib.Path(sys.argv[1])
one = lambda pattern: next(work.glob(pattern))
def entry(path, kind=None):
    sha = hashlib.file_digest(path.open("rb"), "sha256").hexdigest()
    if kind:
        built = gridpack.GridPack(path).info["built"].replace("-", "")
        path = path.rename(work / f"nz-watch-{kind}-{built}-{sha[:12]}.tpk")
    out = {"url": "/topo/" + path.name, "bytes": path.stat().st_size, "sha256": sha}
    with path.open("rb") as f:
        head = f.read(16)
    if head[:8] == b"BUSHGRID":
        out["headBytes"] = struct.unpack_from("<I", head, 12)[0]
    return out

base = {"base": entry(work / "base.tpk", "base")}
if sys.argv[3] == "0":
    print(json.dumps(json.loads(pathlib.Path(sys.argv[2]).read_text()) | base, separators=(",", ":")))
    raise SystemExit
pack = gridpack.GridPack(work / "map.tpk")
# Routeburn Falls Hut, at every level.
e, n = 1219832, 5036269
for metres in (4, 8, 16, 32, 64, 128, 256, 512):
    if len(pack.block(metres, e // metres >> 9, (8192000 - n) // metres >> 9)) < 100:
        raise SystemExit(f"no map at {metres} m: not publishing")
places = json.loads((work / "places/places.json").read_text())
walks = entry(one("places/*.tpk"))
if "/topo/" + places["walksFile"] != walks["url"] or len(places["walks"]) < 1300 or len(places["stays"]) < 1500:
    raise SystemExit("the places are not whole: not publishing")
print(json.dumps({"schemaVersion": 1, "map": entry(work / "map.tpk", "map"),
                  "heights": entry(one("heights/*.tpk"))} | base, separators=(",", ":")))
PY
cat "$work/watch.json"
[[ $publish == 1 ]] || { mv "$work"/*.tpk "$work"/*/*.tpk "$work"/*/places.json "$work/watch.json" "$build/"; exit 0; }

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
[[ $draw == 0 ]] || cp "$work/places/places.json" ../pebble/app/phone/places.json
echo "published /topo/watch.json"

# A phone asks for the pointer once a day, so the files it named stay for three.
for name in $previous; do
  grep -qF "$name" "$packs/watch.json" && continue
  systemd-run --user --quiet --on-active=72h --unit="topo-watch-retire-${name%.tpk}" \
    sh -c 'grep -qF "$1" "$2/watch.json" || rm -f -- "$2/$1"' sh "$name" "$packs" ||
    echo "warning: could not schedule deletion of $name" >&2
done
