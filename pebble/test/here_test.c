// The app's app.c: which positions are taken, which way they say we go, and how often they are asked for.
#include "check.h"
#include "pebble.h"
#pragma GCC diagnostic ignored "-Wunused-parameter"
#pragma GCC diagnostic ignored "-Wreturn-type"  // main has another name here
#undef malloc
#undef free

// As much more of the watch as the file names.
typedef void *GFont, *LayerUpdateProc, *ClickConfigProvider;
typedef struct Window Window;
typedef struct { void *load; } WindowHandlers;
typedef int GTextAlignment, TimeUnits;
typedef struct AppTimer AppTimer;
enum { MINUTE_UNIT };
static void (*s_doze)(void *);
static int s_doze_ms;
static AppTimer *app_timer_register(uint32_t ms, void (*done)(void *), void *context) {
  s_doze = done;
  s_doze_ms = ms;
  return (AppTimer *)&s_doze;
}
static bool app_timer_reschedule(AppTimer *timer, uint32_t ms) { return s_doze_ms = ms, true; }
static void tick_timer_service_subscribe(TimeUnits units, void (*done)(struct tm *, TimeUnits)) {}
static void backlight_service_subscribe(void (*done)(bool)) {}
static void app_event_loop(void) {}

static time_t s_now = 1700000000;
#define time(to) s_now
#define main app_main
#include "../app/src/c/app.c"
#undef main

static Fix s_walked[8];
static int s_walks, s_asked;
static bool s_going;
void walk_fix(const Fix *fix) { s_walked[s_walks++] = *fix; }
bool walk_following(void) { return s_going; }
bool walk_recording(void) { return false; }
void link_send(uint8_t type, const void *body, int length) { s_asked = ((const uint8_t *)body)[1]; }
LinkState link_state(void) { return LINK_THERE; }
bool link_by_app(uint8_t type) { return false; }
void link_came(const uint8_t *tile) {}
bool ask_take(uint8_t type, const uint8_t *body, int length) { return false; }
bool map_screen_moving(void) { return false; }
void link_open(int inbox, LinkTake take, void (*change)(void)) {}
void link_close(void) {}
void ui_open(void) {}
void ui_close(void) {}
void walk_open(void) {}
void walk_close(void) {}
void marks_open(void) {}
void keep_open(void) {}
void map_screen_open(void) {}
void map_screen_close(void) {}
void glance_leave(void) {}
void record_tell(void) {}
void fetch_came(TileKey key) {}
void fetch_failed(void) {}

static Here at(int after, int32_t e) {
  return (Here) { .fix = { .e = e, .n = 5000000, .time = s_now + after, .accuracy = 8 }, .speed = 140, .course = 0x4000, .lat_e5 = -4290000, .lon_e5 = 17156000 };
}

static void positions(void) {
  Here three[] = { at(-24, 1500000), at(-12, 1500010), at(0, 1500020) };
  take(TELL_FIX, (uint8_t *)three, sizeof three);
  SAME(s_walks, 3);
  SAME(s_walked[0].e, 1500000);
  SAME(g_here.fix.e, 1500020);
  // One from before the last is of no use, and must not take us back.
  take(TELL_FIX, (uint8_t *)three, sizeof three);
  SAME(s_walks, 4);
  SAME(g_here.fix.e, 1500020);
  // But a clock that was an hour fast is put right.
  Here right = at(-3600, 1500030);
  take(TELL_FIX, (uint8_t *)&right, sizeof right);
  SAME(g_here.fix.e, 1500030);
}

static void course(void) {
  g_here = at(0, 1500000);
  // At Arthur's Pass grid north is 1 degree east of true north.
  NEAR(here_course() * 360.0 / 65536, 89.02, 0.05);
  // The Chathams are off the map, and have no grid.
  g_here.fix.e = 0;
  g_here.lon_e5 = -17655000;
  SAME(here_course(), 0x4000);
  g_here.speed = 20;
  SAME(here_course(), -1);
}

static void rates(void) {
  s_going = true;
  app_poke();
  SAME(s_asked, 3);
  SAME(s_doze_ms, 60000);
  // The light goes on at a press too, and takes nothing off that.
  on_light(true);
  SAME(s_doze_ms, 60000);
  s_doze(NULL);
  SAME(s_asked, 12);
  on_light(true);
  SAME(s_asked, 3);
  SAME(s_doze_ms, 20000);
}

int main(void) {
  printf("here\n");
  positions();
  course();
  rates();
  return DONE();
}
