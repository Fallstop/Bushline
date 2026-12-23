#version 450

layout(location = 0) out vec2 out_uv;

// One oversized triangle covering the target; (0, 0) is its top left corner.
void main() {
    vec2 p = vec2(float((gl_VertexIndex << 1) & 2), float(gl_VertexIndex & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    out_uv = p;
}
