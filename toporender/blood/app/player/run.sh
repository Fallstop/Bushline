#!/bin/sh
# Builds the app's library and the player for this machine, then plays: run.sh [--cost] TOPO50.tpk TOPO250.tpk OUT. `blood` must
# be on the path. Vulkan's validation layer is the system's, or else the one that comes with Android's emulator.
set -eu
blood=$(cd "$(dirname "$0")/../.." && pwd)
(cd "$blood" && blood build app --release --lto full --emit cdylib -o out/libbushline_topo.so && blood build app.player.main --release -o out/player)
layers=${ANDROID_HOME:-$HOME/Android/Sdk}/emulator/lib64/vulkan/layers
if [ -z "${VK_ADD_LAYER_PATH:-}" ] && [ -d "$layers" ]; then export VK_ADD_LAYER_PATH="$layers"; fi
cost=
if [ "${1:-}" = --cost ]; then cost=--cost; shift; fi
exec "$blood/out/player" $cost "$blood/out/libbushline_topo.so" "$@"
