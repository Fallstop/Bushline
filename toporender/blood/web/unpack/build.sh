#!/bin/sh
# Builds the zstd decoder's browser module and its JavaScript into a folder:
#   sh web/unpack/build.sh [FOLDER]      (out/pkg-unpack)
set -eu
cd "$(dirname "$0")/../.."
exec sh tools/browser-module.sh web.unpack topo_unpack "${1:-out/pkg-unpack}"
