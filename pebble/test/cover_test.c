#include "../common/c/cover.h"
#include "../common/c/tile.h"
#include "check.h"
#include "sim.h"
#include <math.h>
#include <stdlib.h>

// A route comes from plain malloc, which route.c uses.
#undef free

#define COUNT(a) (int)(sizeof(a) / sizeof(a)[0])
#define KEEPS (320 * STORE_EACH / 5 * 4)

static Line s_line;
static uint8_t s_blob[4096];
static TileKey s_keys[4096];

static bool has(const Cover *c, TileKey key) {
  for (int i = 0; i < c->count; i++) {
    if (c->keys[i] == key) return true;
  }
  return false;
}

// What is said to be here is what is, whatever was planned: all but tiles of one level from one on.
static const Cover *s_plan;
static int s_lost_level, s_lost_from;
static bool is_here(TileKey key) { return has(s_plan, key) && !(tile_level(key) == s_lost_level && tile_x(key) >= s_lost_from); }

static void sound(const Cover *c) {
  CHECK(c->count <= c->room && c->bytes <= c->budget, "%d tiles, %d bytes", c->count, c->bytes);
  for (int i = 0; i < c->count; i++) {
    for (int j = 0; j < i; j++) CHECK(c->keys[i] != c->keys[j], "tile %d is there twice", i);
  }
}

// How much of a screen is missing with the walker in the middle of it, in tiles.
static int missing(const Cover *c, int level, int32_t e, int32_t n) {
  MapView view = { .level = level, .x = map_x(level, e), .y = map_y(level, n), .bottom = SCREEN };
  TileKey keys[MAP_TILES];
  int count = map_tiles(&view, keys), none = 0;
  for (int i = 0; i < count; i++) none += !has(c, keys[i]);
  CHECK(level == 2 || has(c, keys[0]), "nothing under the walker at level %d", level);
  return none;
}

static void routes(void) {
  // A valley walk of five days.
  for (int i = 0; i < 130; i++) line_add(&s_line, 1230000 + i * 350, 5000000 + i * 60 + 900 * sin(i * 0.4), 500);
  Route *route = route_load(s_blob, route_encode(&s_line, NULL, 0, NULL, 0, s_blob));

  // With room for all, every screen along the way is whole at 16 m, and there is map under foot at the rest.
  Cover c = { .keys = s_keys, .room = COUNT(s_keys), .budget = 1 << 24 };
  RouteSpot start = route_at(route, 0);
  SAME(cover_route(&c, route, start.e, start.n), COVER_ALL);
  sound(&c);
  int gaps = 0, screens = 0;
  for (uint32_t at = 0; at < route->metres; at += 100, screens++) {
    RouteSpot spot = route_at(route, at);
    SAME(missing(&c, 2, spot.e, spot.n), 0);
    gaps += missing(&c, 1, spot.e, spot.n);
    missing(&c, 0, spot.e, spot.n);
  }
  printf("  %.1f km: %d tiles, %d KB, %.1f missing of a screen at 8 m\n", route->metres / 1000.0, c.count, c.bytes / 1024, (double)gaps / screens);
  Cover look = { .has = is_here };
  RouteSpot far = route_at(route, 30000);
  s_plan = &c;
  s_lost_level = NO_LEVEL;
  SAME(cover_route(&look, route, start.e, start.n), COVER_ALL);
  s_lost_from = map_x(1, far.e) >> TILE_BITS;
  s_lost_level = 1;
  uint32_t seen = cover_route(&look, route, start.e, start.n);
  CHECK(seen > 28000 && seen <= 30000, "%u m are here, not 30 km", seen);
  s_lost_from = 0;
  SAME(cover_route(&look, route, start.e, start.n), 0);
  s_lost_level = 4;
  SAME(cover_route(&look, route, start.e, start.n), route->metres);
  CHECK(gaps < screens, "%d tiles missing at 8 m", gaps);
  int whole = c.count;

  // With what a watch keeps, all of it can be followed at 8 m, but not all be seen from further off.
  static TileKey few[256];
  c = (Cover) { .keys = few, .room = COUNT(few), .budget = KEEPS };
  RouteSpot middle = route_at(route, route->metres / 2);
  SAME(cover_route(&c, route, middle.e, middle.n), route->metres);
  sound(&c);
  printf("  as kept: %d tiles, %d KB\n", c.count, c.bytes / 1024);
  CHECK(c.count < whole, "all of it fitted");
  for (uint32_t at = 0; at < route->metres; at += 100) {
    RouteSpot spot = route_at(route, at);
    missing(&c, 1, spot.e, spot.n);
  }

  // With less, what is ahead comes before what is behind.
  c = (Cover) { .keys = few, .room = COUNT(few), .budget = 80000 };
  uint32_t close = cover_route(&c, route, middle.e, middle.n);
  sound(&c);
  CHECK(close > 5000 && close < route->metres / 2, "close up for %u m", close);
  for (uint32_t at = 0; close < route->metres && at + 1000 < close; at += 100) {
    RouteSpot spot = route_at(route, route->metres / 2 + at);
    missing(&c, 1, spot.e, spot.n);
  }
  free(route);

  c = (Cover) { .keys = few, .room = 0, .budget = KEEPS };
  CHECK(!cover_place(&c, 1200000, 5000000, 2) && !c.count, "no room, and yet tiles");
}

static void places(void) {
  static const uint8_t KM[] = { 2, 3, 5, 10 };
  static TileKey few[256];
  for (int i = 0; i < COUNT(KM); i++) {
    Cover c = { .keys = few, .room = COUNT(few), .budget = KEEPS };
    int32_t e = 1226300 + i * 777, n = 5038300 - i * 333;
    CHECK(cover_place(&c, e, n, KM[i]), "%d km does not fit", KM[i]);
    sound(&c);
    printf("  %d km around: %d tiles, %d KB\n", KM[i], c.count, c.bytes / 1024);
    int closest = KM[i] <= 3 ? 0 : KM[i] <= 5 ? 1 : 2;
    Cover look = { .has = is_here };
    s_plan = &c;
    s_lost_from = 0;
    for (s_lost_level = closest; s_lost_level < LEVELS; s_lost_level++) {
      CHECK(!cover_place(&look, e, n, KM[i]) && look.level == s_lost_level, "%d km: level %d is gone, not %d", KM[i], s_lost_level, look.level);
    }
    CHECK(cover_place(&look, e, n, KM[i]), "%d km is not all here", KM[i]);
    for (int32_t dn = -KM[i] * 1000; dn <= KM[i] * 1000; dn += 250) {
      for (int32_t de = -KM[i] * 1000; de <= KM[i] * 1000; de += 250) {
        if (de * de + dn * dn > KM[i] * KM[i] * 990000) continue;
        for (int level = closest; level < LEVELS; level++) {
          CHECK(has(&c, tile_key(level, map_x(level, e + de) >> TILE_BITS, map_y(level, n + dn) >> TILE_BITS)), "no map %d, %d m away at level %d", (int)de, (int)dn, level);
        }
      }
    }
  }
}

int main(void) {
  printf("what to keep\n");
  routes();
  places();
  return DONE();
}
