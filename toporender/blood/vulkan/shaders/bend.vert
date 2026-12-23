#version 450
#include "project.glsl"
#include "triangle.glsl"

// A `topo.Bend`: three points and the pen.
layout(location = 0) in uvec4 bend;

// Where the first point is in the target's pixels: the fragment's own place then says how far it is from there.
layout(location = 0) flat out vec2 out_origin;
layout(location = 1) out vec2 out_local;
layout(location = 2) flat out uint out_pen;
layout(location = 3) flat out float out_half_width;
// Pixels from the first point to the others.
layout(location = 4) flat out vec2 out_ends[2];

void main() {
    vec2 half_plate = view.px.xy * 0.5;
    vec2 p0 = dequant(bend.x);
    vec2 clip0 = to_clip(p0);
    vec2 s0 = clip0 * half_plate;
    vec2 middle = to_clip(dequant(bend.y)) * half_plate - s0;
    vec2 end = to_clip(dequant(bend.z)) * half_plate - s0;
    float len = length(end);
    vec2 dir = len > 1e-6 ? end / len : vec2(1.0, 0.0);
    vec2 normal = vec2(-dir.y, dir.x);
    vec2 bulge = vec2(dot(middle, dir), dot(middle, normal));
    float half_width = float(bend.w >> 16u) / 1000.0 * view.px.z * 0.5;
    // Every sample of a pixel with enough coverage to show is this near: half a pixel of soft edge and 0.4 to the farthest
    // sample.
    float reach = half_width + 0.9;
    vec2 at = triangle_corner(gl_VertexIndex, min(vec2(0.0), bulge), max(vec2(len, 0.0), bulge), reach);
    vec2 clip = (s0 + dir * at.x + normal * at.y) / half_plate;
    gl_Position = position(clip);
    out_local = to_local(p0, clip - clip0);
    out_origin = half_plate + vec2(s0.x, -s0.y);
    out_pen = bend.w & 0x7ffu;
    out_half_width = half_width;
    out_ends = vec2[2](middle, end);
}
