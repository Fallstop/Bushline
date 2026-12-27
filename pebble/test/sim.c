#include "sim.h"
#include <math.h>
#include <string.h>

void line_add(Line *line, double x, double y, double h) {
  const Vertex *last = &line->at[line->count ? line->count - 1 : 0];
  double along = line->count ? last->along + hypot(x - last->x, y - last->y) : 0;
  line->at[line->count++] = (Vertex){ x, y, h, along };
}

void line_copy(Line *line, const int (*points)[3], int count, double e, double n) {
  for (int i = 0; i < count; i++) line_add(line, e + points[i][0], n + points[i][1], points[i][2]);
}

static Vertex between(Vertex a, Vertex b, double along) {
  double part = b.along > a.along ? fmin(fmax((along - a.along) / (b.along - a.along), 0), 1) : 0;
  return (Vertex){ a.x + (b.x - a.x) * part, a.y + (b.y - a.y) * part, a.h + (b.h - a.h) * part, along };
}

Vertex line_at(const Line *line, double along) {
  int i = 1;
  while (i < line->count - 1 && line->at[i].along < along) i++;
  return between(line->at[i - 1], line->at[i], along);
}

static void simplify(const Line *line, int from, int to, double worst, bool *keep) {
  double allowed = worst;
  Vertex a = line->at[from], b = line->at[to];
  double dx = b.x - a.x, dy = b.y - a.y, square = dx * dx + dy * dy;
  int at = -1;
  for (int i = from + 1; i < to; i++) {
    double px = line->at[i].x - a.x, py = line->at[i].y - a.y;
    double part = square > 0 ? fmin(fmax((px * dx + py * dy) / square, 0), 1) : 0;
    double off = hypot(px - part * dx, py - part * dy);
    if (off > worst) {
      worst = off;
      at = i;
    }
  }
  if (at < 0) return;
  keep[at] = true;
  simplify(line, from, at, allowed, keep);
  simplify(line, at, to, allowed, keep);
}

static uint8_t *put(uint8_t *to, uint32_t v, int bytes) {
  for (; bytes--; v >>= 8) *to++ = v;
  return to;
}

static uint8_t *put_delta(uint8_t *to, int32_t v) {
  uint32_t z = (uint32_t)v << 1 ^ (uint32_t)(v >> 31);
  for (; z > 127; z >>= 7) *to++ = z | 128;
  *to++ = z;
  return to;
}

static uint8_t *put_name(uint8_t *to, const char *name) {
  *to++ = strlen(name);
  memcpy(to, name, strlen(name));
  return to + strlen(name);
}

