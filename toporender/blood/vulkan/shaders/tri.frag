#version 450
#include "ink.glsl"

layout(location = 1) flat in uint ink;
layout(location = 2) in vec2 local;

void main() {
    if (outside(local)) discard;
#ifdef ERASE
    erase(ink, 1.0);
#else
    plates(ink, 1.0);
#endif
}
