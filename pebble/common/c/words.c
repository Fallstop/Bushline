#include "words.h"
#include <stdio.h>
#include <stdlib.h>

#define TURN 0x10000

char *words_distance(char *to, int room, uint32_t metres) {
  unsigned m = metres;
  if (m < 1000) {
    snprintf(to, room, "%u m", m);
  } else if (m < 10000) {
    m = (m + 5) / 10;
    snprintf(to, room, "%u.%02u km", m / 100, m % 100);
  } else if (m < 99950) {
    m = (m + 50) / 100;
    snprintf(to, room, "%u.%u km", m / 10, m % 10);
  } else {
    snprintf(to, room, "%u km", (m + 500) / 1000);
  }
  return to;
}

char *words_distance_coarse(char *to, int room, uint32_t metres) {
  uint32_t step = metres < 1000 ? 10 : 50;
  return words_distance(to, room, metres / step * step);
}

char *words_climb(char *to, int room, int metres) {
  const char *sign = metres < 0 ? "-" : "";
  int m = abs(metres);
  if (m >= 1000) snprintf(to, room, "%s%d,%03d m", sign, m / 1000, m % 1000);
  else snprintf(to, room, "%s%d m", sign, m);
  return to;
}

char *words_height(char *to, int room, int metres) {
  return words_climb(to, room, metres >= 100 ? (metres + 5) / 10 * 10 : metres);
}

char *words_walk(char *to, int room, int minutes) {
  static const char *const parts[] = { "", "¼", "½", "¾" };
  int quarters = (minutes * 2 + 15) / 30, fives = (minutes * 2 + 5) / 10;
  if (fives < 6) snprintf(to, room, "%d min", fives < 1 ? 5 : fives * 5);
  else if (quarters < 4) snprintf(to, room, "%d min", quarters * 15);
  else if (quarters >= 40) snprintf(to, room, "%d h", (minutes + 30) / 60);
  else snprintf(to, room, "%d%s h", quarters / 4, parts[quarters % 4]);
  return to;
}

// The phone's clock can be a moment ahead of the watch's.
static uint32_t not_before(uint32_t seconds) {
  return seconds > INT32_MAX ? 0 : seconds;
}

char *words_elapsed(char *to, int room, uint32_t seconds) {
  seconds = not_before(seconds);
  unsigned minutes = seconds / 60;
  if (minutes == 0) snprintf(to, room, "%u s", (unsigned)seconds);
  else if (minutes < 60) snprintf(to, room, "%u min", minutes);
  else snprintf(to, room, "%u h %u min", minutes / 60, minutes % 60);
  return to;
}

char *words_age(char *to, int room, uint32_t seconds) {
  seconds = not_before(seconds);
  unsigned minutes = seconds / 60;
  if (seconds < 90) snprintf(to, room, "%u s ago", (unsigned)seconds);
  else if (minutes < 120) snprintf(to, room, "%u min ago", minutes);
  else if (minutes < 48 * 60) snprintf(to, room, "%u h ago", minutes / 60);
  else snprintf(to, room, "%u days ago", minutes / (24 * 60));
  return to;
}

char *words_clock(char *to, int room, int minutes_after_midnight, bool is_24h) {
  unsigned at = (minutes_after_midnight % 1440 + 1440) % 1440, hour = at / 60, minute = at % 60;
  if (is_24h) snprintf(to, room, "%02u:%02u", hour, minute);
  else snprintf(to, room, "%u:%02u %s", (hour + 11) % 12 + 1, minute, hour < 12 ? "am" : "pm");
  return to;
}

static int degrees(int32_t angle) {
  return (((angle & (TURN - 1)) * 360 + TURN / 2) / TURN) % 360;
}

const char *words_point(int32_t angle) {
  static const char points[][3] = { "N", "NE", "E", "SE", "S", "SW", "W", "NW" };
  return points[(degrees(angle) * 2 + 45) / 90 % 8];
}

char *words_bearing(char *to, int room, int32_t angle) {
  snprintf(to, room, "%03d° %s", degrees(angle), words_point(angle));
  return to;
}

// LINZ's sheets are 24 by 36 km, lettered without I and O, and cover AS04 to CK45. The
// figures are cut to 100 m, not rounded: they name the square.
char *words_sheet(char *to, int room, int32_t e, int32_t n) {
  static const char letters[] = "ABCDEFGHJKLMNPQRSTUVWXYZ";
  if (e < 1084000 || e >= 2092000 || n <= 4722000 || n > 6234000) {
    to[0] = 0;
    return to;
  }
  int column = (e - 988000) / 24000, row = (6810000 - n) / 36000;
  snprintf(to, room, "%c%c%02d %03d %03d", letters[row / 24], letters[row % 24], column, (int)(e / 100 % 1000), (int)(n / 100 % 1000));
  return to;
}

static char *side(char *to, int room, int32_t e5, char below, char above) {
  int v = abs(e5);
  snprintf(to, room, "%d.%05d° %c", v / 100000, v % 100000, e5 < 0 ? below : above);
  return to;
}

char *words_latitude(char *to, int room, int32_t lat_e5) {
  return side(to, room, lat_e5, 'S', 'N');
}

char *words_longitude(char *to, int room, int32_t lon_e5) {
  return side(to, room, lon_e5, 'W', 'E');
}
