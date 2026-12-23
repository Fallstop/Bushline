#version 450
#include "ink.glsl"
#include "stroke.glsl"

layout(location = 0) in vec2 at;
layout(location = 1) in vec2 local;
layout(location = 2) flat in uint pen;
layout(location = 3) flat in float half_width;
layout(location = 4) flat in vec3 link;

const uint BUTT_START = 1u << 11u;
const uint BUTT_END = 1u << 12u;
const uint DASHED = 1u << 15u;

// Coverage of the fragment by the "on" lengths of a dash pattern, `along` pixels down the line.
float dashed(vec4 dash, float along) {
    float period = dash.x + dash.y + dash.z + dash.w;
    float s = link.y + along / view.px.z;
    float m = s - floor(s / period) * period;
    // Signed distance (mm) into the nearest "on" length: the first, the second, or the first of the next period.
    float d1 = min(m, dash.x - m);
    float m2 = m - (dash.x + dash.y);
    float d2 = min(m2, dash.z - m2);
    float wrap = min(m - period, dash.x - (m - period));
    return clamp(max(max(d1, d2), wrap) * view.px.z + 0.5, 0.0, 1.0);
}

// Coverage by the link, cut square or dashed as the pen says.
float link_alpha() {
    vec2 past = vec2(-at.x, at.x - link.x);
    bvec2 square = bvec2((pen & BUTT_START) != 0u, (pen & BUTT_END) != 0u);
    // Within half a pixel of a square end and past it, the edge is across the line.
    bvec2 over = bvec2(square.x && past.x > -0.5, square.y && past.y > -0.5);
    float beyond = any(over) ? 0.0 : max(max(past.x, past.y), 0.0);
    vec2 cut = mix(vec2(1.0), clamp(0.5 - past, 0.0, 1.0), over);
    float alpha = stroke_alpha(half_width, length(vec2(beyond, at.y))) * min(cut.x, cut.y);
    if ((pen & DASHED) != 0u) alpha *= dashed(view.dashes[uint(link.z)], at.x);
    return alpha;
}

void main() {
    float alpha = link_alpha();
    if (alpha <= 0.0 || outside(local)) discard;
#ifdef ERASE
    erase(pen & 0x7ffu, alpha);
#else
    plates(pen & 0x7ffu, alpha);
#endif
}
