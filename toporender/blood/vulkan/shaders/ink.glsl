#include "view.glsl"

// Marks write ink coverage into two targets, plates 0-2 and 3-5. Output is premultiplied by anti-aliasing
// coverage, so one output serves both blend states: MAX for overprint, source-over for knock-out.
layout(location = 0) out vec4 out_a;
layout(location = 1) out vec4 out_b;

void plates(uint ink, float alpha) {
    float cover = float(ink & 0xffu) / 255.0 * alpha;
    uint plate = (ink >> 8u) & 0xffu;
    out_a = vec4(vec3(equal(uvec3(plate), uvec3(0u, 1u, 2u))) * cover, alpha);
    out_b = vec4(vec3(equal(uvec3(plate), uvec3(3u, 4u, 5u))) * cover, alpha);
}

// For the MIN blend: everything stays except the mark's own plate.
void erase(uint ink, float alpha) {
    plates((ink & 0xff00u) | 255u, alpha);
    out_a = vec4(1.0 - out_a.rgb, 1.0);
    out_b = vec4(1.0 - out_b.rgb, 1.0);
}

// Each pixel belongs to one tile, so a tile never paints over a neighbour's finished marks.
bool outside(vec2 local) {
    return any(lessThan(local, view.clip.xy)) || any(greaterThanEqual(local, view.clip.zw));
}