int route_encode(const Line *line, const Stop *stops, int stop_count, const RouteMark *marks, int mark_count, uint8_t *blob) {
  static bool keep[4000];
  int points = 901;
  for (double allowed = 5; points > 900; allowed *= 1.25) {
    memset(keep, 0, sizeof keep);
    keep[0] = true;
    // A line that ends where it starts has no chord to measure from: split it.
    for (int i = 0, next; i < line->count - 1; i = next) {
      next = i + line->count / 4 + 1;
      if (next > line->count - 1) next = line->count - 1;
      keep[next] = true;
      simplify(line, i, next, allowed, keep);
    }
    points = 0;
    for (int i = 0; i < line->count; i++) points += keep[i];
  }
  double low_x = INFINITY, high_x = -INFINITY, low_y = INFINITY, high_y = -INFINITY, metres = line->at[line->count - 1].along;
  for (int i = 0; i < line->count; i++) {
    low_x = fmin(low_x, line->at[i].x);
    high_x = fmax(high_x, line->at[i].x);
    low_y = fmin(low_y, line->at[i].y);
    high_y = fmax(high_y, line->at[i].y);
  }
  double heights[128], ref = line->at[0].h, up = 0, down = 0;
  for (int i = 0; i < 128; i++) heights[i] = line_at(line, metres * i / 127).h;
  for (int i = 0; i < line->count; i++) {
    double rise = line->at[i].h - ref;
    if (fabs(rise) <= 4) continue;
    if (rise > 0) up += rise;
    else down -= rise;
    ref = line->at[i].h;
  }
  double flat = metres / 4000, steep = up / 300 + down / 500;
  int32_t e = lround((low_x + high_x) / 2), n = lround((low_y + high_y) / 2), x = 0, y = 0;

  uint8_t *to = blob;
  *to++ = 1;
  *to++ = 1;
  to = put_name(to, "Made up");
  to = put(to, lround(metres), 4);
  to = put(to, lround(up), 2);
  to = put(to, lround(down), 2);
  to = put(to, lround(60 * (fmax(flat, steep) + fmin(flat, steep) / 2)), 2);
  *to++ = 0;
  to = put(to, e, 4);
  to = put(to, n, 4);
  to = put(to, points, 2);
  for (int i = 0; i < line->count; i++) {
    if (!keep[i]) continue;
    int32_t px = lround(line->at[i].x) - e, py = lround(line->at[i].y) - n;
    to = put_delta(put_delta(to, px - x), py - y);
    x = px;
    y = py;
  }
  *to++ = 128;
  for (int i = 0; i < 128; i++) to = put(to, lround(heights[i]), 2);
  const Stop *last = stop_count ? &stops[stop_count - 1] : NULL;
  bool finish = !last || last->along + 200 < metres || (last->kind != 0 && last->kind != 1 && last->kind != 10);
  *to++ = stop_count + finish;
  for (int i = 0; i < stop_count; i++) {
    to = put(to, lround(stops[i].along), 4);
    *to++ = stops[i].kind;
    to = put_name(put(to, 1000 + i, 4), stops[i].name);
  }
  if (finish) {
    to = put(to, lround(metres), 4);
    *to++ = ROUTE_FINISH;
    to = put_name(put(to, 0, 4), "Finish");
  }
  *to++ = mark_count;
  for (int i = 0; i < mark_count; i++) {
    to = put(put(to, marks[i].from, 4), marks[i].to, 4);
    *to++ = marks[i].kind;
  }
  return to - blob;
}

void walk_along(Walk *walk, const Line *line, double from, double to, double speed) {
  int seconds = ceil(fabs(to - from) / speed);
  int first = 0;
  for (int i = 0; i <= seconds; i++) {
    double along = from + (to - from) * i / seconds;
    while (first + 2 < line->count && line->at[first + 1].along < along) first++;
    while (first > 0 && line->at[first].along > along) first--;
    Vertex v = between(line->at[first], line->at[first + 1], along);
    walk->at[walk->count++] = (Second){ v.x, v.y, v.h, v.along };
  }
}

void walk_to(Walk *walk, double x, double y, double speed) {
  Second from = walk->at[walk->count - 1];
  int seconds = ceil(hypot(x - from.x, y - from.y) / speed);
  for (int i = 1; i <= seconds; i++) {
    double part = (double)i / seconds;
    walk->at[walk->count++] = (Second){ from.x + (x - from.x) * part, from.y + (y - from.y) * part, from.h, -1 };
  }
}

void walk_rest(Walk *walk, int seconds) {
  Second here = walk->at[walk->count - 1];
  while (seconds--) walk->at[walk->count++] = here;
}

double chance(uint32_t *seed) {
  *seed ^= *seed << 13;
  *seed ^= *seed >> 17;
  *seed ^= *seed << 5;
  return *seed / 4294967296.0;
}

static double bell(uint32_t *seed) {
  return sqrt(-2 * log(chance(seed) + 1e-12)) * cos(6.283185307 * chance(seed));
}

Fix walk_fix(const Walk *walk, int second, int since, int accuracy, Noise *noise) {
  // Errors fade over 40 seconds. Two in three within r is r = 1.51 deviations on each axis.
  double stays = exp(-since / 40.0), fresh = sqrt(1 - stays * stays) * accuracy / 1.51;
  noise->x = noise->x * stays + bell(&noise->seed) * fresh;
  noise->y = noise->y * stays + bell(&noise->seed) * fresh;
  Second at = walk->at[second];
  return (Fix){ .e = lround(at.x + noise->x), .n = lround(at.y + noise->y), .time = 1000000 + second,
                .accuracy = accuracy, .height = lround(at.h) };
}
