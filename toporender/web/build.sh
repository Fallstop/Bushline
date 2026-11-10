#!/bin/sh
# Builds the browser viewer into web/pkg. Needs the wasm32-unknown-unknown
# target and wasm-bindgen-cli matching the wasm-bindgen crate version.
set -eu
cd "$(dirname "$0")/.."
cargo build --release -p topo-app --lib --target wasm32-unknown-unknown
wasm-bindgen --target web --no-typescript --out-dir web/pkg target/wasm32-unknown-unknown/release/topo_app.wasm
ls -l web/pkg
