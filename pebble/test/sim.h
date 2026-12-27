#pragma once
#include "../common/c/follow.h"
#include <stdbool.h>

// A made-up walker, to try the following and the recording on.

typedef struct {
  double x, y, h, along;
} Vertex;

typedef struct {
  Vertex at[4000];
  int count;
} Line;

void line_add(Line *line, double x, double y, double h);
void line_copy(Line *line, const int (*points)[3], int count, double e, double n);
Vertex line_at(const Line *line, double along);

// Encodes what the phone would: simplified to 5 m, or to 900 points, with 128 heights, and
// a finish after the last stop unless that is a hut or the like at the end.
typedef struct {
  double along;
  int kind;
  const char *name;
} Stop;
int route_encode(const Line *line, const Stop *stops, int stop_count, const RouteMark *marks, int mark_count, uint8_t *blob);

// Where the walker truly is, second by second. `done` is the metres along the route, or below 0 off it.
typedef struct {
  double x, y, h, done;
} Second;

typedef struct {
  Second at[60000];
  int count;
} Walk;

void walk_along(Walk *walk, const Line *line, double from, double to, double speed);
void walk_to(Walk *walk, double x, double y, double speed);
void walk_rest(Walk *walk, int seconds);

// A position error that wanders as a phone's does, `accuracy` metres or less two times in three.
typedef struct {
  double x, y;
  uint32_t seed;
} Noise;
double chance(uint32_t *seed);  // 0 to 1
Fix walk_fix(const Walk *walk, int second, int since, int accuracy, Noise *noise);
