#!/bin/sh
# Builds the walking network's browser module and its JavaScript into a folder:
#   sh net/web/build.sh [FOLDER]      (out/pkg-net)
set -eu
cd "$(dirname "$0")/../.."
exec sh tools/browser-module.sh net.web topo_net_web "${1:-out/pkg-net}"
