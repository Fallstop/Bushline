#pragma once
#include "trig.h"

// Which way to turn, and how far off a line one has got.

// From one bearing to another by the shorter way, right above 0.
static inline int32_t steer_turn(int32_t from, int32_t to) { return (int16_t)(to - from); }

// How far a step of (de, dn) is to the right of a bearing.
static inline int32_t steer_aside(int32_t de, int32_t dn, int32_t bearing) {
  return ((int64_t)de * cos_lookup(bearing) - (int64_t)dn * sin_lookup(bearing)) >> 16;
}
