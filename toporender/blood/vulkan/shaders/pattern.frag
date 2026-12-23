#version 450
#include "ink.glsl"

// Layer 2i holds plates 0-2 of pattern i and layer 2i+1 plates 3-5, premultiplied, the marks' coverage in alpha.
layout(set = 1, binding = 0) uniform sampler2DArray patterns;

layout(location = 0) in vec2 uv;
layout(location = 1) flat in uint ink;
layout(location = 2) in vec2 local;

void main() {
    float layer = float((max(ink >> 16u, 1u) - 1u) * 2u);
    out_a = texture(patterns, vec3(uv, layer));
    out_b = texture(patterns, vec3(uv, layer + 1.0));
    if (outside(local)) discard;
}
