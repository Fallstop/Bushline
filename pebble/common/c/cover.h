#pragma once
#include "map.h"
#include "route.h"

// Which tiles a place or a route needs, to have its map with no signal. The most
// needed come first, for not all of them always fit.

typedef struct {
  TileKey *keys;
  int count, room;    // of keys
  int bytes, budget;  // of flash, as tiles usually are
  // If set, nothing is listed: the answer is then of the tiles it is true for.
  bool (*has)(TileKey key);
  int level;          // of the tile that came last, and so of the first one lacking
} Cover;

// All within some kilometres of a place. The further, the less close up. False if not all fit.
bool cover_place(Cover *cover, int32_t e, int32_t n, int km);
// Along a route: all of it at 8 m a pixel and up, then closer, from the point nearest to
// (e, n) on and then back from there. COVER_ALL if all of that fits, or how many metres
// of what is ahead can be followed at 8 m.
#define COVER_ALL UINT32_MAX
uint32_t cover_route(Cover *cover, const Route *route, int32_t e, int32_t n);
