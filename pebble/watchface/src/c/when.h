#pragma once
#include <stdbool.h>
#include <stdint.h>

// A clock put back counts as long ago.
// When to ask the phone where we are. An exchange costs more than hours of
// minutes, so there is one only when the wearer has likely moved, and fewer
// each time it turns out they had not.

typedef struct {
  uint32_t asked, answered;  // seconds
  int32_t steps;             // the day's, at the last answer
  uint8_t stayed;            // questions in a row that found us where we were
  bool doubt;                // the phone's quick answer was no good: it needs its GPS
  bool riding;               // we came further than we walked, so steps say nothing
} When;

#define NO_STEPS -1  // the wearer does not let us count them

// `looking`: the wearer just looked at the watch. `often`: minutes between questions while walking.
bool when_to_ask(const When *w, uint32_t now, int32_t steps, bool looking, int often);
void when_asked(When *w, uint32_t now);
// `metres`: from the last place to this one, 0 if that is no move. True if it should be
// asked again, now with `doubt`.
bool when_answered(When *w, uint32_t now, int32_t steps, uint32_t metres);
// Whether the last answer is likely wrong by now, or there is no telling.
bool when_old(const When *w, uint32_t now, int32_t steps);
