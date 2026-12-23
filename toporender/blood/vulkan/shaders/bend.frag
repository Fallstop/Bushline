#version 450
#include "ink.glsl"
#include "stroke.glsl"

layout(location = 0) flat in vec2 origin;
layout(location = 1) in vec2 local;
layout(location = 2) flat in uint ink;
layout(location = 3) flat in float half_width;
layout(location = 4) flat in vec2 ends[2];

// The square of how far `v` lies from the link along `along`.
float far2(vec2 v, vec2 along) {
    v -= along * clamp(dot(v, along) / max(dot(along, along), 1e-12), 0.0, 1.0);
    return dot(v, v);
}

// Distance to a link gives round joins and caps, and the nearer link covers the most.
void main() {
    // Up on the target is down in clip space.
    vec2 at = vec2(gl_FragCoord.x - origin.x, origin.y - gl_FragCoord.y);
    float least = min(far2(at, ends[0]), far2(at - ends[0], ends[1] - ends[0]));
    float alpha = stroke_alpha(half_width, sqrt(least));
    if (alpha <= 0.0 || outside(local)) discard;
    plates(ink, alpha);
}
