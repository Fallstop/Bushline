// The app's walk.c, on made-up walks: what it says, and what it does not.
#include "check.h"
#include "pebble.h"
#include "sim.h"
#include "walks.h"
#include <math.h>
#pragma GCC diagnostic ignored "-Wunused-parameter"

typedef struct AppTimer AppTimer;
static time_t s_now = 1700000000;
static char s_said[400];  // everything it said, with a ! after what was urgent
static bool s_urgent, s_turn;

const char *walk_notice(void);
static AppTimer *app_timer_register(uint32_t ms, void (*done)(void *), void *context) {
  strcat(strcat(strcat(s_said, s_said[0] ? ", " : ""), walk_notice()), s_urgent ? "!" : "");
  return NULL;
}
static void app_timer_cancel(AppTimer *timer) {}
static void vibes_double_pulse(void) { s_urgent = true; }
static void vibes_short_pulse(void) { s_urgent = false; }

#undef malloc
#undef free
#define time(to) s_now
#define walk_fix walk_take  // sim.h has another
#include "../app/src/c/walk.c"

Here g_here;
Settings g_settings;
bool here_known(void) { return g_here.fix.time && g_here.fix.e; }
bool here_stale(void) { return s_now - g_here.fix.time > 90; }
void app_listen(Listener listener, void *context) {}
void app_poke(void) {}
void app_tell(EventKind kind) {}
void record_tell(void) {}
bool daylight_turn_now(void) { return s_turn; }

#define SAID(want) do { READS(s_said, want); s_said[0] = 0; } while (0)
#define HOUR 3600

static Line s_line;
static Walk s_walk;
static uint8_t s_blob[8192];
static int s_length;
static double s_whole;

static void stand(double e, double n) {
  g_here.fix = (Fix) { .e = lround(e), .n = lround(n), .time = s_now += 10, .accuracy = 6, .height = 400 };
  walk_take(&g_here.fix);
}

static void walk(double from, double to) {
  s_walk.count = 0;
  walk_along(&s_walk, &s_line, from, to, 1.1);
  for (int t = 0; t < s_walk.count; t += 10) stand(s_walk.at[t].x, s_walk.at[t].y);
}

static void stray(double east, double north, double speed) {
  double e = g_here.fix.e, n = g_here.fix.n;
  int steps = hypot(east, north) / speed / 10;
  for (int i = 1; i <= steps; i++) stand(e + east * i / steps, n + north * i / steps);
}

static void reopen(int seconds) {
  walk_close();
  s_now += seconds;
  walk_open();
}

static void begin(void) {
  walk_stop_following();
  if (!walk_follow(s_blob, s_length)) abort();
  s_said[0] = 0;
}

static void hut_to_hut(void) {
  begin();
  walk(0, s_whole);
  SAID("Shelter, You are there");
  // To the water and back, and home the same way.
  stray(0, -150, 1.1);
  stray(0, 150, 1.1);
  SAID("");
  walk_turn_round();
  walk(s_whole, 0);
  SAID("Shelter, You are there");
  // Whoever joins it halfway has passed nothing.
  begin();
  walk(5000, 5500);
  SAID("");
}

static void off_it(void) {
  begin();
  walk(0, 6000);
  SAID("Shelter");
  int32_t e = g_here.fix.e, n = g_here.fix.n;
  stray(-280, 0, 1.1);
  SAID("Off the route!");
  stray(-300, 0, 1.1);
  SAID("Off the route!");
  // It is known where the route is before there is a new position.
  int32_t away = walk_state()->away;
  CHECK(away > 200, "%d m away", (int)away);
  reopen(HOUR);
  SAME(walk_state()->away, away);
  stand(e, n);
  SAID("Back on the route");
  stray(-150, 0, 1.1);
  SAID("Off the route!");
  stray(-9000, 0, 14);
  SAID("");
  // Nor does a clock put back keep it from being told.
  begin();
  walk(0, 3000);
  stray(-280, 0, 1.1);
  s_now -= HOUR;
  stray(-300, 0, 1.1);
  SAID("Off the route!, Off the route!");
}

static void lets_go(void) {
  begin();
  walk(0, s_whole);
  stray(0, -900, 5);
  CHECK(walk_following(), "let go too near");
  stray(0, -300, 5);
  CHECK(!walk_following(), "never let go");
  begin();
  walk(0, s_whole);
  reopen(20 * HOUR);
  CHECK(walk_following(), "let go the same day");
  reopen(5 * HOUR);
  CHECK(!walk_following(), "kept for another day");
  begin();
  walk(0, 3000);
  reopen(6 * 24 * HOUR);
  CHECK(walk_following(), "let go in a week");
  // Far away is not walking it.
  stand(1700000, 5600000);
  reopen(30 * HOUR);
  CHECK(!walk_following(), "kept for longer than a week");
  s_said[0] = 0;
  // One not yet begun has no day to go by.
  g_here.fix.time = 0;
  begin();
  reopen(30 * 24 * HOUR);
  CHECK(walk_following(), "let go before it began");
}

static void no_flash(void) {
  walk_stop_following();
  flash_erase();
  g_flash.most = 700;
  CHECK(walk_follow(s_blob, s_length) && walk_following(), "not followed");
  walk(0, 1000);
  SAID("Watch full: stay in app!");
  g_flash.most = 1 << 20;
  reopen(60);
  CHECK(!walk_following(), "followed half a route");
}

static const Event MINUTE = { .kind = EVENT_MINUTE };

static void minutes(int count) {
  for (; count--; s_now += 50) {
    on_event(NULL, &MINUTE);
    stand(g_here.fix.e, g_here.fix.n);
  }
}

static void recording(void) {
  walk_stop_following();
  g_here.fix = (Fix) { .time = s_now };
  walk_record();
  SAID("Cannot record here!");
  CHECK(!walk_recording(), "recording nowhere");
  stand(1171811, 4958696);
  walk_record();
  walk_pause(true);
  walk_pause(false);
  SAID("Recording, Paused, Recording");
  // Five minutes with no position are told, and not a clock put forward.
  s_now += 600;
  on_event(NULL, &MINUTE);
  SAID("");
  for (int i = 0; i < 9; i++) on_event(NULL, &MINUTE);
  SAID("No position for 5 min!");
  stand(1171811, 4958696);
  SAID("Recording again");
  // Told once, and not again when it goes on.
  minutes(4);
  SAID("");
  s_turn = true;
  minutes(5);
  SAID("Turn back for daylight!");
  reopen(60);
  minutes(5);
  s_said[0] = 0;
  walk_end_recording();
  g_settings.quiet = true;
  walk_record();
  s_said[0] = 0;
  minutes(4);
  SAID("");
  walk_end_recording();
}

int main(void) {
  printf("a walk\n");
  flash_erase();
  line_copy(&s_line, KEPLER, sizeof KEPLER / sizeof *KEPLER, 1171811, 4958696);
  s_whole = s_line.at[s_line.count - 1].along;
  const Stop stops[] = { { 0, 0, "Luxmore Hut" }, { 4000, 10, "Shelter" }, { s_whole, 0, "Iris Burn Hut" } };
  s_length = route_encode(&s_line, stops, 3, NULL, 0, s_blob);
  hut_to_hut();
  off_it();
  lets_go();
  no_flash();
  recording();
  return DONE();
}
