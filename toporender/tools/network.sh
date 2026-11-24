#!/usr/bin/env bash
# Build the national walking network (see NETWORK.md) and publish it for the
# apps, beside the Topo packs: an immutable file named by its content and a
# pointer, /topo/network.json, replaced by a rename.
#
#   tools/network.sh [--no-publish]
#
# Environment: TOPO_BUILD (work area), TOPO_PACKS (served directory),
# BUSHLINE_DOC_TRACKS (DOC's tracks; default: the newest snapshot under
# data/doc-national/out).
set -euo pipefail
cd "$(dirname "$0")/.."
build=${TOPO_BUILD:-$HOME/.local/share/bushline/topo-build}
packs=${TOPO_PACKS:-$HOME/.local/share/bushline/topo-packs}
publish=1
[[ ${1:-} == --no-publish ]] && publish=0
doc=${BUSHLINE_DOC_TRACKS:-$(ls -d ../data/doc-national/out/*/doc-tracks.geojson 2>/dev/null | sort | tail -1)}
[[ -n $doc && -e $doc ]] || { echo "no DOC tracks: set BUSHLINE_DOC_TRACKS (see docs/doc-national.md)" >&2; exit 1; }

cargo build --release -p topo-cli
mkdir -p "$build" "$packs"
net="$build/nz-network.tnk"
./target/release/topo network --doc "$doc" -o "$net"

# Before anything is published: every tile decodes, and a route that needs
# city streets, a park track and no motorway still comes out followed.
./target/release/topo net-info "$net"
check=$(./target/release/topo route --net "$net" --from=-36.8485,174.7622 --to=-36.9000,174.7830)
echo "$check" | head -1
km=$(echo "$check" | head -1 | cut -d' ' -f1)
if grep -qE 'straight:|motorway' <<<"$check" || ! python3 -I -c 'import sys; sys.exit(not 7 < float(sys.argv[1]) < 12)' "$km"; then
  echo "Sky Tower to One Tree Hill no longer routes as it should; not publishing" >&2
  exit 1
fi
[[ $publish == 1 ]] || exit 0

sha=$(sha256sum "$net" | cut -d' ' -f1)
name="nz-network-$(date +%Y%m%d)-${sha:0:12}.tnk"
pointer=network.json
previous=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["url"].rsplit("/",1)[1])' "$packs/$pointer" 2>/dev/null || true)
# The same bytes keep the name they were first published under.
same=$(python3 -I -c 'import json,sys; p=json.load(open(sys.argv[1])); print(p["url"].rsplit("/",1)[1] if p["sha256"]==sys.argv[2] else "")' "$packs/$pointer" "$sha" 2>/dev/null || true)
if [[ -n $same && -e "$packs/$same" ]]; then
  rm "$net"
  echo "unchanged: /topo/$same is already current"
  exit 0
fi
cp "$net" "$packs/.$name.tmp"
mv "$packs/.$name.tmp" "$packs/$name"
python3 -I - "$name" "$sha" "$net" >"$packs/.$pointer.tmp" <<'PY'
import json, os, sys
print(json.dumps({"schemaVersion": 1, "url": "/topo/" + sys.argv[1], "bytes": os.path.getsize(sys.argv[3]), "sha256": sys.argv[2]}, separators=(",", ":")))
PY
mv "$packs/.$pointer.tmp" "$packs/$pointer"
rm "$net"
echo "published /topo/$name in /topo/$pointer"

# Phones may still be reading the previous network: delete it after a day,
# unless a pointer names it again by then (the same markers as the packs').
if [[ -n $previous && $previous != "$name" && -e "$packs/$previous" ]]; then
  mkdir -p "$build/retired"
  touch "$build/retired/$previous"
  systemd-run --user --quiet --on-active=24h --unit="topo-network-retire-$(date +%s)" \
    sh -c 'cat "$2"/*.json | grep -qF "$1" || rm -f -- "$2/$1"' sh "$previous" "$packs" ||
    echo "warning: could not schedule deletion; the next pack publish removes it after 24 h" >&2
  echo "scheduled $previous for deletion in 24 h"
fi
