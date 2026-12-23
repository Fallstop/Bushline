#version 450
#include "ink.glsl"

layout(location = 2) in vec2 local;

// No ink. Alpha on the second target marks where the tile is drawn. Alpha on the first marks where any mark is
// printed, white knock-outs included, so it stays clear here.
void main() {
    if (outside(local)) discard;
    out_a = vec4(0.0);
    out_b = vec4(0.0, 0.0, 0.0, 1.0);
}
