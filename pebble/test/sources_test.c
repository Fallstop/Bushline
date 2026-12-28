// The app's fetch.c and keep.c with a phone where one, the other or both have the map: it always comes whole.
#include "check.h"
#include "link/phone.h"
#include <sys/wait.h>
#include <unistd.h>

// As much more of the watch as app.c names.
typedef void *GFont, *LayerUpdateProc, *ClickConfigProvider;
typedef struct Window Window;
typedef struct { void *load; } WindowHandlers;
typedef int GTextAlignment, TimeUnits;
enum { MINUTE_UNIT };
static void tick_timer_service_subscribe(TimeUnits units, void (*done)(struct tm *, TimeUnits)) {}
static void backlight_service_subscribe(void (*done)(bool)) {}
static void app_event_loop(void) {}
#pragma GCC diagnostic ignored "-Wreturn-type"  // main has another name here
#define main app_main
#include "../app/src/c/app.c"
#undef main
#include "../app/src/c/keep.h"
#include "../common/c/cover.h"

void walk_fix(const Fix *fix) {}
bool walk_following(void) { return false; }
bool walk_recording(void) { return false; }
const Follow *walk_state(void) { abort(); }
bool ask_take(uint8_t type, const uint8_t *body, int length) { return false; }
bool map_screen_moving(void) { return false; }
void ui_open(void) {}
void ui_close(void) {}
void walk_open(void) {}
void walk_close(void) {}
void marks_open(void) {}
void map_screen_close(void) {}
void glance_leave(void) {}
void record_tell(void) {}

#define DRAWS (1u << ASK_TILES | 1u << ASK_KEEP)
#define CLOSE 7  // the levels that are drawn from what the app keeps
static const Side NONE = { .there = false }, SCRIPT = { .there = true, .ack = 30, .ready = 500, .answer = 150, .next = 60 },
  APP = { .there = true, .ack = 45, .ready = 600, .answer = 40, .next = 60, .answers = DRAWS };

// --- The map screen, as far as it asks for tiles

static MapView s_view;
static bool s_looking;
static void refresh(void) { if (s_looking) fetch_view(&s_view); }
static void on_map(void *context, const Event *event) {
  if (event->kind == EVENT_LINK) fetch_reset();
  if (event->kind == EVENT_LINK || event->kind == EVENT_TILES) refresh();
}
void map_screen_open(void) { app_listen(on_map, &s_view); }

static int missing(void) {
  TileKey keys[MAP_TILES];
  return map_missing(&s_view, keys);
}

static void look(int level, int e) {
  s_view = (MapView) { .level = level, .x = map_x(level, e), .y = map_y(level, 5250000), .bottom = SCREEN };
  s_looking = true;
  refresh();
}

// Positions come every few seconds, and with each the map is looked at anew.
static int whole(int most) {
  int from = g_now;
  while (missing() && g_now - from < most) {
    run(20);
    if (g_now % 3000 < 20) refresh();
  }
  CHECK(!missing(), "%d tiles missing after %d ms", missing(), most);
  return g_now - from;
}

static int kept(int most) {
  int from = g_now;
  while (!keep_state().done && g_now - from < most) run(100);
  KeepState k = keep_state();
  CHECK(k.done && k.lacks == NO_LEVEL, "not kept after %d s: %d%%", most / 1000, k.place);
  return (g_now - from) / 1000;
}

static void begin(Side script, Side app) {
  flash_erase();
  phone_open(script, app);
  init();
}

// --- What can come

static int pan(Side script, Side app, int *app_asked, int *script_asked) {
  begin(script, app);
  look(2, 1500000);
  whole(5000);
  run(3000);
  int sum = 0, asked = g_app.asked[ASK_TILES], other = g_script.asked[ASK_TILES];
  for (int i = 1; i <= 40; i++) {
    look(2, 1500000 + i * 160 * 8 * 4);
    sum += whole(3000);
    run(500);
  }
  *app_asked = g_app.asked[ASK_TILES] - asked;
  *script_asked = g_script.asked[ASK_TILES] - other;
  return sum / 40;
}

static void pans(void) {
  static const char *NAMES[] = { "the script alone", "the app has it", "the app lacks it", "the app lacks half" };
  Side lacks = APP, half;
  lacks.lacks = CLOSE;
  half = lacks;
  half.half = true;
  const Side *apps[] = { &NONE, &APP, &lacks, &half };
  for (int i = 0; i < 4; i++) {
    if (fork()) {
      int status;
      wait(&status);
      s_failed += status != 0;
      continue;
    }
    int app, script, ms = pan(SCRIPT, *apps[i], &app, &script);
    printf("  40 screens, %s: %d ms each, %d questions to the app and %d to the script\n", NAMES[i], ms, app, script);
    CHECK(app + script <= (i > 1 ? 2 : 1) * 80, "%d questions", app + script);
    CHECK(!fetch_failing(), "nothing failed");
    fflush(stdout);
    _exit(s_failed != 0);
  }
}

static void keeps(void) {
  Side half = APP;
  half.lacks = CLOSE;
  half.half = true;
  begin(SCRIPT, half);
  keep_around(1500000, 5250000, 5);
  printf("  5 km around, half of it from the app: %d s\n", kept(120000));
  SAME(g_app.asked[ASK_KEEP], (g_app.tiles + g_script.tiles + 15) / 16);
}

