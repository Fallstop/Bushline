#pragma once
#include "sim.h"
#include "walks.h"
#include <math.h>
#include <stdlib.h>

// One line and one walker on it, for the tests of the following.

#define COUNT(a) (int)(sizeof(a) / sizeof(a)[0])

static Line s_line;
static Walk s_walk;
static uint8_t s_blob[8192];

static void begin(void) {
  s_line.count = s_walk.count = 0;
}

static Route *load(void) {
  int length = route_encode(&s_line, NULL, 0, NULL, 0, s_blob);
  Route *route = route_load(s_blob, length);
  if (!route) abort();
  return route;
}

static double whole(void) {
  return s_line.at[s_line.count - 1].along;
}

static Fix fix_at(double along, double aside, uint32_t time) {
  Vertex at = line_at(&s_line, along), on = line_at(&s_line, along + 5);
  double step = hypot(on.x - at.x, on.y - at.y);
  return (Fix){ .e = lround(at.x - aside * (on.y - at.y) / step), .n = lround(at.y + aside * (on.x - at.x) / step),
                .time = 1000000 + time, .accuracy = 5, .height = lround(at.h) };
}

static void stroll(Follow *follow, int from, int to, int off, uint32_t t) {
  for (int along = from; along <= to; along += 20) {
    Fix fix = fix_at(along, off, t + along - from);
    follow_fix(follow, &fix);
  }
}
