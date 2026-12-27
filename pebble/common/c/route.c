#include "route.h"
#include "messages.h"
#include <stdlib.h>
#include <string.h>

#define MAX_POINTS 900
#define MAX_LISTED 24
#define FURTHEST (1 << 23)  // metres: no line is longer, and none is further than twice this from NZTM's origin
#define FINISH_NEAR 200     // metres: a hut this near the end stands for it (docs/formats.md)

enum { HUT = 0, CAMPSITE = 1, SHELTER = 10 };

typedef struct {
  const uint8_t *at;
  int left;  // below 0 once it has read past the end, which reads as zeros
} Reader;

static uint32_t take(Reader *r, int bytes) {
  uint32_t v = 0;
  for (int i = 0; i < bytes; i++) {
    if (--r->left >= 0) v |= (uint32_t)*r->at++ << (8 * i);
  }
  return v;
}

static int32_t take_delta(Reader *r) {
  uint32_t v = 0, byte = 0x80;
  // Between two int16s it takes three bytes at the most.
  for (int shift = 0; byte & 0x80 && shift < 21; shift += 7) {
    byte = take(r, 1);
    v |= (byte & 0x7f) << shift;
  }
  return (int32_t)(v >> 1) ^ -(int32_t)(v & 1);
}

static void skip(Reader *r, int bytes) {
  r->left -= bytes;
  if (r->left >= 0) r->at += bytes;
}

static char *take_name(Reader *r, char **names) {
  int length = take(r, 1);
  char *name = *names;
  for (int i = 0; i < length; i++) name[i] = take(r, 1);
  name[length] = 0;
  *names += length + 1;
  return name;
}

typedef struct {
  int points, heights, stops, marks, names;
} Counts;

// Walks the whole blob, so that filling the route need not look for its end.
static bool count(Reader r, Counts *c) {
  if (take(&r, 1) != 1) return false;
  take(&r, 1);
  c->names = take(&r, 1) + 1;
  skip(&r, c->names - 1 + 4 + 6 + 1 + 8);
  c->points = take(&r, 2);
  if (c->points < 2 || c->points > MAX_POINTS) return false;
  for (int i = 0; i < c->points * 2; i++) take_delta(&r);
  c->heights = take(&r, 1);
  if (c->heights == 1) return false;
  skip(&r, c->heights * 2);
  c->stops = take(&r, 1);
  if (c->stops > MAX_LISTED) return false;
  for (int i = 0; i < c->stops; i++) {
    skip(&r, 9);
    int length = take(&r, 1);
    skip(&r, length);
    c->names += length + 1;
  }
  c->marks = take(&r, 1);
  skip(&r, c->marks * 9);
  return c->marks <= MAX_LISTED && r.left >= 0;
}

// Points that fall together go: a segment always has a direction.
static bool take_points(Reader *r, Route *route, int points) {
  int32_t x = 0, y = 0;
  for (int i = 0; i < points; i++) {
    x += take_delta(r);
    y += take_delta(r);
    if (x != (int16_t)x || y != (int16_t)y) return false;
    RoutePoint *last = &route->points[route->point_count - 1];
    if (route->point_count) {
      if (last->x == x && last->y == y) continue;
      route->drawn += geo_length((x - last->x) * (16 << route->shift), (y - last->y) * (16 << route->shift));
      if (route->drawn > FURTHEST * 16) return false;
    }
    route->points[route->point_count++] = (RoutePoint){ x, y };
  }
  return route->point_count > 1;
}

uint32_t route_effort(uint32_t metres, uint32_t up, uint32_t down) {
  uint32_t flat = metres * 72, steep = up * 60 + down * 36;
  return flat > steep ? flat + steep / 2 : steep + flat / 2;
}

static uint32_t scaled(uint32_t part, uint32_t whole, uint32_t total) {
  return whole ? divide((int64_t)part * total + whole / 2, whole) : 0;
}

// In 1/16 m.
static int32_t height_at(const Route *route, uint32_t along) {
  uint32_t spaces = route->height_count - 1, i = along * spaces / route->metres, over = along * spaces % route->metres;
  int32_t h = route->heights[i] * 16;
  return over ? h + share(over, route->metres, route->heights[i + 1] * 16 - h) : h;
}

typedef struct {
  uint32_t rise, fall, effort;
} Work;

static Work work_between(const Route *route, uint32_t from, uint32_t to) {
  if (!route->height_count) return (Work){ to - from, to - from, to - from };
  Work work = { 0 };
  uint32_t spaces = route->height_count - 1;
  int32_t height = height_at(route, from);
  while (from < to) {
    uint32_t i = from * spaces / route->metres + 1, next = (route->metres * i + spaces - 1) / spaces;
    if (next > to) next = to;
    int32_t then = height_at(route, next), rise = then > height ? then - height : 0, fall = then < height ? height - then : 0;
    work.rise += rise;
    work.fall += fall;
    work.effort += route_effort(next - from, rise, fall);
    from = next;
    height = then;
  }
  return work;
}

static void weigh(Route *route) {
  Work whole = work_between(route, 0, route->metres);
  route->rise = whole.rise;
  route->fall = whole.fall;
  route->effort = whole.effort;
}

static bool is_far(int32_t v) {
  return v < -2 * FURTHEST || v > 2 * FURTHEST;
}

