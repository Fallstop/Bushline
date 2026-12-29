#!/bin/sh
# Builds the site's WebAssembly modules into src/topo/pkg, all written in Blood
# (toporender/blood): the vector Topo renderer, routing, which visitors load at
# their first plan, and the zstd decoder for DOC's data and the place names.
# Needs node, and clang and wasm-ld of LLVM 18 or newer.
# tooling/blood.sh brings the Blood compiler.
set -eu
here="$(cd "$(dirname "$0")/.." && pwd)"
root="$here/.."
blood="$(sh "$root/tooling/blood.sh")"
for module in net/web web/unpack web; do
  PATH="$blood:$PATH" sh "$root/toporender/blood/$module/build.sh" "$here/src/topo/pkg"
done
ls -l "$here"/src/topo/pkg/*.wasm
