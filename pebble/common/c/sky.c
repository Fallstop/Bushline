#include "sky.h"
#include "geo.h"
#include "trig.h"
#include <stdbool.h>
#include <stdlib.h>

// Cosines are to 32767. Angles are trig units, 65536 to the turn, and so are times: 65536 to the day.
#define ONE 32767
#define SUNSET_COS (-476)   // 90.833 degrees from overhead: the top edge, through the air
#define DARK_COS (-3425)    // 96 degrees
#define NEVER INT32_MIN

static int32_t turn(int32_t degrees_e2) {
  return degrees_e2 * 2048 / 1125;
}

static int32_t other_side(int32_t v) {
  return geo_root(ONE * ONE - v * v);
}

// atan2_lookup steps by 0.18 degrees, which is most of a minute of sun: one Newton
// step mends it. (x, y) is on a circle of 32000, for its corners to fit an int16.
static int32_t angle_of(int32_t y, int32_t x) {
  int32_t angle = atan2_lookup(y, x);
  int32_t miss = ((int64_t)y * cos_lookup(angle) - (int64_t)x * sin_lookup(angle)) >> 16;
  return angle + miss * 10430 / 32000;
}

static int32_t days_since_2000(int year, int month, int day) {
  if (month < 3) {
    year--;
    month += 12;
  }
  return 365 * year + year / 4 - year / 100 + year / 400 + (153 * (month - 3) + 2) / 5 + day - 1 - 730425;
}

// When the sun crosses a height, in minutes from the start of the UTC day. The almanac's
// low precision formula, taken once at 6 o'clock by the sun rather than repeated.
static int32_t crossing(int32_t day, int32_t lat, int32_t lon, int32_t height_cos, bool rising) {
  int32_t part = (rising ? -16384 : 16384) - turn(lon);
  int32_t anomaly = (65084LL * 65536 + day * 11758555LL + part * 11758555LL / 65536) >> 16 & 0xffff;
  int32_t mean = (51057LL * 65536 + day * 11759117LL + part * 11759117LL / 65536) >> 16 & 0xffff;
  int32_t along = mean + (3486 * (sin_lookup(anomaly) / 2) + 36 * (sin_lookup(2 * anomaly) / 2)) / 327670;

  int32_t sin_along = sin_lookup(along) / 2, cos_along = cos_lookup(along) / 2;
  int32_t sin_dec = sin_along * 13034 / ONE, cos_dec = other_side(sin_dec);
  int32_t ascension = angle_of(sin_along * 30064 / ONE * 32000 / cos_dec, cos_along * 32000 / cos_dec);
  int32_t early = (int16_t)(mean - ascension);

  int32_t sin_lat = sin_lookup(turn(lat)) / 2, cos_lat = cos_lookup(turn(lat)) / 2;
  int32_t over = height_cos - sin_lat * sin_dec / ONE, under = cos_lat * cos_dec / ONE;
  if (over >= under || over <= -under) return NEVER;
  int32_t c = over * ONE / under;
  int32_t half_day = angle_of(other_side(c) * 32000 / ONE, c * 32000 / ONE);
  return ((32768 - turn(lon) - early + (rising ? -half_day : half_day)) * 1440 + 32768) >> 16;
}

SkyTimes sky_times(int year, int month, int day, int32_t lat_e5, int32_t lon_e5, int utc_offset_minutes) {
  int32_t days = days_since_2000(year, month, day), lat = lat_e5 / 1000, lon = lon_e5 / 1000;
  // The local date is the sun's date only on this side of the date line: 183 east for the Chathams, not 177 west.
  int32_t middle = utc_offset_minutes * 25;
  while (lon < middle - 18000) lon += 36000;
  while (lon >= middle + 18000) lon -= 36000;

  int32_t found[] = {
    crossing(days, lat, lon, SUNSET_COS, true),
    crossing(days, lat, lon, SUNSET_COS, false),
    crossing(days, lat, lon, DARK_COS, false),
  };
  for (int i = 0; i < 3; i++) found[i] = found[i] == NEVER ? SKY_NEVER : (found[i] + utc_offset_minutes + 2880) % 1440;
  return (SkyTimes){ found[0], found[1], found[2] };
}

// Fitted to WMM2025 over New Zealand, 2025 to 2030: within 0.04 degrees of it, and
// the convergence within 0.01. Thousandths of a degree, east positive.
int32_t sky_grid_north(int year, int month, int32_t lat_e5, int32_t lon_e5) {
  int32_t months = (year - 2027) * 12 + month - 1, east = 0;
  int32_t x = lat_e5 / 1000 + 4100, y = lon_e5 / 1000 - 17300;
  if (abs(x + 300) < 100 && abs(y + 34950) < 150) {
    east = 26210 + months * 87 / 12;
  } else if (abs(x) < 1200 && abs(y) < 750) {
    int32_t declination = 22825 - 7403 * x / 1000 + 1641 * y / 1000 + (175 * x * x + 34 * x * y - 73 * y * y) / 100000
        + months * (730 - 35 * x / 100 + 3 * y / 100) / 120;
    int32_t convergence = y * (-65550 + 1295 * x / 100) / 10000;
    east = declination - convergence;
  }
  return (east * 1024 + 2812) / 5625;
}
