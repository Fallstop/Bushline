#version 450
#include "project.glsl"
#include "triangle.glsl"

// A `topo.Strip`: five points and the pen.
layout(location = 0) in uvec4 strip;
layout(location = 1) in uvec2 rest;

// Pixels from the first point of what is drawn here, along the line to its last point and across that.
layout(location = 0) out vec2 out_at;
layout(location = 1) out vec2 out_local;
layout(location = 2) flat out uint out_pen;
layout(location = 3) flat out float out_half_width;
// How long the link is in pixels, then a dashed one's paper mm at the start and its dash.
layout(location = 4) flat out vec3 out_link;

const uint BUTT_START = 1u << 11u;
const uint BUTT_END = 1u << 12u;
const uint DASHED = 1u << 15u;

void main() {
    uint points[5] = uint[5](strip.x, strip.y, strip.z, strip.w, rest.x);
    uint pen = rest.y;
#ifdef APART
    // Two triangles for each link, on four corners.
    int links = int((pen >> 13u) & 3u) + 1;
    int first = gl_VertexIndex >> 2;
    int corner = gl_VertexIndex & 3;
    if (first >= links) {
        gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    if (first > 0) pen &= ~BUTT_START;
    if (first + 1 < links) pen &= ~BUTT_END;
#else
    const int first = 0;
#endif
    vec2 half_plate = view.px.xy * 0.5;
    vec2 p0 = dequant(points[first]);
    vec2 clip0 = to_clip(p0);
    vec2 s0 = clip0 * half_plate;
    vec2 end = to_clip(dequant(points[first + 1])) * half_plate - s0;
    float len = length(end);
    vec2 dir = len > 1e-6 ? end / len : vec2(1.0, 0.0);
    vec2 normal = vec2(-dir.y, dir.x);
    float half_width = float(pen >> 16u) / 1000.0 * view.px.z * 0.5;
#ifdef APART
    // One pixel of margin for the anti-aliased edge.
    float reach = half_width + 1.0;
    vec2 at = vec2(mix(-reach, len + reach, float(corner & 1)), (float(corner >> 1) * 2.0 - 1.0) * reach);
#else
    // As in bend.vert, but 1.1 round the corner of a square end.
    float reach = half_width + ((pen & (BUTT_START | BUTT_END)) != 0u ? 1.11 : 0.9);
    vec2 at = triangle_corner(gl_VertexIndex, vec2(0.0), vec2(len, 0.0), reach);
#endif
    vec2 clip = (s0 + dir * at.x + normal * at.y) / half_plate;
    gl_Position = position(clip);
    out_local = to_local(p0, clip - clip0);
    out_at = at;
    out_pen = pen & 0xffffu;
    out_half_width = half_width;
    out_link = vec3(len, (pen & DASHED) != 0u ? vec2(uintBitsToFloat(points[2]), float(points[3])) : vec2(0.0));
}
