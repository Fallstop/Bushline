#version 450
// A finished cell on a host's output.
layout(push_constant) uniform Place {
    // Rows that map the cell's pixels to clip space, each with the cell's width or height last.
    vec4 row0;
    vec4 row1;
    // Cosine and sine of the turn the host's surface wants its picture drawn with.
    vec4 turn;
} place;
layout(location = 0) out vec2 at;

const vec2 CORNERS[6] = vec2[](vec2(0, 0), vec2(1, 0), vec2(0, 1), vec2(0, 1), vec2(1, 0), vec2(1, 1));

void main() {
    at = CORNERS[gl_VertexIndex];
    vec2 p = at * vec2(place.row0.w, place.row1.w);
    vec2 clip = vec2(dot(place.row0.xy, p) + place.row0.z, dot(place.row1.xy, p) + place.row1.z);
    gl_Position = vec4(place.turn.x * clip.x - place.turn.y * clip.y, place.turn.y * clip.x + place.turn.x * clip.y, 0.0, 1.0);
}
