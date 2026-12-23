#version 450

// Coloured inks add reciprocal-reflectance densities; neutral inks and relief multiply.
layout(set = 0, binding = 0) uniform sampler2D plates_a;
layout(set = 0, binding = 1) uniform sampler2D plates_b;
// 256 x 6: RGB is the ramp of a plate; alpha selects density mixing instead of multiplication.
layout(set = 0, binding = 2) uniform sampler2D ramps;

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 colour;

void print(int plate, float cover, inout vec3 product, inout vec3 density) {
    // Texel centres are the 256 coverage levels, rows the plates.
    vec2 at = vec2((clamp(cover, 0.0, 1.0) * 255.0 + 0.5) / 256.0, (float(plate) + 0.5) / 6.0);
    vec4 ink = textureLod(ramps, at, 0.0);
    if (ink.a > 0.5) {
        density += 1.0 / max(ink.rgb, vec3(1e-10)) - 1.0;
    } else {
        product *= ink.rgb;
    }
}

void main() {
    // The plates may be smaller than the target while the map moves.
    vec4 a = textureLod(plates_a, uv, 0.0);
    vec4 b = textureLod(plates_b, uv, 0.0);
#ifdef CLEAR
    // Paper that nothing printed on is left clear, so what lies under the map shows through. A white knock-out is
    // printed, so it stays opaque; so does any ink, from two levels up, which keeps edges smooth.
    float ink = max(max(max(a.r, a.g), a.b), max(max(b.r, b.g), b.b));
    // Along a seam the paper and the marks each lie on some of a pixel's samples. Which ones is lost by now, and taking
    // them as independent comes nearest.
    float covered = 1.0 - (1.0 - a.a) * (1.0 - b.a);
    float opacity = covered * clamp(max(ink * 127.5, a.a), 0.0, 1.0);
    if (opacity == 0.0) {
        colour = vec4(0.0);
        return;
    }
#else
    float opacity = 1.0;
#endif
    vec3 product = vec3(1.0);
    vec3 density = vec3(0.0);
    for (int i = 0; i < 3; i++) print(i, a[i], product, density);
    for (int i = 0; i < 3; i++) print(i + 3, b[i], product, density);
    colour = vec4(product / (1.0 + density) * opacity, opacity);
}
