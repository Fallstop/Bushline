#pragma once
#include "follow.h"
#include "track.h"

// The light there is, and what can be walked in it. Times are seconds since 1970,
// so midnight and daylight saving make no odds.

typedef struct {
  bool light;
  // Of the day under way. At night the evening is the last one and the morning the next.
  uint32_t dawn, sunrise, sunset, dark;
} Day;

// False where the sun does not set or does not rise.
bool day_at(Day *day, uint32_t now, int32_t lat_e5, int32_t lon_e5, int seconds_east);

typedef struct {
  uint32_t turn;   // the last time to turn round, for one who walks on until then
  uint32_t back;   // when we would be where the walk began, turning now
  bool returning;  // already on the way back
} DayReturn;

// The way back takes what the way here did, less rests, and more or less for its
// climb. False while there is too little walked to go by.
bool day_return(const Track *track, int32_t e, int32_t n, uint32_t now, uint32_t by, DayReturn *r);

typedef struct {
  const char *name;
  uint32_t at;
  bool last;  // the furthest place to stay before dark, with the end after it
} DayGoal;

// The end of the route if that comes before dark, or else the last place to stay that
// does, or else the next one. False when it is not known how far along we are.
bool day_goal(const Follow *follow, uint32_t now, uint32_t dark, DayGoal *goal);
