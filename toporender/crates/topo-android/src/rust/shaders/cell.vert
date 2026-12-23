#version 450
// A cell as a quad: `row0`/`row1` map its pixels to clip space (their fourth
// components are the cell's size), `turn` is the cosine and sine of the
// swapchain's pre-rotation.
layout(push_constant) uniform Place {
    vec4 row0;
    vec4 row1;
    vec4 turn;
} place;
layout(location = 0) out vec2 uv;

void main() {
    uv = vec2(gl_VertexIndex & 1, (gl_VertexIndex >> 1) & 1);
    vec2 p = uv * vec2(place.row0.w, place.row1.w);
    vec2 clip = vec2(dot(place.row0.xy, p) + place.row0.z, dot(place.row1.xy, p) + place.row1.z);
    gl_Position = vec4(place.turn.x * clip.x - place.turn.y * clip.y, place.turn.y * clip.x + place.turn.x * clip.y, 0.0, 1.0);
}
