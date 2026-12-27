#include "check.h"
#include "sim.h"
#include "walks.h"
#include <math.h>
#include <stdlib.h>

#define COUNT(a) (int)(sizeof(a) / sizeof(a)[0])

static Line s_line;

// Just enough JSON to read golden/routes.json, whose keys come in a known order.
static const char *s_at;

static bool peek(char c) {
  while (*s_at && strchr(" \n,:", *s_at)) s_at++;
  return *s_at == c;
}

static bool open_with(char c) {
  bool is = peek(c);
  if (is) s_at++;
  return is;
}

static long number(void) {
  char *end;
  peek(0);
  long v = strtol(s_at, &end, 10);
  if (end == s_at) {
    printf("no number at %.30s\n", s_at);
    exit(1);
  }
  s_at = end;
  return v;
}

static const char *text(void) {
  static char out[2][20000];
  static int turn;
  char *to = out[turn ^= 1], *start = to;
  if (!open_with('"')) {
    printf("no text at %.30s\n", s_at);
    exit(1);
  }
  while (*s_at != '"') {
    if (*s_at != '\\') {
      *to++ = *s_at++;
      continue;
    }
    unsigned c;
    sscanf(s_at + 2, "%4x", &c);  // the only escape in there is \uXXXX, below 0x800
    *to++ = 0xc0 | c >> 6;
    *to++ = 0x80 | (c & 63);
    s_at += 6;
  }
  s_at++;
  *to = 0;
  return start;
}

static void key(const char *name) {
  const char *is = text();
  if (strcmp(is, name)) {
    printf("golden/routes.json has %s where %s was\n", is, name);
    exit(1);
  }
}

#define HAS(name, got) do { key(name); SAME(got, number()); } while (0)

static void golden(const char *path) {
  static char file[1 << 20], name[200];
  FILE *in = fopen(path, "rb");
  if (!in) {
    printf("no %s\n", path);
    s_failed++;
    return;
  }
  file[fread(file, 1, sizeof file - 1, in)] = 0;
  fclose(in);
  s_at = file;
  int routes = 0;
  for (open_with('['); open_with('{'); open_with('}')) {
    // The blob comes last, but is wanted first.
    const char *input = s_at;
    s_at = strstr(s_at, "\"hex\"");
    key("hex");
    const char *hex = text(), *after = s_at;
    static uint8_t blob[8192];
    int length = strlen(hex) / 2;
    for (int i = 0; i < length; i++) {
      unsigned byte;
      sscanf(hex + 2 * i, "%2x", &byte);
      blob[i] = byte;
    }
    s_at = input;
    key("input");
    open_with('{');
    key("name");
    snprintf(name, sizeof name, "%s", text());
    Route *route = route_load(blob, length);
    CHECK(route, "%s: did not load", name);
    if (!route) return;
    routes++;
    CHECK(!strncmp(route->name, name, strlen(route->name)) && *route->name, "%s is called %s", name, route->name);
    HAS("metres", route->metres);
    HAS("climb", route->climb);
    HAS("descent", route->descent);
    HAS("minutes", route->minutes);
    key("loop");
    SAME(route->loop, peek('t'));
    while (*s_at != '"') s_at++;

    key("points");
    open_with('[');
    int unit = 1 << route->shift, points = 0;
    while (open_with('[')) {
      long e = number(), n = number();
      open_with(']');
      uint32_t nearest = UINT32_MAX;
      for (int i = 1; i < route->point_count; i++) {
        RoutePoint a = route->points[i - 1], b = route->points[i];
        Foot foot = geo_foot(route->e + a.x * unit - e, route->n + a.y * unit - n, route->e + b.x * unit - e, route->n + b.y * unit - n);
        if (foot.away < nearest) nearest = foot.away;
      }
      CHECK(nearest <= 6u + unit, "%s: point %d is %u m from the line", name, points, nearest);
      if (points++ == 0) NEAR(route_at(route, 0).e, e, unit);
    }
    open_with(']');
    key("heights");
    open_with('[');
    for (int i = 0; !open_with(']'); i++) SAME(route->heights[i], number());
    key("stops");
    open_with('[');
    for (int i = 0; open_with('{'); i++, open_with('}')) {
      HAS("along", route->stops[i].along);
      HAS("kind", route->stops[i].kind);
      HAS("id", route->stops[i].id);
      key("name");
      CHECK(!strncmp(route->stops[i].name, text(), strlen(route->stops[i].name)), "%s: stop %d is %s", name, i, route->stops[i].name);
    }
    open_with(']');
    key("marks");
    open_with('[');
    for (int i = 0; open_with('{'); i++, open_with('}')) {
      HAS("from", route->marks[i].from);
      HAS("to", route->marks[i].to);
      HAS("kind", route->marks[i].kind);
    }
    s_at = after;
    free(route);

    for (int cut = 0; cut < length; cut++) {
      uint8_t *part = malloc(cut ? cut : 1);
      memcpy(part, blob, cut);
      CHECK(!route_load(part, cut), "%s: loaded from %d of %d bytes", name, cut, length);
      free(part);
    }
  }
  CHECK(routes >= 5, "only %d golden routes", routes);
}

