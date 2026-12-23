#version 450
#include "project.glsl"

// Position and ink of a `topo.Corner`.
layout(location = 0) in uvec2 corner;

layout(location = 0) out vec2 out_uv;
layout(location = 1) flat out uint out_ink;
layout(location = 2) out vec2 out_local;

void main() {
    vec2 local = dequant(corner.x);
    uint ink = corner.y;
    vec4 pattern = view.patterns[min(max(ink >> 16u, 1u) - 1u, 31u)];
    gl_Position = position(to_clip(local));
    out_uv = pattern.xy + local * pattern.zw;
    out_ink = ink;
    out_local = local;
}
