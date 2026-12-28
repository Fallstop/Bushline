#!/bin/sh
# Builds the map's browser module and its JavaScript into a folder:
#   sh web/build.sh [FOLDER]      (out/pkg)
set -eu
cd "$(dirname "$0")/.."
exec sh tools/browser-module.sh web topo_web "${1:-out/pkg}"
