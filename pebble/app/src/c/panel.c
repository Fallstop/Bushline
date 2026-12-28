#include "panel.h"
#include "app.h"
#include "phone.h"
#include "profile.h"
#include "ui.h"
#include "walk.h"
#include "when.h"

#define CLOSED_NEAR 500  // metres
#define AT 50            // metres: as near as a fix can tell
#define NAME_Y 171

// What it says, from the top down.
typedef struct {
  const char *name;
  char own[WORDS_ROOM];  // for a name that is made up here
  char figure[WORDS_ROOM];
  bool off;              // the figure is of something gone wrong
  char under[WORDS_ROOM];
  bool warn;
} Page;

bool panel_shown(void) { return walk_following() || walk_shown(); }

// When we will be there, or how old the figures are that say so.
static void put_time(Page *p, const Follow *f, uint32_t seconds) {
  uint32_t then = f->memory.time;
  int age = time(NULL) - then;
  p->warn = age > STALE;
  if (p->warn) words_age(p->under, sizeof p->under, age);
  else if (seconds < A_DAY) when_clock(p->under, sizeof p->under, then + seconds);
}

static void put_closed(Page *p, int32_t metres) {
  char far[WORDS_ROOM];
  p->warn = true;
  if (metres) snprintf(p->under, sizeof p->under, "Closed in %s", words_distance_coarse(far, sizeof far, metres));
  else strcpy(p->under, "Closed here");
}

// The straight way there from here.
static void fill_place(Page *p, const char *name, int32_t e, int32_t n) {
  p->name = name;
  if (!here_known()) return;
  here_to(p->figure, sizeof p->figure, e, n);
  p->warn = here_doubt(p->under, sizeof p->under);
}

static void fill_along(Page *p, const Follow *f, int32_t along) {
  bool back = along < f->done;
  RouteLeg leg = back ? route_between(f->route, along, f->done) : route_between(f->route, f->done, along);
  int climb = back ? leg.descent : leg.climb;
  char up[WORDS_ROOM];
  p->name = p->own;
  // Under that it is the height of the ground that is out, not a climb.
  snprintf(p->own, sizeof p->own, climb < 20 ? "%s" : "%s, %s up", back ? "Behind" : "Ahead", words_climb(up, sizeof up, climb));
  words_distance_coarse(p->figure, sizeof p->figure, leg.metres);
  if (route_mark(f->route, along) == MARK_CLOSED) put_closed(p, 0);
  // The times of the route are for the way it goes.
  else if (!back && f->state == FOLLOW_ON) put_time(p, f, share(leg.seconds, PACE_ONE, f->pace));
}

static void fill_following(Page *p, const Follow *f) {
  const RouteStop *stop = f->next_stop >= 0 ? &f->route->stops[f->next_stop] : NULL;
  if (f->state != FOLLOW_ON) {
    // Once there, one walks about.
    if (f->arrived && stop) {
      RouteSpot end = route_at(f->route, stop->along);
      fill_place(p, stop->name, end.e, end.n);
    } else {
      fill_place(p, "To the route", f->near_e, f->near_n);
    }
    p->off = f->state == FOLLOW_OFF && !f->arrived;
    return;
  }
  p->name = stop ? stop->name : f->route->name;
  words_distance_coarse(p->figure, sizeof p->figure, stop ? f->next_metres : f->left);
  if (f->closed_ahead >= 0 && f->closed_ahead < CLOSED_NEAR) put_closed(p, f->closed_ahead);
  else if (stop && stop->aside && f->next_metres < AT) strcpy(p->under, "Side track");
  else put_time(p, f, (stop ? f->next_minutes : f->minutes_left) * 60);
}

static void fill_recording(Page *p, const WalkShown *walk) {
  uint32_t now = time(NULL);
  p->name = words_elapsed(p->own, sizeof p->own, (walk->old ? walk->old : now) - walk->started);
  words_distance(p->figure, sizeof p->figure, walk->metres);
  p->warn = walk->paused || walk->old;
  // What the phone last said of its walk may no longer be so.
  if (walk->old) words_age(p->under, sizeof p->under, now - walk->old);
  else if (walk->paused) strcpy(p->under, "Paused");
  else if (walk->by) strcpy(p->under, "Recording");
  else strcat(words_climb(p->under, sizeof p->under, walk_track()->totals.climb), " up");
}

void panel_draw(GContext *ctx, const Look *look) {
  const Follow *f = walk_state();
  bool on_pin = look->pin && look->pin_e == look->focus_e && look->pin_n == look->focus_n;
  Page p = { .warn = false };
  if (look->ahead >= 0) fill_along(&p, f, look->ahead);
  else if (look->away) fill_place(&p, on_pin ? look->pin : "The cross", look->focus_e, look->focus_n);
  else if (f) fill_following(&p, f);
  else fill_recording(&p, walk_shown());

  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(0, PANEL_TOP, SCREEN, SCREEN - PANEL_TOP), 0, GCornerNone);
  // The edge between the map and the panel is a ruler of the ground.
  int left, width = ui_chord(PANEL_TOP + 9, 4, &left);
  ui_rule(ctx, 0, PANEL_TOP, SCREEN, GColorBlack);
  for (int i = 0; LOOK_TICK(i) <= width; i++) {
    graphics_fill_rect(ctx, GRect(left + LOOK_TICK(i), PANEL_TOP, i % 5 ? 1 : 2, i % 5 ? 5 : 9), 0, GCornerNone);
  }
  ui_middle(ctx, ui_fit(p.name, ui_chord(NAME_Y + 14, 6, &left)), p.name, NAME_Y, GColorBlack);
  ui_middle(ctx, g_big, p.figure, 191, p.off ? COLOUR_MARK : GColorBlack);
  ui_middle(ctx, p.warn ? ui_fit(p.under, 124) : g_body, p.under, 226, p.warn ? COLOUR_WARN : GColorBlack);
}
