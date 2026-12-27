#include "app.h"
#include "map_screen.h"
#include "map_words.h"
#include "places.h"
#include "profile.h"
#include "routes.h"
#include "ui.h"
#include "walk.h"
#include "when.h"

#define PROFILE_HIGH 150
#define HERE 50  // metres: as near as a fix can tell

static List *s_list;
static int s_chosen;

static int first(const Follow *f) { return f->next_stop < 0 ? f->route->stop_count : f->next_stop; }

// Seconds since the figures were true, which a fix too rough to follow by does not renew.
static int age(const Follow *f) { return time(NULL) - (f->memory.time ? f->memory.time : g_here.fix.time); }

static int count(void *context) {
  const Follow *f = walk_state();
  return f ? 1 + f->route->stop_count - first(f) : 0;
}

static int height(void *context, int i, bool on) {
  if (on) s_chosen = i;
  return !on ? PLACE_OFF : i ? PLACE_ON : PROFILE_HIGH;
}

static void draw_whole(GContext *ctx, GRect box, const Follow *f, bool on) {
  char line[64], far[WORDS_ROOM], down[WORDS_ROOM];
  const char *form = "%s left", *advice;
  int32_t metres = f->left;
  bool known = here_known(), off = known && f->state == FOLLOW_OFF && !f->arrived;
  if (!known) {
    form = no_place(&advice);
  } else if (off || f->state == FOLLOW_AWAY) {
    form = off ? "Off by %s" : "%s away";
    metres = f->away;
  }
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, box, 0, GCornerNone);
  int top = box.origin.y + (on ? 4 : 16), width = box.size.w - 60;
  snprintf(line, sizeof line, form, words_distance_coarse(far, sizeof far, metres));
  ui_line(ctx, g_head, line, 30, top, width, GTextAlignmentCenter, off ? COLOUR_WARN : GColorBlack);
  if (!on) return;
  bool closed = f->closed_ahead >= 0;
  if (closed) snprintf(line, sizeof line, f->closed_ahead ? "Closed in %s" : "This part is closed", words_distance_coarse(far, sizeof far, f->closed_ahead));
  else if (known && age(f) > STALE) snprintf(line, sizeof line, "You were here %s", words_age(far, sizeof far, age(f)));
  else snprintf(line, sizeof line, "%s up, %s down", words_climb(far, sizeof far, f->climb_left), words_climb(down, sizeof down, f->descent_left));
  if (closed || f->route->height_count) ui_line(ctx, closed ? g_bold : g_body, line, 30, top + 26, width, GTextAlignmentCenter, closed ? COLOUR_WARN : GColorBlack);
  profile_draw(ctx, GRect(36, top + 64, 188, PROFILE_HIGH - 96), f->route, f->state == FOLLOW_AWAY ? -1 : f->done);
}

static bool draw(void *context, int i, GContext *ctx, GRect box, bool on) {
  const Follow *f = walk_state();
  if (!i) {
    draw_whole(ctx, box, f, on);
    return true;
  }
  const RouteStop *stop = &f->route->stops[first(f) + i - 1];
  RouteLeg leg = route_between(f->route, f->done, stop->along);
  bool now = f->state == FOLLOW_ON && age(f) <= STALE, here = now && leg.metres < HERE;
  char far[48], last[64], figure[WORDS_ROOM];
  if (here) strcpy(far, stop->aside ? "Side track" : "Here");
  else words_distance_coarse(far, sizeof far, leg.metres);
  strcpy(last, place_flag(stop->flags));
  if (!on) place_join(last, sizeof last, far);
  // Under that it is the height of the ground that is out, not a climb.
  else if (!here && leg.climb >= 20) place_join(far, sizeof far, strcat(words_climb(figure, sizeof figure, leg.climb), " up"));
  // The rows by the chosen one have less room.
  uint32_t seconds = share(f->pace, PACE_ONE, leg.seconds);
  if (now && !here && seconds < A_DAY && (on || !stop->flags)) {
    place_join(last, sizeof last, (on ? when_clock : when_bare)(figure, sizeof figure, f->memory.time + seconds));
  }
  place_row(ctx, i - s_chosen, s_chosen ? PLACE_ON : PROFILE_HIGH, stop->name, far, last, stop->flags);
  return true;
}

static void pick(void *context, int i) {
  const Follow *f = walk_state();
  if (!i) {
    map_screen_here();
    return;
  }
  const RouteStop *stop = &f->route->stops[first(f) + i - 1];
  RouteSpot spot = route_at(f->route, stop->along);
  if (!stop->id) {
    map_screen_show(spot.e, spot.n, stop->name);
    return;
  }
  Place p = { .id = stop->id, .kind = stop->kind, .flags = stop->flags, .height = spot.height, .e = spot.e, .n = spot.n };
  snprintf(p.name, sizeof p.name, "%s", stop->name);
  card_show(&p);
}

static const char *empty(void *context) { return "Not following a route"; }

static void on_event(void *context, const Event *event) {
  if (event->kind == EVENT_FIX || event->kind == EVENT_WALK || event->kind == EVENT_MINUTE) list_reload(s_list);
}

static void closed(void *context) {
  app_unlisten(&s_list);
  s_list = NULL;
}

void ahead_push(void) {
  static const ListSource SOURCE = { .count = count, .pick = pick, .closed = closed, .empty = empty, .height = height, .draw = draw };
  if (s_list) return;
  s_list = list_push(&SOURCE, NULL);
  if (s_list) app_listen(on_event, &s_list);
}
