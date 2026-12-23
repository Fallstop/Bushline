#!/bin/sh
# Rebuilds the SPIR-V the layer embeds; run after changing a shader here.
set -eu
cd "$(dirname "$0")"
for stage in vert frag; do
    glslangValidator -V --quiet -o "cell.$stage.spv" "cell.$stage"
done
