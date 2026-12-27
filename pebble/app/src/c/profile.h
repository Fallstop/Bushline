#pragma once
#include "common/route.h"
#include <pebble.h>

// The heights of a route over a ruler of its distance, with its stops, and in red
// what is closed. `done` is how far along the walker is, in metres, or -1.
// It draws from 14 above `box`, for the highest point, to 24 below it.
void profile_draw(GContext *ctx, GRect box, const Route *route, int32_t done);

// Ticks hanging from a black edge, `metres` of ground to `width` pixels, and how
// far apart the long ones are, in metres.
int32_t ruler_draw(GContext *ctx, int x, int y, int width, int32_t metres);

// The MARK_ kind of the ground there.
int route_mark(const Route *route, int32_t along);

