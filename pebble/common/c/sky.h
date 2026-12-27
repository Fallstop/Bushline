#pragma once
#include <stdint.h>

#define SKY_NEVER (-1)

// Minutes after local midnight, good to a minute, for a level horizon. SKY_NEVER near a pole.
typedef struct {
  int16_t sunrise, sunset;
  int16_t dark;  // the end of civil twilight
} SkyTimes;

SkyTimes sky_times(int year, int month, int day, int32_t lat_e5, int32_t lon_e5, int utc_offset_minutes);

// What to add to a clockwise magnetic heading for a bearing from grid north,
// TRIG_MAX_ANGLE to the turn. On the Chathams, which NZTM does not cover, it is
// from true north. 0 outside New Zealand: the heading stays magnetic.
int32_t sky_grid_north(int year, int month, int32_t lat_e5, int32_t lon_e5);
