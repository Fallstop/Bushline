#pragma once
#include "common/map.h"
#include "common/route.h"

// The whole of a route on one screen, on the map if some level of it fits, or else on paper.

typedef struct {
  MapView view;        // level NO_LEVEL when none fits
  GPoint middle;
  int32_t e, n;        // the ground there
  int metres;          // to a pixel
} RouteMap;

// Fits it in `box`, with the map to be drawn from `top` to `bottom`.
void route_map_fit(RouteMap *map, const Route *route, GRect box, int top, int bottom);
// No name is written over `keep`.
void route_map_draw(const Ink *ink, const RouteMap *map, const Route *route, bool on_map, GRect keep);