Route *route_load(const uint8_t *blob, int length) {
  Reader r = { blob, length };
  Counts c;
  if (!count(r, &c)) return NULL;
  // Room for one stop more: turned round, it may need a finish.
  Route *route = malloc(sizeof(Route) + (c.stops + 1) * sizeof(RouteStop) + c.marks * sizeof(RouteMark)
      + c.points * sizeof(RoutePoint) + c.heights * sizeof(int16_t) + c.names);
  if (!route) return NULL;
  memset(route, 0, sizeof *route);
  route->stops = (RouteStop *)(route + 1);
  route->marks = (RouteMark *)(route->stops + c.stops + 1);
  route->points = (RoutePoint *)(route->marks + c.marks);
  route->heights = (int16_t *)(route->points + c.points);
  char *names = (char *)(route->heights + c.heights);

  take(&r, 1);
  route->loop = take(&r, 1) & 2;
  route->name = take_name(&r, &names);
  route->metres = take(&r, 4);
  route->climb = take(&r, 2);
  route->descent = take(&r, 2);
  route->minutes = take(&r, 2);
  route->shift = take(&r, 1);
  route->e = take(&r, 4);
  route->n = take(&r, 4);
  take(&r, 2);
  if (route->shift > 8 || route->metres == 0 || route->metres > FURTHEST || is_far(route->e) || is_far(route->n)
      || !take_points(&r, route, c.points)) {
    free(route);
    return NULL;
  }
  route->height_count = take(&r, 1);
  for (int i = 0; i < c.heights; i++) route->heights[i] = take(&r, 2);
  route->stop_count = take(&r, 1);
  for (int i = 0; i < c.stops; i++) {
    RouteStop *stop = &route->stops[i];
    stop->along = take(&r, 4);
    uint8_t kind = take(&r, 1);
    stop->kind = kind & ROUTE_KIND;
    stop->aside = kind & ROUTE_ASIDE;
    stop->flags = (kind & ROUTE_CLOSED ? PLACE_CLOSED : 0) | (kind & ROUTE_ALERT ? PLACE_ALERT : 0);
    stop->id = take(&r, 4);
    stop->name = take_name(&r, &names);
    if (stop->along > route->metres) stop->along = route->metres;
  }
  route->mark_count = take(&r, 1);
  for (int i = 0; i < c.marks; i++) {
    RouteMark *mark = &route->marks[i];
    mark->from = take(&r, 4);
    mark->to = take(&r, 4);
    mark->kind = take(&r, 1);
    if (mark->to > route->metres) mark->to = route->metres;
    if (mark->from > mark->to) mark->from = mark->to;
  }
  uint32_t out = route_effort(route->metres, route->climb * 16, route->descent * 16);
  uint32_t back = route_effort(route->metres, route->descent * 16, route->climb * 16);
  route->minutes_back = scaled(back, out, route->minutes);
  weigh(route);
  return route;
}

#define SWAP(type, a, b) do { type t = a; a = b; b = t; } while (0)

static void turn_round(void *list, int count, int size) {
  uint8_t *a = list, *b = a + (count - 1) * size;
  for (; a < b; a += size, b -= size) {
    for (int i = 0; i < size; i++) SWAP(uint8_t, a[i], b[i]);
  }
}

static bool ends_at_stay(const Route *route) {
  if (route->loop || !route->stop_count) return false;
  const RouteStop *last = &route->stops[route->stop_count - 1];
  return last->along + FINISH_NEAR >= route->metres && (last->kind == HUT || last->kind == CAMPSITE || last->kind == SHELTER);
}

void route_reverse(Route *route) {
  turn_round(route->points, route->point_count, sizeof(RoutePoint));
  turn_round(route->heights, route->height_count, sizeof(int16_t));
  turn_round(route->stops, route->stop_count, sizeof(RouteStop));
  turn_round(route->marks, route->mark_count, sizeof(RouteMark));
  for (int i = 0; i < route->mark_count; i++) {
    RouteMark *mark = &route->marks[i];
    uint32_t from = route->metres - mark->to;
    mark->to = route->metres - mark->from;
    mark->from = from;
  }
  for (int i = 0; i < route->stop_count; i++) route->stops[i].along = route->metres - route->stops[i].along;
  // The last stop is always where the walk ends.
  if (route->stop_count && route->stops[0].kind == ROUTE_FINISH) {
    memmove(route->stops, route->stops + 1, --route->stop_count * sizeof *route->stops);
  }
  if (!ends_at_stay(route)) {
    route->stops[route->stop_count++] = (RouteStop){ .name = "Finish", .along = route->metres, .kind = ROUTE_FINISH };
  }
  SWAP(uint16_t, route->climb, route->descent);
  SWAP(uint16_t, route->minutes, route->minutes_back);
  route->reversed = !route->reversed;
  weigh(route);
}

RouteSpot route_at(const Route *route, uint32_t along) {
  if (along > route->metres) along = route->metres;
  uint32_t left = share(along, route->metres, route->drawn);
  RouteSpot spot = { .height = NO_HEIGHT };
  if (route->height_count) spot.height = (height_at(route, along) + 8) >> 4;
  for (int i = 1; i < route->point_count; i++) {
    RoutePoint a = route->points[i - 1], b = route->points[i];
    int32_t dx = (b.x - a.x) * (1 << route->shift), dy = (b.y - a.y) * (1 << route->shift);
    uint32_t length = geo_length(dx * 16, dy * 16);
    if (left <= length || i == route->point_count - 1) {
      if (left > length) left = length;
      spot.e = route->e + a.x * (1 << route->shift) + share(left, length, dx);
      spot.n = route->n + a.y * (1 << route->shift) + share(left, length, dy);
      break;
    }
    left -= length;
  }
  return spot;
}

RouteLeg route_between(const Route *route, uint32_t from, uint32_t to) {
  if (to > route->metres) to = route->metres;
  if (from > to) from = to;
  Work work = work_between(route, from, to);
  return (RouteLeg){
    .metres = to - from,
    .seconds = scaled(work.effort, route->effort, route->minutes * 60),
    .climb = scaled(work.rise, route->rise, route->climb),
    .descent = scaled(work.fall, route->fall, route->descent),
  };
}
