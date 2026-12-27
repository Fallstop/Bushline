#include "check.h"
#include "walker.h"

// Following by the clock: the pace, rests, nights and a clock put right.

static void keeps_pace(double speed) {
  begin();
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  walk_along(&s_walk, &s_line, 0, 3000, speed);
  walk_rest(&s_walk, 1800);
  walk_along(&s_walk, &s_line, 3000, 6000, speed);
  Route *route = load();
  Follow follow;
  follow_start(&follow, route, NULL);
  Noise noise = { .seed = 5 };
  for (int t = 0; t < s_walk.count; t += 10) {
    Fix fix = walk_fix(&s_walk, t, 10, 10, &noise);
    follow_fix(&follow, &fix);
    if (t < 1500) SAME(follow.pace, PACE_ONE);
  }
  double expected = PACE_ONE * 6000 / speed / route_between(route, 0, 6000).seconds;
  NEAR(follow.pace, fmin(fmax(expected, 0.6 * PACE_ONE), 2 * PACE_ONE), 20);
  int plain = (route_between(route, follow.done, route->metres).seconds + 30) / 60;
  NEAR(follow.minutes_left, plain * follow.pace / 256.0, 1.5);
  free(route);
}

// A clock put right by minutes is not a fix that comes late.
static void clock_put_back(void) {
  begin();
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  Route *route = load();
  Follow follow;
  follow_start(&follow, route, NULL);
  Fix fix = fix_at(1000, 0, 3600), late = fix_at(980, 0, 3600 - 30), next = fix_at(1100, 0, 3600 - 300);
  CHECK(follow_fix(&follow, &fix) && !follow_fix(&follow, &late), "a late fix was taken");
  CHECK(follow_fix(&follow, &next), "no fix was taken after the clock was put back");
  NEAR(follow.done, 1100, 40);
  free(route);
}

// Back at a junction with no word from the phone on the way, and resting there.
static void rests_behind(void) {
  begin();
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  walk_along(&s_walk, &s_line, 0, 8000, 1.1);
  int left = s_walk.count;
  walk_along(&s_walk, &s_line, 8000, 6600, 1.1);
  int back = s_walk.count;
  walk_rest(&s_walk, 240);
  for (int every = 5; every <= 15; every += 5) {
    Route *route = load();
    Follow follow;
    follow_start(&follow, route, NULL);
    Noise noise = { .seed = every };
    for (int t = 0; t < s_walk.count; t += every) {
      if (t >= left && t < back) continue;
      Fix fix = walk_fix(&s_walk, t, every, 5, &noise);
      follow_fix(&follow, &fix);
      if (t >= back + 120) NEAR(follow.done, 6600, 40);
    }
    free(route);
  }
}

// The app shut at one hut and opened near the next, a night later: how fast it was walked is not known.
static void sleeps(void) {
  begin();
  line_copy(&s_line, KEPLER, COUNT(KEPLER), 1171811, 4958696);
  Route *route = load();
  Follow follow;
  follow_start(&follow, route, NULL);
  stroll(&follow, 0, 5000, 0, 0);
  int pace = follow.pace;
  CHECK(pace != PACE_ONE, "no pace after 5 km");
  stroll(&follow, whole() - 500, whole() - 500, 0, 5000 + 14 * 3600);
  NEAR(follow.done, whole() - 500, 40);
  SAME(follow.pace, pace);
  free(route);
}

// Looked at in the night and in the morning, and then not for hours: the night is still no part of the walk.
static void looks_at_night(void) {
  begin();
  line_copy(&s_line, TONGARIRO, COUNT(TONGARIRO), 1823098, 5663983);
  Route *route = load();
  Follow follow;
  follow_start(&follow, route, NULL);
  stroll(&follow, 0, 5000, 0, 0);
  for (int i = 1; i <= 3; i++) stroll(&follow, 5000, 5000, 3, 5000 + i * 5 * 3600);
  stroll(&follow, 17000, 17000, 0, 5000 + 15 * 3600 + 12000);
  NEAR(follow.pace, PACE_ONE * 17000.0 / route_between(route, 0, 17000).seconds, 4);
  free(route);
}

int main(void) {
  keeps_pace(1.0);
  keeps_pace(0.7);
  keeps_pace(0.3);
  keeps_pace(2.2);
  clock_put_back();
  rests_behind();
  sleeps();
  looks_at_night();
  return DONE();
}
