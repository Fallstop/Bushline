#!/usr/bin/env bash
# Build the national Topo50 pack from every raster sheet and publish it for
# the web app. Re-running after a crash resumes from the finished blocks.
# See "National pack" in toporender/README.md.
#
#   tools/national-pack.sh [--fresh] [--no-publish | --publish-only]
#
# Environment: TOPO_BUILD (work area), TOPO_PACKS (served directory),
# TOPO_JOBS (worker threads), TOPO_MEMORY_MAX (cgroup limit for the build),
# TOPO_SHEETS (comma-separated sheet codes instead of the whole country).
set -euo pipefail

here=$(cd "$(dirname "$0")/.." && pwd)
build=${TOPO_BUILD:-$HOME/.local/share/bushline/topo-build}
packs=${TOPO_PACKS:-$HOME/.local/share/bushline/topo-packs}
jobs=${TOPO_JOBS:-20}
memory_max=${TOPO_MEMORY_MAX:-30G}
fresh=0 publish=1 build_pack=1
for arg in "$@"; do
  case $arg in
    --fresh) fresh=1 ;;
    --no-publish) publish=0 ;;
    --publish-only) build_pack=0 ;;
    *) echo "unknown option $arg" >&2; exit 2 ;;
  esac
done

mkdir -p "$build" "$packs"
exec 9>"$build/lock"
flock -n 9 || { echo "another national build is running" >&2; exit 1; }

if [[ $fresh == 1 ]]; then rm -rf "$build/nz.work"; fi
target=(--all-sheets)
if [[ -n ${TOPO_SHEETS:-} ]]; then target=(--sheets "$TOPO_SHEETS"); fi
cd "$here"
cargo build --release -p topo-cli
if [[ $build_pack == 1 ]]; then
  # A cgroup memory limit stops this build, not the rest of the machine, if
  # a region turns out denser than expected; the rerun resumes it.
  systemd-run --user --scope --quiet -p MemoryMax="$memory_max" -p CPUWeight=50 \
    nice -n 10 ./target/release/topo pack "${target[@]}" --jobs "$jobs" \
    -o "$build/nz.tpk" --work "$build/nz.work" --summary "$build/nz.json"
fi
# Decode every tile once before anything is published.
./target/release/topo pack-info "$build/nz.tpk" >/dev/null
[[ $publish == 1 ]] || exit 0

sha=$(sha256sum "$build/nz.tpk" | cut -d' ' -f1)
name="nz-topo50-$(date +%Y%m%d)-${sha:0:12}.tpk"
previous=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["url"].rsplit("/",1)[1])' "$packs/current.json" 2>/dev/null || true)
if [[ ! -e "$packs/$name" ]]; then
  cp "$build/nz.tpk" "$packs/.$name.tmp"
  mv "$packs/.$name.tmp" "$packs/$name"
fi
python3 -I - "$build/nz.json" "$name" "$sha" "$(date -r "$build/nz.tpk" --iso-8601=seconds)" "$build/nz.tpk" >"$packs/.current.json.tmp" <<'EOF'
import json, os, sys
s = json.load(open(sys.argv[1]))
if s["bytes"] != os.path.getsize(sys.argv[5]):
    sys.exit("the build summary does not describe this pack; rebuild it")
print(json.dumps({"schemaVersion": 1, "url": "/topo/" + sys.argv[2], "bytes": s["bytes"], "sha256": sys.argv[3],
                  "built": sys.argv[4], "sheets": s["sheets"], "extentNztm": s["extentNztm"], "levels": s["levels"]},
                 separators=(",", ":")))
EOF
mv "$packs/.current.json.tmp" "$packs/current.json"
rm "$build/nz.tpk"
echo "published /topo/$name"

# Clients may still be reading the previous pack: delete it after a day,
# unless it has become current again by then. A marker per retired pack lets
# a later run finish the job if the timer is lost (a reboot drops it).
retire() { grep -qF "$1" "$packs/current.json" || rm -f -- "$packs/$1"; }
mkdir -p "$build/retired"
while IFS= read -r marker; do
  retire "$(basename "$marker")"
  rm -f -- "$marker"
done < <(find "$build/retired" -type f -mmin +1440)
if [[ -n $previous && $previous != "$name" && -e "$packs/$previous" ]]; then
  touch "$build/retired/$previous"
  systemd-run --user --quiet --on-active=24h --unit="topo-pack-retire-$(date +%s)" \
    sh -c 'grep -qF "$1" "$2" || rm -f -- "$3"' sh "$previous" "$packs/current.json" "$packs/$previous" ||
    echo "warning: could not schedule deletion; the next run removes it after 24 h" >&2
  echo "scheduled $previous for deletion in 24 h"
fi
