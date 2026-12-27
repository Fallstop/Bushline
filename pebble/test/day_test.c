#include "../common/c/day.h"
#include "../common/c/steer.h"
#include "check.h"
#include "sim.h"
#include "walks.h"
#include <stdlib.h>
#include <time.h>

#define COUNT(a) (int)(sizeof(a) / sizeof(a)[0])
#define HOUR 3600

// Any time zone's clock, by hand: seconds since 1970 of a UTC date and time.
static uint32_t utc(int year, int month, int day, int hour, int minute) {
  struct tm t = { .tm_year = year - 1900, .tm_mon = month - 1, .tm_mday = day, .tm_hour = hour, .tm_min = minute };
  return timegm(&t);
}

static int minute_of(uint32_t t, int east) { return (t + east) / 60 % 1440; }

static void sun(void) {
  const int lat = -4503000, lon = 16866000, summer = 13 * HOUR, winter = 12 * HOUR;
  Day day;
  // Queenstown, 22 December 2026: sunrise 5:55, sunset 21:32, dark 22:10. Noon there is 23:00 the day before in London.
  uint32_t noon = utc(2026, 12, 21, 23, 0);
  CHECK(day_at(&day, noon, lat, lon, summer) && day.light, "no day at noon");
  NEAR(minute_of(day.sunrise, summer), 355, 1);
  NEAR(minute_of(day.sunset, summer), 1292, 1);
  NEAR(minute_of(day.dark, summer), 1330, 1);
  NEAR(minute_of(day.dawn, summer), 317, 2);
  // Every minute of three days, and each has one state, and all in order.
  for (int i = -1440; i < 2880; i++) {
    uint32_t now = noon + i * 60;
    CHECK(day_at(&day, now, lat, lon, summer), "nothing at %d", i);
    if (day.light) CHECK(day.dawn <= now && now < day.dark && day.dawn < day.sunrise && day.sunrise < day.sunset && day.sunset < day.dark, "day out of order at %d", i);
    else CHECK(day.sunset < day.dark && day.dark <= now && now < day.dawn && day.dawn < day.sunrise && day.dawn - day.dark < 9 * HOUR, "night out of order at %d", i);
  }
  // Clocks go back on 5 April 2027 at 3:00, 14:00 UTC the day before. The sun does not mind.
  uint32_t before = utc(2027, 4, 3, 13, 0), after = utc(2027, 4, 3, 15, 0);
  Day one, two;
  day_at(&one, before, lat, lon, summer);
  day_at(&two, after, lat, lon, winter);
  CHECK(!one.light && !two.light, "light in the middle of the night");
  NEAR((int)(two.dawn - one.dawn), 0, 60);
  NEAR((int)(two.dark - one.dark), 0, 60);
  // The Chathams, 45 minutes on, and over the date line.
  CHECK(day_at(&day, utc(2026, 12, 21, 23, 0), -4395000, -17656000, 13 * HOUR + 45 * 60) && day.light, "no day on the Chathams");
  NEAR(minute_of(day.sunset, 13 * HOUR + 45 * 60), 1274, 1);
  // London in midsummer, and dark after midnight in Edinburgh's.
  CHECK(day_at(&day, utc(2027, 6, 21, 11, 0), 5150000, -13000, HOUR) && day.light, "no day in London");
  CHECK(day_at(&day, utc(2027, 6, 21, 11, 0), 5990000, -130000, HOUR) && day.dark > day.sunset && day.dark - day.sunset < 3 * HOUR, "Shetland");
  CHECK(!day_at(&day, noon, 7800000, 1500000, HOUR), "a day in the polar night");
}

static bool nothing(int slot, const void *data, int length) { return (void)slot, (void)data, (void)length, true; }

static Line s_line;
static Walk s_walk;
static Track s_track;
static uint8_t s_blob[8192];

static void lay(const int (*points)[3], int count, double e, double n) {
  s_line.count = s_walk.count = 0;
  line_copy(&s_line, points, count, e, n);
}

