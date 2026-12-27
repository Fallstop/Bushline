#pragma once
#include <pebble.h>

// What is said over the map, or in its place when there is none.

// What keeps new positions away, if that can be put right, or NULL.
const char *here_why(void);
// Why there is no place on the map to speak of, in a few words, and what to do about it.
const char *no_place(const char **advice);
void no_place_draw(GContext *ctx);
// News, for as long as it is new. `placed` if there is a place, and so a map, under it.
void news_draw(GContext *ctx, bool placed);
