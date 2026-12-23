#version 450
layout(set = 0, binding = 0) uniform sampler2D cell;
layout(location = 0) in vec2 at;
layout(location = 0) out vec4 colour;

void main() { colour = texture(cell, at); }
