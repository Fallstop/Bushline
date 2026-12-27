#include "daylight.h"
#include "app.h"
#include "common/day.h"
#include "common/words.h"
#include "places.h"
#include "ui.h"
#include "walk.h"
#include "when.h"

#define SPARE 3600    // seconds to be back before dark
#define OLD 300       // seconds: a position that says nothing of the way home
#define LEFT 18
#define WIDE (SCREEN - 2 * LEFT)

static Window *s_window;

static void bar(GContext *ctx, int from, int to, int y, int high, GColor colour) {
  graphics_context_set_fill_color(ctx, colour);
  graphics_fill_rect(ctx, GRect(from, y, to - from, high), 0, GCornerNone);
}

// The hours from first light to dark, or the other way at night, as a ruler with what
// is left of them inked in.
typedef struct {
  GContext *ctx;
  int y;
  uint32_t from, to;
} Hours;

static int along(const Hours *h, uint32_t t) { return LEFT + (int)(t - h->from) * WIDE / (int)(h->to - h->from); }

static void pointer(const Hours *h, uint32_t t, GColor colour) {
  int x = along(h, t);
  for (int i = 0; i < 9; i++) bar(h->ctx, x - i / 2 - 1, x + i / 2 + 1, h->y - 8 - i, 1, colour);
}

// `turn` is a time to mark on it, or 0.
static void ruler(GContext *ctx, int y, const Day *day, uint32_t now, uint32_t turn) {
  Hours h = { ctx, y, day->dark, day->dawn };
  if (day->light) h.from = day->dawn, h.to = day->dark;
  int x = along(&h, now);
  bar(ctx, x, LEFT + WIDE, y - 7, 7, day->light ? GColorDarkGray : GColorBlack);
  if (day->light && now < day->sunset) bar(ctx, along(&h, now > day->sunrise ? now : day->sunrise), along(&h, day->sunset), y - 7, 7, GColorChromeYellow);
  bar(ctx, LEFT, LEFT + WIDE, y, 1, GColorBlack);
  time_t t = h.from;
  for (t += 3600 - localtime(&t)->tm_min * 60; t < (time_t)h.to; t += 3600) {
    int hour = localtime(&t)->tm_hour, at = along(&h, t);
    bool major = hour % 3 == 0;
    bar(ctx, at, at + (major ? 2 : 1), y, major ? 10 : 6, major ? GColorBlack : GColorDarkGray);
    if (!major || at < LEFT + 8 || at > LEFT + WIDE - 8) continue;
    char text[4];
    snprintf(text, sizeof text, "%d", clock_is_24h_style() ? hour : (hour + 11) % 12 + 1);
    ui_line(ctx, g_mono, text, at - 14, y + 13, 30, GTextAlignmentCenter, GColorBlack);
  }
  if (turn) pointer(&h, turn, GColorBlack);
  pointer(&h, now, COLOUR_MARK);
  bar(ctx, x - 1, x + 1, y - 8, 18, COLOUR_MARK);
}

// What the walk makes of the light: two lines, the first the one to act on.
typedef struct {
  char what[48], why[48];
  bool warn;
  bool now;       // it is past the time to turn back
  uint32_t turn;
} Advice;

