#version 450
#include "project.glsl"

// A corner of a relief raster or of the paper under a tile, tile-local metres.
layout(location = 0) in vec2 local;
layout(location = 1) in vec2 uv;
layout(location = 2) in uint ink;

layout(location = 0) out vec2 out_uv;
layout(location = 1) flat out uint out_ink;
layout(location = 2) out vec2 out_local;

void main() {
    gl_Position = position(to_clip(local));
    out_uv = uv;
    out_ink = ink;
    out_local = local;
}
