#!/bin/sh
# Builds the vector Topo renderer (toporender/crates/topo-web) to WebAssembly
# into src/topo/pkg. Needs the wasm32-unknown-unknown target and
# wasm-bindgen-cli matching the wasm-bindgen crate version.
set -eu
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here/../toporender"
# Whole-program optimisation: a module 11% smaller, which downloads and compiles sooner.
CARGO_PROFILE_RELEASE_DEBUG=0 CARGO_PROFILE_RELEASE_LTO=fat CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1 cargo build --release -p topo-web --lib --target wasm32-unknown-unknown
wasm-bindgen --target web --no-typescript --remove-name-section --remove-producers-section --out-dir "$here/src/topo/pkg" target/wasm32-unknown-unknown/release/topo_web.wasm
if command -v wasm-opt >/dev/null; then
  wasm-opt -O3 --enable-bulk-memory --enable-nontrapping-float-to-int -o "$here/src/topo/pkg/topo_web_bg.wasm" "$here/src/topo/pkg/topo_web_bg.wasm"
fi
ls -l "$here/src/topo/pkg"
