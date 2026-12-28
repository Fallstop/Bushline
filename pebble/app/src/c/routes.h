#pragma once
#include <stdint.h>

// Choosing a route, looking at it before setting off, and what lies ahead on it.

// Gets a route from the phone and shows it. `from` and `id` are as for ASK_ROUTE; `e`, `n` and
// `name` are where to, for ROUTE_TRACKS. With BY_APP in `from` it is asked of the phone's app. If one is shown
// already, this takes its place.
void route_preview(uint8_t from, uint32_t id, int32_t e, int32_t n, const char *name);
// The same for the one that TELL_SHOW names.
void route_show(const uint8_t *body, int length);
void ahead_push(void);   // the stops still to come on the route being followed
