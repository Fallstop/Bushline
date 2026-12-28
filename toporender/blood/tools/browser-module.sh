#!/bin/sh
# Builds a browser module and copies its JavaScript, into a folder. `web/build.sh` and `net/web/build.sh` call it, here:
#   sh tools/browser-module.sh PACKAGE NAME FOLDER      (web topo_web out/pkg)
# Needs blood, node, and clang and wasm-ld of LLVM 18 or newer. It takes the newest there are, or those that BLOOD_CC and
# BLOOD_WASM_LD name: with clang 22 the map's module is 1% smaller to download than with clang 20, and a tile takes 2% fewer
# instructions.
set -eu
from="$(echo "$1" | tr . /)" module="$1.module" name="$2" pkg="$3"
work="$PWD/out/$name"
# The store too: what was built from it before can change the bytes.
rm -rf "$work"
mkdir -p "$work" "$pkg"

# Everything the `extern service`s name comes from JavaScript. Any other missing symbol stays an error.
sed -nE 's/^ *fn .* = "([a-z0-9_]+)";?$/\1/p' "$from"/*.blood | sort -u > "$work/imports.txt"

# The LLVM version of a command: 23 for 23.1.7.
major() { "$1" --version 2>/dev/null | sed -nE '1s/^.*(LLD|clang version) ([0-9]+)\..*$/\2/p'; }
# The newest of some commands that is of LLVM 18 to a given version.
newest() {
  most="$1" best=17 found=; shift
  for tool; do
    has="$(major "$tool")"
    if [ "${has:-0}" -gt "$best" ] && [ "$has" -le "$most" ]; then best="$has" found="$tool"; fi
  done
  [ -n "$found" ] && command -v "$found"
}
linker="$(newest 99 ${BLOOD_WASM_LD:-wasm-ld $(seq -f wasm-ld-%g 18 40)})" ||
  { echo "Needs wasm-ld 18 or newer, which comes with LLVM's linker lld" >&2; exit 1; }
# A linker cannot read what a newer clang writes.
cc="$(newest "$(major "$linker")" ${BLOOD_CC:-clang $(seq -f clang-%g 18 40)})" ||
  { echo "Needs clang 18 or newer, and no newer than $linker" >&2; exit 1; }
echo "clang $(major "$cc") and wasm-ld $(major "$linker")"
# The compiler reads the packages of the whole workspace, whatever it builds. Those that are there already are only checked.
blood pkg fetch
printf '#!/bin/sh\nexec "%s" "$@" --strip-all --allow-undefined-file="%s"\n' "$linker" "$work/imports.txt" > "$work/wasm-ld.sh"
chmod +x "$work/wasm-ld.sh"

# With --lto full no small function of a hot loop stays a call because the compiler put it in another unit: a tile takes 3%
# fewer instructions than with thin, and a long route 4% fewer than with none, in a module 2% smaller.
BLOOD_CC="$cc" BLOOD_WASM_LD="$work/wasm-ld.sh" blood --db "$work/store" build "$module" --release --lto full \
  --target wasm32-unknown-unknown --emit cdylib -o "$pkg/${name}_bg.wasm"
cp -f "$from"/js/*.js "$pkg/"

node -e '
const { readFileSync } = require("node:fs"), { join } = require("node:path"), z = require("node:zlib");
for (const name of process.argv.slice(2)) {
  const raw = readFileSync(join(process.argv[1], name));
  const small = z.brotliCompressSync(raw, { params: { [z.constants.BROTLI_PARAM_QUALITY]: 11, [z.constants.BROTLI_PARAM_SIZE_HINT]: raw.length } });
  console.log(`${name}: ${raw.length} bytes, ${small.length} with Brotli 11`);
}' "$pkg" "${name}_bg.wasm" $(cd "$from/js" && ls)