static void advise(const Day *day, uint32_t now, Advice *a) {
  char far[WORDS_ROOM], at[WORDS_ROOM];
  uint32_t then, by = day->dark - SPARE;
  DayGoal goal;
  DayReturn r;
  const Follow *f = walk_state();
  if (!day->light || !here_known() || !(f || walk_recording())) return;
  if (here_age() > OLD) a->warn = place_doubt(a->what, sizeof a->what);
  if (a->warn || g_here.fix.accuracy > WALK_ROUGH) return;
  bool ahead = f && day_goal(f, now, day->dark, &goal);
  bool back = walk_recording() && day_return(walk_track(), g_here.fix.e, g_here.fix.n, now, by, &r);
  // Once there, only who is walking back has a way to go.
  if (f && f->arrived && !(back && r.returning)) return;
  // With nowhere ahead to be by dark, what matters is when to give it up.
  if (ahead && (goal.at <= day->dark || !back || r.returning || r.back >= goal.at)) {
    then = goal.at;
    snprintf(a->what, sizeof a->what, "%s", goal.name);
    snprintf(a->why, sizeof a->why, goal.last ? "%s, last before dark" : "%s, ", when_bare(at, WORDS_ROOM, then));
    if (goal.last) return;
  } else {
    if (!back) return;
    then = r.back;
    if (r.returning) {
      snprintf(a->what, sizeof a->what, "Back at %s", when_clock(at, WORDS_ROOM, then));
    } else if (then <= by) {
      a->turn = r.turn;
      snprintf(a->what, sizeof a->what, "Turn back by %s", when_clock(at, WORDS_ROOM, r.turn));
      if (ahead) snprintf(a->why, sizeof a->why, "or %s in the dark", words_walk(far, sizeof far, (goal.at - day->dark) / 60));
      else strcpy(a->why, "to have 1 h spare");
      return;
    } else {
      a->warn = a->now = true;
      strcpy(a->what, "Turn back now");
      if (then > day->dark) strcpy(a->why, "Back ");
    }
  }
  int32_t late = then - day->dark, off = abs(late) / 60;
  if (late > 0) a->warn = true;
  int n = strlen(a->why);
  snprintf(a->why + n, sizeof a->why - n, "%s %s", off < 60 ? words_elapsed(far, sizeof far, off * 60) : words_walk(far, sizeof far, off), late > 0 ? "after dark" : "to spare");
}

bool daylight_turn_now(void) {
  time_t now = time(NULL);
  Day day;
  Advice advice = { .now = false };
  if (day_at(&day, now, g_here.lat_e5, g_here.lon_e5, localtime(&now)->tm_gmtoff)) advise(&day, now, &advice);
  return advice.now;
}

static void draw(Layer *layer, GContext *ctx) {
  ui_paper(ctx);
  // With no position yet, Wellington.
  int32_t lat = -4129000, lon = 17478000;
  if (g_here.fix.time) lat = g_here.lat_e5, lon = g_here.lon_e5;
  time_t now = time(NULL);
  Day day;
  if (!day_at(&day, now, lat, lon, localtime(&now)->tm_gmtoff)) {
    ui_middle(ctx, g_head, "No sunset here today", 120, GColorBlack);
    return;
  }
  Advice advice = { .turn = 0 };
  advise(&day, now, &advice);
  if (!g_here.fix.time) strcpy(advice.what, "Times for Wellington");
  char big[WORDS_ROOM], a[WORDS_ROOM], b[WORDS_ROOM];
  int y = advice.what[0] ? 24 : 44;
  uint32_t end = day.light ? day.dark : day.dawn;
  GColor ink = advice.warn ? COLOUR_WARN : GColorBlack;
  Readout times[] = { { "sunset", when_clock(a, WORDS_ROOM, day.sunset) }, { "dark", when_clock(b, WORDS_ROOM, end) } };
  if (!day.light) times[0] = (Readout) { "first light", b }, times[1] = (Readout) { "sunrise", when_clock(a, WORDS_ROOM, day.sunrise) };
  ui_middle(ctx, g_bold, day.light ? "Dark in" : "Light in", y, GColorBlack);
  ui_middle(ctx, g_big, words_elapsed(big, sizeof big, end - now + 59), y + 19, GColorBlack);
  ruler(ctx, y + 78, &day, now, advice.turn);
  ui_readouts(ctx, y + 110, times, 2, GColorBlack);
  ui_middle(ctx, g_bold, advice.what, y + 162, ink);
  ui_middle(ctx, g_body, advice.why, y + 181, ink);
}

static void on_event(void *context, const Event *event) { layer_mark_dirty(window_get_root_layer(s_window)); }
static void appear(Window *window) { app_listen(on_event, s_window = window); }
static void disappear(Window *window) { app_unlisten(s_window); }
static void unload(Window *window) {
  window_destroy(window);
  s_window = NULL;
}

void daylight_push(void) {
  if (s_window) return;
  s_window = ui_screen(draw, NULL, (WindowHandlers) { .appear = appear, .disappear = disappear, .unload = unload });
}