// Out along a line at a steady pace, a rest, and back.
static void out_and_back(const char *name, double metres, double speed) {
  Noise noise = { .seed = 7 };
  DayReturn r;
  walk_along(&s_walk, &s_line, 0, metres, speed);
  int turned = s_walk.count;
  walk_rest(&s_walk, 1200);
  walk_along(&s_walk, &s_line, metres, 0, speed);
  uint32_t by = walk_fix(&s_walk, 0, 12, 8, &noise).time + 12 * HOUR;
  track_start(&s_track, nothing, by - 12 * HOUR);
  int told = 0, low = INT32_MAX, high = 0;
  for (int t = 0; t < s_walk.count; t += 12) {
    Fix fix = walk_fix(&s_walk, t, 12, 8, &noise);
    track_fix(&s_track, &fix);
    if (t % 600 || !day_return(&s_track, fix.e, fix.n, fix.time, by, &r)) continue;
    int left = r.back - fix.time, true_left = t < turned ? t : s_walk.count - t;
    if (t < turned) {
      CHECK(!r.returning, "%s: turned already at %d s", name, t);
      CHECK(r.turn <= by && r.turn >= fix.time, "%s: turn at %d s is wrong", name, t);
      if (t > turned / 4) {
        if ((int)r.turn < low) low = r.turn;
        if ((int)r.turn > high) high = r.turn;
      }
    } else if (true_left < s_walk.count - turned - 1200 - 600 / speed && true_left > 900) {
      CHECK(r.returning, "%s: not on the way back at %d of %d s", name, t, s_walk.count);
      told++;
    }
    CHECK(left > true_left * 6 / 10 - 60 && left < true_left * 16 / 10 + 300, "%s: %d s back at %d s, not %d", name, left, t, true_left);
  }
  CHECK(told > 2, "%s: never on the way back", name);
  // The time to turn stays put while walking on, or it would be no use as a promise.
  CHECK(high - low < 25 * 60, "%s: turn wandered %d min", name, (high - low) / 60);
  printf("  %s: turn within %d min all the way out\n", name, (high - low) / 60);
}

static void way_back(void) {
  lay(KEPLER, COUNT(KEPLER), 1171811, 4958696);
  out_and_back("Kepler", 7000, 0.8);
  lay(TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  out_and_back("Tongariro", 9000, 1);
  DayReturn r;
  track_start(&s_track, nothing, 1700000000);
  CHECK(!day_return(&s_track, 0, 0, 1700000000, 1700010000, &r), "a way back from nowhere");
}

static void goals(void) {
  lay(TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  static const Stop STOPS[] = { { 5000, 0, "First Hut" }, { 9000, 3, "A saddle" }, { 14000, 0, "Second Hut" } };
  Route *route = route_load(s_blob, route_encode(&s_line, STOPS, COUNT(STOPS), NULL, 0, s_blob));
  if (!route) abort();
  Follow follow;
  DayGoal goal;
  const uint32_t now = 1700000000;
  follow_start(&follow, route, NULL);
  CHECK(!day_goal(&follow, now, now + 9 * HOUR, &goal), "a goal before the start");
  Fix fix = { 1823098, 5663983, now, 8, 1127 };
  follow_fix(&follow, &fix);
  SAME(follow.state, FOLLOW_ON);
  int whole = follow.minutes_left * 60;
  CHECK(day_goal(&follow, now, now + whole + 60, &goal), "no goal");
  READS(goal.name, "Finish");
  SAME(goal.at - now, whole);
  CHECK(!goal.last, "the end is not a stop on the way");
  day_goal(&follow, now, now + whole - 60, &goal);
  READS(goal.name, "Second Hut");
  CHECK(goal.last, "not said to be the last");
  CHECK(goal.at < now + whole - 60, "at the hut after dark");
  day_goal(&follow, now, now + whole / 2, &goal);
  READS(goal.name, "First Hut");
  day_goal(&follow, now, now + 60, &goal);
  READS(goal.name, "First Hut");
  CHECK(goal.at > now + 60 && !goal.last, "at the hut too soon");
  // At a hut in the evening it is the one to stay in, on either side of its door.
  for (int by = -60; by <= 60; by += 60) {
    follow.done = 5000 + by;
    day_goal(&follow, now, now + 60, &goal);
    READS(goal.name, "First Hut");
    CHECK(goal.at == now && goal.last, "%d m from the hut it is still to be reached", by);
  }
  day_goal(&follow, now, now + whole / 2, &goal);
  READS(goal.name, "Second Hut");
  free(route);
}

static void steering(void) {
  const int32_t quarter = TRIG_MAX_ANGLE / 4;
  SAME(steer_turn(0, quarter), quarter);
  SAME(steer_turn(100, TRIG_MAX_ANGLE - 100), -200);
  SAME(steer_turn(TRIG_MAX_ANGLE - 100, 100), 200);
  NEAR(steer_aside(50, 1000, 0), 50, 1);
  NEAR(steer_aside(1000, 50, quarter), -50, 1);
  NEAR(steer_aside(-40, -900, 2 * quarter), 40, 1);
  NEAR(steer_aside(700, 700, quarter / 2), 0, 1);
}

int main(void) {
  printf("daylight\n");
  sun();
  way_back();
  goals();
  steering();
  return DONE();
}
