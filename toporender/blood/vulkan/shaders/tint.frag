#version 450
#include "ink.glsl"

// Samples store paper brightness; ink coverage is what is missing from white.
layout(set = 1, binding = 0) uniform sampler2D tint;

layout(location = 0) in vec2 uv;
layout(location = 1) flat in uint ink;
layout(location = 2) in vec2 local;

void main() {
    float cover = 1.0 - texture(tint, uv).r;
    if (outside(local)) discard;
    plates((ink & 0xff00u) | 255u, cover);
}