static void keeps_without_signal(void) {
  Side half = APP, off = SCRIPT;
  half.lacks = CLOSE;
  half.half = true;
  off.lacks = UINT32_MAX;
  begin(off, half);
  keep_around(1500000, 5250000, 5);
  run(25000);
  KeepState k = keep_state();
  CHECK(!k.done && k.waits && !strcmp(k.waits, "Waits for a signal"), "it says why: %s", k.waits);
  int had = k.place, tiles = g_app.tiles;
  CHECK(had > 50, "all that the app has is here: %d%%", had);
  // It does not ask without end.
  int asked = g_app.asked[ASK_KEEP];
  run(20 * 60000);
  printf("  %d%% with no signal, %d questions for that, and %d in 20 min after\n", had, asked, g_app.asked[ASK_KEEP] - asked);
  CHECK(keep_state().place == had && g_app.tiles == tiles, "and once");
  g_script.lacks = 0;
  keep_hurry();
  printf("  the rest %d s after the signal\n", kept(120000));
}

// Another place is to be kept, while the word on the last one's tiles is still to come.
static void keeps_another(void) {
  Side half = APP, off = SCRIPT;
  half.lacks = CLOSE;
  half.half = true;
  off.lacks = UINT32_MAX;
  begin(off, half);
  keep_around(1500000, 5250000, 5);
  while (!g_script.asked[ASK_KEEP]) run(10);
  run(130);  // that word comes before the new place is looked at
  keep_around(1700000, 5250000, 5);
  TileKey first;
  cover_place(&(Cover) { .keys = &first, .room = 1, .budget = store_keeps() }, 1700000, 5250000, 5);
  int asked = g_app.asked[ASK_KEEP];
  while (g_app.asked[ASK_KEEP] == asked) run(10);
  const uint8_t *name = g_sent.body;
  SAME(tile_key(name[0], name[1] | name[2] << 8, name[3] | name[4] << 8), first);
}

// Past the edge of what the app keeps and back, with no signal.
static void over_the_edge(void) {
  Side near = APP, off = SCRIPT;
  near.lacks = CLOSE;
  off.lacks = UINT32_MAX;
  begin(off, near);
  look(3, 1500000);
  whole(4000);
  run(9000);
  look(1, 1600000);
  run(2000);
  CHECK(missing() && fetch_failing(), "nobody has it");
  look(3, 1700000);
  int ms = whole(1000);
  printf("  back on kept ground %d ms\n", ms);
}

static void app_dies_as_it_keeps(void) {
  begin(SCRIPT, APP);
  keep_around(1500000, 5250000, 5);
  while (keep_state().place < 40) run(100);
  phone_dies(&g_app);
  printf("  the app dies when 40%% is here, and the rest is %d s after\n", kept(120000));
  CHECK(g_app.tiles && g_script.tiles, "both had a part");
}

static void no_script(void) {
  begin(NONE, APP);
  look(3, 1500000);
  whole(4000);
  keep_around(1500000, 5250000, 5);
  kept(120000);
}

// The app's map and the server's each have their edition: a change of who answers makes nothing old.
static void editions(void) {
  begin(SCRIPT, APP);
  look(3, 1500000);
  whole(4000);
  run(5000);
  phone_dies(&g_app);
  look(3, 1600000);
  whole(12000);
  look(3, 1500000);
  SAME(missing(), 0);
  phone_starts(&g_app);
  run(2000);
  SAME(missing(), 0);
  uint8_t news[9] = { PROTOCOL, 99, 9, 9, 9, DRAWS & 255, DRAWS >> 8 };
  phone_says(&g_app, 0, TELL_READY, news, sizeof news);
  run(1);
  CHECK(missing() > 4, "a new map of the app's");
  whole(4000);
}

static void any_day(void) {
  srand(s_view.top);
  Side app = APP, script = SCRIPT;
  app.lacks = rand() % 3 ? CLOSE : 0;
  app.half = rand() % 2;
  app.shy = rand() % 2;
  app.answer = 10 + rand() % 1000;
  script.answer = 50 + rand() % 2000;
  script.lacks = rand() % 3 ? 0 : UINT32_MAX;
  begin(script, app);
  if (rand() % 2) keep_around(1500000, 5250000, 3);
  for (int i = 0; i < 40; i++) {
    look(rand() % LEVELS, 1500000 + rand() % 20 * 1000);
    switch (rand() % 8) {
      case 0: if (g_app.dead) phone_starts(&g_app); else phone_dies(&g_app); break;
      case 1: g_app.mute = !g_app.mute; break;
      case 2: g_script.lacks = g_script.lacks ? 0 : UINT32_MAX; break;
      case 3: phone_connect(false); run(rand() % 9000); phone_connect(true); break;
      default: break;
    }
    run(rand() % 4000);
  }
  g_app.mute = false;
  g_script.lacks = 0;
  if (g_app.dead) phone_starts(&g_app);
  run(1000);
  keep_hurry();
  look(1, 1700000);
  whole(40000);
  if (keep_state().km) kept(1500000);
}

int main(void) {
  static void (*const ALL[])(void) = { pans, keeps, keeps_without_signal, keeps_another, over_the_edge, app_dies_as_it_keeps, no_script, editions };
  enum { CASES = sizeof ALL / sizeof ALL[0] };
  g_free = 1 << 24;
  // Each on a watch that has just started, and eight at a time.
  int status;
  for (int i = 0; i < CASES + 400; i++) {
    fflush(stdout);
    if (fork()) {
      if (i >= 8 && wait(&status) > 0) s_failed += status != 0;
      continue;
    }
    s_view.top = i;
    s_failed = 0;
    if (i < CASES) ALL[i]();
    else any_day();
    if (s_failed) printf("day %d\n", i);
    fflush(stdout);
    _exit(s_failed != 0);
  }
  while (wait(&status) > 0) s_failed += status != 0;
  return DONE();
}
