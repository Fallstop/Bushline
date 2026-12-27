#pragma once

// The firmware's integer trigonometry. Off the watch, test/trig.c has its tables.
#ifdef PBL_SDK_3
#include <pebble.h>
#else
#include <stdint.h>
#define TRIG_MAX_RATIO 0xffff
#define TRIG_MAX_ANGLE 0x10000
int32_t sin_lookup(int32_t angle);
int32_t cos_lookup(int32_t angle);
int32_t atan2_lookup(int16_t y, int16_t x);
#endif
