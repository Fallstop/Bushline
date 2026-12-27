#include "cover.h"
#include "geo.h"
#include "tile.h"

#define CLOSE 1  // the pass that is close enough to follow a track by
#define WHOLE 3  // the last of those without which a route is not all here

static bool add(Cover *c, int level, int32_t tx, int32_t ty) {
  // What a tile of each level takes, on average over the walks of the guide.
  static const uint16_t USUAL[LEVELS] = { 570, 760, 770, 980, 1000, 1200, 1200, 1200 };
  if (tx < 0 || ty < 0) return true;
  TileKey key = tile_key(level, tx, ty);
  c->level = level;
  if (c->has) return c->has(key);
  for (int i = c->count - 1; i >= 0; i--) {
    if (c->keys[i] == key) return true;
  }
  if (c->count == c->room || c->bytes + USUAL[level] > c->budget) return false;
  c->bytes += USUAL[level];
  c->keys[c->count++] = key;
  return true;
}

static int32_t beyond(int32_t v, int32_t from, int32_t size) { return v < from ? from - v : v > from + size ? v - from - size : 0; }

bool cover_place(Cover *c, int32_t e, int32_t n, int km) {
  int closest = km <= 3 ? 0 : km <= 5 ? 1 : 2;
  for (int level = LEVELS - 1; level >= closest; level--) {
    int32_t x = map_x(level, e), y = map_y(level, n), far = km * 1000 / map_metres(level);
    int32_t cx = x >> TILE_BITS, cy = y >> TILE_BITS;
    // In squares, from the middle out.
    for (int k = 0; k <= (far >> TILE_BITS) + 1; k++) {
      for (int dy = -k; dy <= k; dy++) {
        for (int dx = -k; dx <= k; dx += abs(dy) == k ? 1 : 2 * k) {
          uint32_t away = geo_length(beyond(x, (cx + dx) << TILE_BITS, TILE_SIZE), beyond(y, (cy + dy) << TILE_BITS, TILE_SIZE));
          if ((int32_t)away <= far && !add(c, level, cx + dx, cy + dy)) return false;
        }
      }
    }
  }
  return true;
}

static int32_t point_e(const Route *r, int i) { return r->e + r->points[i].x * (1 << r->shift); }
static int32_t point_n(const Route *r, int i) { return r->n + r->points[i].y * (1 << r->shift); }

// The tiles within `reach` pixels of the line from one of its points to an end of it.
static bool strip(Cover *c, const Route *r, int from, int way, int level, int reach, uint32_t *metres) {
  TileKey last_a = 0, last_b = 0;
  for (int i = from; i + way >= 0 && i + way < r->point_count; i += way) {
    int32_t e = point_e(r, i), n = point_n(r, i), de = point_e(r, i + way) - e, dn = point_n(r, i + way) - n;
    int32_t step = (abs(de) > abs(dn) ? abs(de) : abs(dn)) / (map_metres(level) * TILE_SIZE / 2) + 1;
    for (int k = 0; k <= step; k++) {
      int32_t x = map_x(level, e + de * k / step), y = map_y(level, n + dn * k / step);
      int32_t x0 = (x - reach) >> TILE_BITS, y0 = (y - reach) >> TILE_BITS, x1 = (x + reach) >> TILE_BITS, y1 = (y + reach) >> TILE_BITS;
      TileKey a = tile_key(0, x0, y0), b = tile_key(0, x1, y1);
      if (a == last_a && b == last_b) continue;
      last_a = a;
      last_b = b;
      for (int32_t ty = y0; ty <= y1; ty++) {
        for (int32_t tx = x0; tx <= x1; tx++) {
          if (!add(c, level, tx, ty)) return false;
        }
      }
    }
    *metres += geo_length(de, dn);
  }
  return true;
}

uint32_t cover_route(Cover *c, const Route *r, int32_t e, int32_t n) {
  // Half a screen is 130 pixels.
  static const struct { uint8_t level, reach; } PASSES[] = { { 2, 64 }, { 1, 64 }, { 4, 64 }, { 3, 64 }, { 7, 64 }, { 6, 64 }, { 5, 64 }, { 2, 130 }, { 1, 96 }, { 0, 64 } };
  int near = 0;
  uint32_t least = UINT32_MAX, close = 0;
  bool whole = true;
  for (int i = 0; i < r->point_count; i++) {
    uint32_t away = geo_length(point_e(r, i) - e, point_n(r, i) - n);
    if (away < least) least = away, near = i;
  }
  for (int i = 0; i < (int)(sizeof PASSES / sizeof PASSES[0]); i++) {
    uint32_t ahead = 0, behind = 0;
    int level = PASSES[i].level, reach = PASSES[i].reach;
    bool all = strip(c, r, near, 1, level, reach, &ahead);
    if (i == CLOSE) close = all ? r->metres : ahead;
    whole = whole && all && strip(c, r, near, -1, level, reach, &behind);
    if (i == WHOLE && whole) close = COVER_ALL;
    if (c->has ? i == WHOLE : !whole) break;
  }
  return close;
}
