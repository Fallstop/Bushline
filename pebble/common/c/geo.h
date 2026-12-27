#pragma once
#include <stdint.h>

// Positions are NZTM2000 whole metres.
#define NO_HEIGHT INT16_MIN

typedef struct {
  int32_t e, n;
  uint32_t time;      // seconds
  uint16_t accuracy;  // metres; two fixes in three are this close
  int16_t height;     // metres, or NO_HEIGHT
} Fix;                // 16 bytes

// The point of a line that is nearest to (0, 0).
typedef struct {
  int32_t x, y;
  uint32_t away;
  int32_t part;  // of the way along it, in 1/32768
} Foot;

// n / by, where that fits, and 0 for by 0. The library's own division of 64 bits is 1 KB of code.
int32_t divide(int64_t n, uint32_t by);
// `part` of `whole`, out of `of`.
int32_t share(int32_t part, int32_t whole, int32_t of);

uint32_t geo_root(uint32_t v);
// In the units given, good to 1 part in 10,000.
uint32_t geo_length(int32_t dx, int32_t dy);
Foot geo_foot(int32_t ax, int32_t ay, int32_t bx, int32_t by);
// Clockwise from grid north, TRIG_MAX_ANGLE to the turn.
int32_t geo_bearing(int32_t de, int32_t dn);
// How much of `seconds` was walking, if it only moved us `metres`: a rest is not.
uint32_t geo_walking(uint32_t metres, uint32_t seconds);
