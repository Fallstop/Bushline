#include "view.glsl"

// A position packed as two u16 grid steps, x in the low half.
vec2 dequant(uint q) {
    return vec2(float(q & 0xffffu), float(q >> 16u)) * view.grid.x + view.grid.yz;
}

vec2 to_clip(vec2 p) {
    vec2 d = p - vec2(view.quad_x.w, view.quad_y.w);
    vec3 dd = vec3(d.x * d.x, 2.0 * d.x * d.y, d.y * d.y);
    vec2 curve = 0.5 * vec2(dot(view.quad_x.xyz, dd), dot(view.quad_y.xyz, dd));
    return vec2(dot(view.row0.xy, p) + view.row0.z, dot(view.row1.xy, p) + view.row1.z) + curve;
}

// The view's clip space has y up and Vulkan's has it down.
vec4 position(vec2 clip) {
    return vec4(clip.x, -clip.y, 0.0, 1.0);
}

// Tile-local metres of a point `off` in clip space from where `p` is. Goes back through the inverse of the linear part:
// curvature is negligible across a stroke.
vec2 to_local(vec2 p, vec2 off) {
    float det = view.row0.x * view.row1.y - view.row0.y * view.row1.x;
    return p + vec2(view.row1.y * off.x - view.row0.y * off.y, view.row0.x * off.y - view.row1.x * off.x) / det;
}
