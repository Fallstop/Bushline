#!/bin/sh
# Builds the site's WebAssembly modules into src/topo/pkg, both written in Blood
# (toporender/blood): the vector Topo renderer, and routing, which visitors load
# at their first plan. Needs node, clang 18 or newer and a wasm-ld no older than
# it. tooling/blood.sh brings the Blood compiler.
#
# BUSHLINE_TOPO=rust builds the renderer's Rust version instead
# (toporender/crates/topo-web) into src/topo/pkg-rust, which the site uses when
# it is built with the same setting. That takes Rust with the target
# wasm32-unknown-unknown, and wasm-bindgen-cli matching the wasm-bindgen crate
# version.
set -eu
here="$(cd "$(dirname "$0")/.." && pwd)"
root="$here/.."

rust_module() { # CRATE FOLDER
  name="$(echo "$1" | tr - _)"
  # Whole-program optimisation: a module 11% smaller, which downloads and compiles sooner.
  CARGO_PROFILE_RELEASE_DEBUG=0 CARGO_PROFILE_RELEASE_LTO=fat CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1 \
    cargo build --locked --release -p "$1" --lib --target wasm32-unknown-unknown
  wasm-bindgen --target web --no-typescript --remove-name-section --remove-producers-section --out-dir "$2" \
    "${CARGO_TARGET_DIR:-target}/wasm32-unknown-unknown/release/$name.wasm"
  if command -v wasm-opt >/dev/null; then
    wasm-opt -O3 --enable-bulk-memory --enable-nontrapping-float-to-int -o "$2/${name}_bg.wasm" "$2/${name}_bg.wasm"
  fi
}

renderer="${BUSHLINE_TOPO:-blood}"
cd "$root/toporender"
blood="$(sh "$root/tooling/blood.sh")"
PATH="$blood:$PATH" sh blood/net/web/build.sh "$here/src/topo/pkg"
case "$renderer" in
  rust) rust_module topo-web "$here/src/topo/pkg-rust" ;;
  blood) PATH="$blood:$PATH" sh blood/web/build.sh "$here/src/topo/pkg" ;;
  *) echo "BUSHLINE_TOPO is blood or rust, not $renderer" >&2; exit 1 ;;
esac
ls -l "$here"/src/topo/pkg*/*.wasm
