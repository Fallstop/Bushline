#!/bin/sh
# Builds the map maker, written in Blood (../blood), into out/bin:
#   topo        packs, the walking network, pictures and what compares them with LINZ's
#   topo-watch  the Pebble watch's map
# Usage: tools/build.sh [topo|topo-watch]...   (both by default)
# Needs clang, and the development files of libzstd and the Vulkan loader. A program that is newer than its source is
# left alone; TOPO_REBUILD=1 builds it all the same, as after an update of clang.
set -eu
cd "$(dirname "$0")/../blood"
[ $# -gt 0 ] || set -- topo topo-watch
PATH="$(../../tooling/blood.sh):$PATH"
# The compiler reads the packages of the whole workspace, whatever it builds. Those that are there already are only checked.
blood pkg fetch
out=../out/bin
mkdir -p "$out"
part=$(mktemp -d "$out/part.XXXXXX")
trap 'rm -rf "$part"' EXIT
for program; do
    case "$program" in
        topo) package=tool ;;
        topo-watch) package=watchbuild ;;
        *) echo "usage: tools/build.sh [topo|topo-watch]..." >&2; exit 2 ;;
    esac
    if [ -z "${TOPO_REBUILD:-}" ] && [ -x "$out/$program" ] && [ -z "$(find . -newer "$out/$program" -print -quit)" ]; then
        continue
    fi
    # An empty store, as what an edited tree's store holds can change the code that is made, and a build of a pack goes on
    # only with the program that began it. Its own, as two builds in one store stop each other.
    touch "$part/begun"
    blood --db "$part/store" build "$package" --release --lto full -o "$part/$program"
    rm -rf "$part/store"
    # What was edited meanwhile is not in it.
    touch -r "$part/begun" "$part/$program"
    mv -f "$part/$program" "$out/$program"
done
