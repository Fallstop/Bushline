#!/bin/sh
# Builds the browser module and its JavaScript into a folder:
#   sh net/web/build.sh [FOLDER]      (out/pkg-net)
# Needs blood, node, clang 20 or newer, and wasm-ld 23 or newer: one on the PATH, or else the one that comes with Rust.
set -eu
cd "$(dirname "$0")/../.."
pkg="${1:-out/pkg-net}"
mkdir -p out "$pkg"

# Everything the `extern service` names comes from JavaScript. Any other missing symbol stays an error.
imports="$PWD/out/net-imports.txt"
sed -nE 's/^ *fn .* = "([a-z0-9_]+)";$/\1/p' net/web/*.blood | sort -u > "$imports"

# The first of some commands that is of a major version or newer.
least() {
  least="$1"; shift
  for tool; do
    major="$("$tool" --version 2>/dev/null | sed -nE '1s/^.*(LLD|clang version) ([0-9]+)\..*$/\2/p')"
    if [ "${major:-0}" -ge "$least" ]; then command -v "$tool"; return; fi
  done
  return 1
}
# Older ones cannot read what Blood writes for WebAssembly.
cc="$(least 20 ${BLOOD_CC:-clang clang-23 clang-22 clang-21 clang-20})" || { echo "Needs clang 20 or newer" >&2; exit 1; }
linker="$(least 23 wasm-ld wasm-ld-23 "$(rustc --print target-libdir 2>/dev/null)/../bin/gcc-ld/wasm-ld")" ||
  { echo "Needs wasm-ld 23 or newer, from LLVM's lld or Rust 1.100 or newer" >&2; exit 1; }
printf '#!/bin/sh\nexec "%s" "$@" --strip-all --allow-undefined-file="%s"\n' "$linker" "$imports" > out/net-wasm-ld.sh
chmod +x out/net-wasm-ld.sh

# How Blood splits its work, and with that every byte of the module, depends on what the store was used for before. An
# empty one gives the same module each time, and takes only seconds.
rm -rf out/net-store
BLOOD_CC="$cc" BLOOD_WASM_LD="$PWD/out/net-wasm-ld.sh" blood --db out/net-store build net.web.module --release \
  --target wasm32-unknown-unknown --emit cdylib -o "$pkg/topo_net_web_bg.wasm"
cp -f net/web/js/*.js "$pkg/"

node -e '
const { readFileSync } = require("node:fs"), { join } = require("node:path"), z = require("node:zlib");
for (const name of process.argv.slice(2)) {
  const raw = readFileSync(join(process.argv[1], name));
  const small = z.brotliCompressSync(raw, { params: { [z.constants.BROTLI_PARAM_QUALITY]: 11, [z.constants.BROTLI_PARAM_SIZE_HINT]: raw.length } });
  console.log(`${name}: ${raw.length} bytes, ${small.length} with Brotli 11`);
}' "$pkg" topo_net_web_bg.wasm $(cd net/web/js && ls)