// Whatever comes over the air, it loads something usable or nothing.
static void nonsense(const uint8_t *blob, int length) {
  uint32_t seed = 4242;
  int loaded = 0;
  for (int i = 0; i < 3000; i++) {
    uint8_t *bad = malloc(length);
    memcpy(bad, blob, length);
    for (int k = 0; k < 3; k++) bad[(int)(chance(&seed) * (k ? length : 40))] = chance(&seed) * 256;
    Route *route = route_load(bad, length);
    free(bad);
    if (!route) continue;
    loaded++;
    route_reverse(route);
    route_at(route, route->metres / 3);
    route_between(route, route->metres / 4, route->metres);
    Follow follow;
    follow_start(&follow, route, NULL);
    follow_fix(&follow, &(Fix){ .e = 1823098, .n = 5663983, .time = 1000, .accuracy = 10 });
    free(route);
  }
  CHECK(loaded > 50, "only %d loaded", loaded);

  // An origin off the earth would overflow every sum after it.
  uint8_t *far = malloc(length);
  memcpy(far, blob, length);
  far[2 + 1 + strlen("Made up") + 4 + 6 + 1 + 3] = 0x7f;
  CHECK(!route_load(far, length), "loaded from off the earth");
  free(far);
}

static void both_ways(void) {
  static uint8_t blob[8192];
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  static const Stop stops[] = { { 6000, 0, "Hut" } };
  static const RouteMark marks[] = { { 1000, 1500, MARK_CLOSED } };
  int length = route_encode(&s_line, stops, 1, marks, 1, blob);
  CHECK(length < 4096, "%d bytes", length);
  Route *route = route_load(blob, length), *back = route_load(blob, length);
  route_reverse(back);
  uint32_t whole = route->metres;
  printf("  %d points in %d bytes, %d in memory\n", route->point_count, length,
      (int)(sizeof(Route) + 3 * sizeof(RouteStop) + sizeof(RouteMark)) + route->point_count * 4 + 256 + 20);

  for (uint32_t along = 0; along <= whole; along += 97) {
    Vertex truth = line_at(&s_line, along);
    RouteSpot spot = route_at(route, along), same = route_at(back, whole - along);
    // Simplifying takes more off some parts than others, so along the line it is good to a few tens of metres.
    CHECK(hypot(spot.e - truth.x, spot.n - truth.y) < 60, "%u m along is %.0f m out", along, hypot(spot.e - truth.x, spot.n - truth.y));
    CHECK(abs(spot.e - same.e) < 3 && abs(spot.n - same.n) < 3 && abs(spot.height - same.height) < 2, "%u m along is elsewhere backwards", along);
    NEAR(spot.height, truth.h, 30);
    RouteLeg a = route_between(route, 0, along), b = route_between(route, along, whole), c = route_between(back, whole - along, whole);
    SAME(a.metres + b.metres, whole);
    NEAR(a.climb + b.climb, route->climb, 1);
    NEAR((double)a.seconds + b.seconds, route->minutes * 60, 2);
    NEAR(c.climb, a.descent, 1);
  }
  SAME(back->climb, route->descent);
  double flat = whole / 4000.0, out = route->climb / 300.0 + route->descent / 500.0, home = route->descent / 300.0 + route->climb / 500.0;
  NEAR(back->minutes, route->minutes * (fmax(flat, home) + fmin(flat, home) / 2) / (fmax(flat, out) + fmin(flat, out) / 2), 1);
  SAME(back->marks[0].from, whole - 1500);
  SAME(back->marks[0].to, whole - 1000);
  SAME(back->stops[0].along, whole - 6000);
  SAME(back->stops[1].along, whole);
  READS(back->stops[1].name, "Finish");
  route_reverse(back);
  SAME(back->stops[0].along, 6000);
  SAME(back->stops[1].along, whole);
  SAME(back->minutes, route->minutes);
  CHECK(!memcmp(back->points, route->points, route->point_count * sizeof(RoutePoint)), "not the same turned twice");
  free(route);
  free(back);
  nonsense(blob, length);
}

// Whichever way it is walked, the last stop is where the walk ends.
static void finishes(void) {
  // The kinds of the stops in order, a hexadecimal figure each, there and back.
  static const struct { Stop stops[2]; int count, there, back; } cases[] = {
    { { { 9000, 3, "Saddle" } }, 1, 0x3f, 0x3f },
    { { { 100, 1, "Camp" }, { 9000, 3, "Saddle" } }, 2, 0x13f, 0x31 },
    { { { 9000, 3, "Saddle" }, { 20450, 1, "Camp" } }, 2, 0x31, 0x13f },
    { { { 100, 3, "Saddle" }, { 9000, 10, "Shelter" } }, 2, 0x3af, 0xa3f },
    { { { 0, 0, NULL } }, 0, 0xf, 0xf },
  };
  static uint8_t blob[8192];
  for (int i = 0; i < COUNT(cases); i++) {
    Route *route = route_load(blob, route_encode(&s_line, cases[i].stops, cases[i].count, NULL, 0, blob));
    for (int turn = 0; turn < 4; turn++) {
      int kinds = 0;
      for (int k = 0; k < route->stop_count; k++) kinds = kinds << 4 | route->stops[k].kind;
      CHECK(kinds == (turn % 2 ? cases[i].back : cases[i].there), "case %d, turn %d: stops %x", i, turn, kinds);
      CHECK(route->stops[route->stop_count - 1].along + 200 >= route->metres, "case %d, turn %d: no finish", i, turn);
      route_reverse(route);
    }
    free(route);
  }
}

int main(int argc, char **argv) {
  printf("routes\n");
  golden(argc > 1 ? argv[1] : "golden/routes.json");
  both_ways();
  finishes();
  return DONE();
}
