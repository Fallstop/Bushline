#include "geo.h"
#include <stdbool.h>
#include "trig.h"
#include <stdlib.h>

int32_t divide(int64_t n, uint32_t by) {
  uint64_t size = n < 0 ? -(uint64_t)n : (uint64_t)n;
  uint32_t high = size >> 32, low = size, result = 0;
  if (!by) return 0;
  if (!high) {
    result = low / by;
  } else {
    for (int i = 0; i < 32; i++) {
      bool over = high >> 31;
      high = high << 1 | low >> 31;
      low <<= 1;
      result <<= 1;
      if (over || high >= by) {
        high -= by;
        result |= 1;
      }
    }
  }
  return n < 0 ? -result : result;
}

int32_t share(int32_t part, int32_t whole, int32_t of) { return divide((int64_t)part * of, whole); }

uint32_t geo_root(uint32_t v) {
  uint32_t root = 0, bit = 1u << 30;
  while (bit > v) bit >>= 2;
  for (; bit; bit >>= 2) {
    if (v >= root + bit) {
      v -= root + bit;
      root = (root >> 1) + bit;
    } else {
      root >>= 1;
    }
  }
  return root + (v > root);
}

uint32_t geo_length(int32_t dx, int32_t dy) {
  uint32_t x = abs(dx), y = abs(dy);
  int shift = 0;
  for (; (x | y) >= 1u << 15; shift++) {
    x >>= 1;
    y >>= 1;
  }
  return geo_root(x * x + y * y) << shift;
}

Foot geo_foot(int32_t ax, int32_t ay, int32_t bx, int32_t by) {
  int32_t dx = bx - ax, dy = by - ay;
  int64_t dot = -((int64_t)ax * dx + (int64_t)ay * dy);
  int64_t square = (int64_t)dx * dx + (int64_t)dy * dy;
  for (; square > UINT32_MAX; square >>= 1) dot >>= 1;
  Foot foot = { .part = dot <= 0 ? 0 : dot >= square ? 1 << 15 : divide(dot << 15, square) };
  foot.x = ax + (int32_t)(((int64_t)dx * foot.part) >> 15);
  foot.y = ay + (int32_t)(((int64_t)dy * foot.part) >> 15);
  foot.away = geo_length(foot.x, foot.y);
  return foot;
}

int32_t geo_bearing(int32_t de, int32_t dn) {
  while (abs(de) > INT16_MAX || abs(dn) > INT16_MAX) {
    de /= 2;
    dn /= 2;
  }
  // Short lines leave the table's ratio nothing to work with.
  while (abs(de) < 1 << 13 && abs(dn) < 1 << 13 && (de || dn)) {
    de *= 2;
    dn *= 2;
  }
  return atan2_lookup(de, dn) & (TRIG_MAX_ANGLE - 1);
}

uint32_t geo_walking(uint32_t metres, uint32_t seconds) {
  return metres * 6 >= seconds ? seconds : metres;
}
