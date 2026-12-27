#pragma once
#include "common/route.h"
#include "common/words.h"

// What there is to say of a route before setting off on it.

typedef struct {
  int32_t done;    // metres along it that we are, or -1
  char start[32];  // how far off it starts, unless we are on it, or empty
  char there[WORDS_ROOM], dark[WORDS_ROOM];  // the arrival and the dark, setting off now by day, or empty
  bool late;
} Trip;

Trip trip_now(const Route *route);
// Whether the far end is the nearer one, so that it may be walked the other way.
bool trip_turns(const Route *route);
// What to be warned of, after the first `skip`, the worst first. False if there is no more.
// `walked`: it was recorded, so where it has no track it has a gap.
bool trip_warning(const Route *route, bool walked, int skip, char *to, int room);
