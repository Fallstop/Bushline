#!/bin/sh
# Builds the browser module and its JavaScript into a folder that stands in for wasm-bindgen's output:
#   sh web/build.sh [FOLDER]      (out/pkg)
# Needs blood, node, and clang and wasm-ld of LLVM 18 or newer. It takes the newest there are, Rust's wasm-ld too: with
# clang 22 the module is 1% smaller to download than with clang 20, and a tile takes 2% fewer instructions.
set -eu
cd "$(dirname "$0")/.."
pkg="${1:-out/pkg}"
mkdir -p out "$pkg"

# Everything the `extern service`s name comes from JavaScript. Any other missing symbol stays an error.
imports="$PWD/out/imports.txt"
sed -nE 's/^ *fn .* = "([a-z0-9_]+)";$/\1/p' web/*.blood | sort -u > "$imports"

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
linker="$(newest 99 wasm-ld $(seq -f wasm-ld-%g 18 40) "$(rustc --print target-libdir 2>/dev/null)/../bin/gcc-ld/wasm-ld")" ||
  { echo "Needs wasm-ld 18 or newer, from LLVM's lld" >&2; exit 1; }
# A linker cannot read what a newer clang writes.
cc="$(newest "$(major "$linker")" ${BLOOD_CC:-clang $(seq -f clang-%g 18 40)})" ||
  { echo "Needs clang 18 or newer, and no newer than $linker" >&2; exit 1; }
echo "clang $(major "$cc") and wasm-ld $(major "$linker")"
printf '#!/bin/sh\nexec "%s" "$@" --strip-all --allow-undefined-file="%s"\n' "$linker" "$imports" > out/wasm-ld.sh
chmod +x out/wasm-ld.sh

# With --lto full a tile takes 3% fewer instructions than with thin, and no small function of a hot loop stays a call
# because the compiler put it in another unit. An empty store, as what was built from it before can change the bytes.
rm -rf out/store
BLOOD_CC="$cc" BLOOD_WASM_LD="$PWD/out/wasm-ld.sh" blood --db out/store build web.module --release --lto full \
  --target wasm32-unknown-unknown --emit cdylib -o "$pkg/topo_web_bg.wasm"
cp -f web/js/*.js "$pkg/"

node -e '
const { readFileSync } = require("node:fs"), { join } = require("node:path"), z = require("node:zlib");
for (const name of process.argv.slice(2)) {
  const raw = readFileSync(join(process.argv[1], name));
  const small = z.brotliCompressSync(raw, { params: { [z.constants.BROTLI_PARAM_QUALITY]: 11, [z.constants.BROTLI_PARAM_SIZE_HINT]: raw.length } });
  console.log(`${name}: ${raw.length} bytes, ${small.length} with Brotli 11`);
}' "$pkg" topo_web_bg.wasm $(cd web/js && ls)
