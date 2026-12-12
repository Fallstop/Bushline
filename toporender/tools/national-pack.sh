#!/usr/bin/env bash
# Build a national pack (Topo50 by default, or Topo250) and publish it for
# the web app. Re-running after a crash resumes from the finished blocks.
# See "National pack" and "Topo250" in toporender/README.md.
#
#   tools/national-pack.sh [--product topo50|topo250] [--fresh] [--no-publish | --publish-only]
#
# Environment: TOPO_BUILD (work area), TOPO_PACKS (served directory),
# TOPO_JOBS (worker threads), TOPO_MEMORY_MAX (cgroup limit for the build),
# TOPO_SHEETS (comma-separated sheet codes instead of the product's default).
set -euo pipefail

here=$(cd "$(dirname "$0")/.." && pwd)
build=${TOPO_BUILD:-$HOME/.local/share/bushline/topo-build}
packs=${TOPO_PACKS:-$HOME/.local/share/bushline/topo-packs}
jobs=${TOPO_JOBS:-20}
memory_max=${TOPO_MEMORY_MAX:-30G}
product=topo50 fresh=0 publish=1 build_pack=1
while (($#)); do
  case $1 in
    --product) product=$2; shift ;;
    --fresh) fresh=1 ;;
    --no-publish) publish=0 ;;
    --publish-only) build_pack=0 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
  shift
done

# Per product: pack options, the pointer the web app reads, and the extra
# pointer fields (the ground metres per device pixel the style is drawn for).
case $product in
  topo50)
    options=(--all-sheets) pointer=current.json extra='{}' ;;
  topo250)
    # 32 km tiles: level 0 serves to 40 m per pixel, level 6 to 2,560. Sheet
    # 31 is on the Chatham Islands projection, so the islands are covered by
    # their NZTM extent (from tools/topo250-merge.py, 10 km added) instead.
    sheets=$(printf '250-%02d,' {1..30})
    options=(--sheets "${sheets%,}" --tile-size 32000 --levels 2,3,4,5,6 --extents 2398000,5013000,2507000,5136000 --whole-top-tiles)
    pointer=topo250.json extra='{"minUpp":20,"maxUpp":2560}' ;;
  *) echo "unknown product $product" >&2; exit 2 ;;
esac
if [[ -n ${TOPO_SHEETS:-} ]]; then options=(--sheets "$TOPO_SHEETS" "${options[@]:2}"); fi
pack=$build/$product.tpk summary=$build/$product.json work=$build/$product.work

mkdir -p "$build" "$packs"
exec 9>"$build/lock"
flock -n 9 || { echo "another national build is running" >&2; exit 1; }

if [[ $fresh == 1 ]]; then rm -rf "$work"; fi
cd "$here"
fonts=${TOPO_FONTS:-$(tools/fetch-fonts.sh)}
cargo build --release -p topo-cli
if [[ $build_pack == 1 ]]; then
  # A cgroup memory limit stops this build, not the rest of the machine, if
  # a region turns out denser than expected; the rerun resumes it.
  systemd-run --user --scope --quiet -p MemoryMax="$memory_max" -p CPUWeight=50 \
    nice -n 10 ./target/release/topo --product "$product" pack "${options[@]}" --jobs "$jobs" \
    -o "$pack" --work "$work" --summary "$summary"
fi
# Decode every tile once before anything is published.
./target/release/topo pack-info "$pack" >/dev/null
[[ $publish == 1 ]] || exit 0

sha=$(sha256sum "$pack" | cut -d' ' -f1)
name="nz-$product-$(date +%Y%m%d)-${sha:0:12}.tpk"
previous=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["url"].rsplit("/",1)[1])' "$packs/$pointer" 2>/dev/null || true)
if [[ ! -e "$packs/$name" ]]; then
  cp "$pack" "$packs/.$name.tmp"
  mv "$packs/.$name.tmp" "$packs/$name"
fi
python3 -I - "$summary" "$name" "$sha" "$(date -r "$pack" --iso-8601=seconds)" "$pack" "$extra" >"$packs/.$pointer.tmp" <<'EOF'
import hashlib, json, os, sys
s = json.load(open(sys.argv[1]))
if s["bytes"] != os.path.getsize(sys.argv[5]):
    sys.exit("the build summary does not describe this pack; rebuild it")
# The header's length (the pack's bytes 8 to 12), so a client's first request asks for exactly the header.
with open(sys.argv[5], "rb") as pack:
    head = int.from_bytes(pack.read(12)[8:], "little")
    if not 12 <= head <= min(s["bytes"], 8 << 20):
        sys.exit("invalid pack header length")
    pack.seek(0)
    index_sha = hashlib.sha256(pack.read(head)).hexdigest()
print(json.dumps({"schemaVersion": 1, "url": "/topo/" + sys.argv[2], "bytes": s["bytes"],
                  "headBytes": head, "headSha256": index_sha,
                  "sha256": sys.argv[3], "built": sys.argv[4], "sheets": s["sheets"], "extentNztm": s["extentNztm"],
                  "levels": s["levels"], **json.loads(sys.argv[6])}, separators=(",", ":")))
EOF
# The packs carry glyph outlines, and the Open Font License asks that its
# text and copyright line go with them.
install -m 644 "$fonts/LICENSE.OFL" "$packs/NIMBUS-SANS-OFL.txt"
mv "$packs/.$pointer.tmp" "$packs/$pointer"
rm "$pack"
echo "published /topo/$name in /topo/$pointer"

# Clients may still be reading the previous pack: delete it after a day,
# unless a pointer names it again by then. A marker per retired pack lets a
# later run finish the job if the timer is lost (a reboot drops it).
live() { grep -qsF -- "$1" "$packs"/*.json; }
mkdir -p "$build/retired"
while IFS= read -r marker; do
  live "$(basename "$marker")" || rm -f -- "$packs/$(basename "$marker")"
  rm -f -- "$marker"
done < <(find "$build/retired" -type f -mmin +1440)
if [[ -n $previous && $previous != "$name" && -e "$packs/$previous" ]]; then
  touch "$build/retired/$previous"
  systemd-run --user --quiet --on-active=24h --unit="topo-pack-retire-$(date +%s)" \
    sh -c 'cat "$2"/*.json | grep -qF "$1" || rm -f -- "$2/$1"' sh "$previous" "$packs" ||
    echo "warning: could not schedule deletion; the next run removes it after 24 h" >&2
  echo "scheduled $previous for deletion in 24 h"
fi
