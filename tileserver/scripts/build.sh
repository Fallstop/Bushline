#!/bin/sh
# Builds the tile server for this machine and prints where the program is:
#   "$(tileserver/scripts/build.sh)" serve
# With `bench` it builds the tools that measure a tile server (tileserver/bench).
# The compiler and the packages are fetched first if they are not here yet.
set -eu
root=$(cd "$(dirname "$0")/../.." && pwd)
case "${1:-}" in
    "") entry=tiles.main name=bushline-tiles ;;
    bench) entry=tiles.bench.main name=tiles-bench ;;
    *) echo "usage: build.sh [bench]" >&2; exit 2 ;;
esac
PATH="$("$root/tooling/blood.sh"):$PATH"
out="$root/build/tileserver"
mkdir -p "$out"
cd "$root/tileserver"
blood pkg fetch >&2
# A server may be running from the file that is there.
blood build --release --frozen "$entry" -o "$out/$name.new" >&2
mv "$out/$name.new" "$out/$name"
echo "$out/$name"
