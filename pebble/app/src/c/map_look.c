#include "map_look.h"
#include "app.h"
#include "common/labels.h"
#include "common/words.h"
#include "heading.h"
#include "map_words.h"
#include "marks.h"
#include "panel.h"
#include "phone.h"
#include "profile.h"
#include "ui.h"
#include "walk.h"

#define CLOCK_BOX GRect(MIDDLE - 40, 0, 80, 28)  // with the dot of a recording
#define DOT 15
#define AWAY -200  // off the screen

static void words_at(const Ink *ink, const Glyphs *g, const char *text, int x, int y, GColor colour, int reach) {
  ink_text(ink, g, text, x - glyphs_width(g, text) / 2, y, colour, reach, GColorWhite);
}

static void route_line(const Ink *ink, const MapView *view, const Route *route, int width, GColor colour) {
  int32_t x0 = 0, y0 = 0;
  uint32_t drawn = 0;
  for (int i = 0; i < route->point_count; i++) {
    const RoutePoint *p = &route->points[i];
    int32_t x, y;
    map_point(view, route->e + p->x * (1 << route->shift), route->n + p->y * (1 << route->shift), &x, &y);
    if (i) {
      uint32_t length = geo_length((p->x - p[-1].x) * (16 << route->shift), (p->y - p[-1].y) * (16 << route->shift));
      bool closed = width == 4 && route_mark(route, share(drawn + length / 2, route->drawn, route->metres)) == MARK_CLOSED;
      ink_line(ink, x0, y0, x, y, width, closed ? GColorRed : colour);
      drawn += length;
    }
    x0 = x;
    y0 = y;
  }
}

static void walked_line(const Ink *ink, const MapView *view) {
  const Track *track = walk_track();
  TrackSpot spot;
  int32_t x0 = 0, y0 = 0, x, y;
  for (int at = 0; track_next(track, &at, &spot);) {
    map_point(view, spot.e, spot.n, &x, &y);
    if (spot.joined) ink_line(ink, x0, y0, x, y, 3, COLOUR_HERE);
    x0 = x;
    y0 = y;
  }
  // And on to the walker, if the recording goes by this fix.
  if (!track->totals.broken && track->totals.heard == g_here.fix.time) {
    map_point(view, g_here.fix.e, g_here.fix.n, &x, &y);
    ink_line(ink, x0, y0, x, y, 3, COLOUR_HERE);
  }
}

static void dashed(const Ink *ink, int32_t x0, int32_t y0, int32_t x1, int32_t y1, GColor colour) {
  int32_t length = geo_length(x1 - x0, y1 - y0);
  if (length > 2 * SCREEN) return;
  for (int32_t at = 0; at < length; at += 8) {
    int32_t to = at + 4 < length ? at + 4 : length;
    ink_line(ink, x0 + (x1 - x0) * at / length, y0 + (y1 - y0) * at / length, x0 + (x1 - x0) * to / length, y0 + (y1 - y0) * to / length, 2, colour);
  }
}

static void pin(const Ink *ink, int32_t x, int32_t y, GColor colour) {
  if (x < -20 || x > SCREEN + 20 || y < -20 || y > SCREEN + 20) return;
  ink_triangle(ink, GPoint(x - 9, y - 16), GPoint(x + 9, y - 16), GPoint(x, y + 2), GColorWhite);
  ink_disc(ink, x, y - 18, 19, GColorWhite);
  ink_triangle(ink, GPoint(x - 6, y - 15), GPoint(x + 6, y - 15), GPoint(x, y), colour);
  ink_disc(ink, x, y - 18, 15, colour);
  ink_disc(ink, x, y - 18, 5, GColorWhite);
}

// `doubt` is what is wrong with the position, or empty, and `why` the reason, or NULL.
static void walker(const Ink *ink, const MapView *view, int32_t x, int32_t y, const char *doubt, const char *why) {
  if (x < -40 || x > SCREEN + 40 || y < -40 || y > SCREEN + 40) return;
  GColor colour = doubt[0] ? GColorDarkGray : COLOUR_HERE;
  int32_t way = here_course();
  if (way < 0 && heading_state() != HEADING_NONE) way = heading();
  if (way >= 0) {
    int32_t a = way - view->turn;
    GPoint at[3];
    for (int i = 0; i < 3; i++) {
      int32_t b = a + (i - 1) * TRIG_MAX_ANGLE / 9;
      int far = i == 1 ? 19 : 11;
      at[i] = GPoint(x + sin_lookup(b) * far / TRIG_MAX_RATIO, y - cos_lookup(b) * far / TRIG_MAX_RATIO);
    }
    ink_triangle(ink, at[0], at[1], at[2], colour);
  }
  ink_disc(ink, x, y, DOT + 4, GColorWhite);
  ink_disc(ink, x, y, DOT, colour);
  words_at(ink, g_strong, doubt, x, y + 24, GColorBlack, 2);
  if (why) words_at(ink, g_strong, why, x, y + 38, COLOUR_WARN, 2);
}

// Which way is north, on a map that is turned.
static void needle(const Ink *ink, int x, int y, int32_t turn) {
  int32_t sin = sin_lookup(-turn), cos = cos_lookup(-turn);
  GPoint tip = GPoint(sin * 11 / TRIG_MAX_RATIO, -cos * 11 / TRIG_MAX_RATIO), side = GPoint(cos * 5 / TRIG_MAX_RATIO, sin * 5 / TRIG_MAX_RATIO);
  ink_disc(ink, x, y, 27, GColorWhite);
  ink_triangle(ink, GPoint(x - tip.x, y - tip.y), GPoint(x + side.x, y + side.y), GPoint(x - side.x, y - side.y), GColorBlack);
  ink_triangle(ink, GPoint(x + tip.x, y + tip.y), GPoint(x + side.x, y + side.y), GPoint(x - side.x, y - side.y), COLOUR_MARK);
}

// How far apart the long ticks are.
static void scale_words(const Ink *ink, int level, int x, int y) {
  int metres = 250 << level;
  char text[WORDS_ROOM];
  snprintf(text, sizeof text, metres < 1000 ? "%d m" : "%d km", metres < 1000 ? metres : metres / 1000);
  words_at(ink, g_plain, text, x, y, GColorBlack, 1);
}

// A length of the ground, as a small ruler.
static void scale(const Ink *ink, int level, int y) {
  int length = LOOK_TICK(5), x = MIDDLE - length / 2;
  for (int pass = 0; pass < 2; pass++) {
    GColor colour = pass ? GColorBlack : GColorWhite;
    int extra = pass ? 0 : 2;
    ink_line(ink, x, y, x + length, y, 1 + 2 * extra, colour);
    for (int i = 0; i <= 5; i++) {
      int at = x + LOOK_TICK(i);
      ink_line(ink, at, y, at, y - (i % 5 ? 4 : 8), 1 + 2 * extra, colour);
    }
  }
  scale_words(ink, level, MIDDLE, y - 9);
}

static void hint(const Ink *ink, int x, int y, int kind, const char *hold) {
  if (hold) ink_text(ink, g_strong, hold, x - 14 - glyphs_width(g_strong, hold), y + 5, GColorBlack, 2, GColorWhite);
  ink_disc(ink, x, y, 21, GColorWhite);
  if (kind == '+' || kind == '-') ink_line(ink, x - 5, y, x + 5, y, 2, GColorBlack);
  if (kind == '+') ink_line(ink, x, y - 5, x, y + 5, 2, GColorBlack);
  if (kind == '=') {
    for (int i = -4; i <= 4; i += 4) ink_line(ink, x - 5, y + i, x + 5, y + i, 2, GColorBlack);
  }
  int dx = kind == '<' ? -1 : kind == '>' ? 1 : 0, dy = kind == '^' ? -1 : kind == 'v' ? 1 : 0;
  if (dx || dy) ink_triangle(ink, GPoint(x + 5 * dx, y + 5 * dy), GPoint(x - 3 * dx + 5 * dy, y - 3 * dy + 5 * dx), GPoint(x - 3 * dx - 5 * dy, y - 3 * dy - 5 * dx), GColorBlack);
}

// The panel has no room for them.
static bool holds(const Look *look) { return look->holds && !look->panel; }

void look_hints(const Ink *ink, const Look *look) {
  if (!look->hints) return;
  bool ahead = look->ahead >= 0, more = holds(look);
  int way = look->looking ? look->way : 2;
  int up = ahead ? '>' : "^<+"[way], down = ahead ? '<' : "v>-"[way];
  hint(ink, 236, 70, up, more ? "Hold: move the map" : NULL);
  if (!ahead) hint(ink, 247, 130, look->looking ? ">+^"[way] : '=', more ? "Hold: mark here" : NULL);
  hint(ink, 236, 190, down, more ? "Hold: where am I" : NULL);
}

void look_draw(const Ink *ink, const Look *look) {
  const MapView *view = &look->view;
  map_draw(ink, view, THEME_DAY);
  const Follow *follow = walk_state();
  if (follow) {
    route_line(ink, view, follow->route, 8, GColorWhite);
    route_line(ink, view, follow->route, 4, COLOUR_ROUTE);
  }
  if (walk_recording()) walked_line(ink, view);

  int32_t x = -100, y = -100;
  char doubt[WORDS_ROOM] = "";
  const char *why = NULL;
  if (here_known()) {
    map_point(view, g_here.fix.e, g_here.fix.n, &x, &y);
    if (here_doubt(doubt, sizeof doubt) && here_stale()) why = here_why();
  }
  const GRect keep[] = { GRect(x - 10, y - 10, 20, 20), CLOCK_BOX, look->panel ? GRect(18, 142, 44, 14) : GRect(MIDDLE - 34, look->away ? 208 : 226, 68, look->away ? 42 : 24),
                         GRect(doubt[0] ? x - 46 : AWAY, y + 12, 92, why ? 30 : 16), GRect(holds(look) ? 100 : AWAY, 60, 130, 140) };
  labels_draw(ink, view, g_plain, g_strong, keep, ARRAY_LENGTH(keep));

  for (int i = marks_count() - 1; i >= 0; i--) {
    int32_t mx, my;
    map_point(view, marks_get(i)->e, marks_get(i)->n, &mx, &my);
    pin(ink, mx, my, COLOUR_MARK);
  }
  if (look->pin) {
    int32_t px, py;
    map_point(view, look->pin_e, look->pin_n, &px, &py);
    pin(ink, px, py, GColorBlack);
  }
  if (here_known()) {
    if (follow && follow->state == FOLLOW_OFF) {
      int32_t nx, ny;
      map_point(view, follow->near_e, follow->near_n, &nx, &ny);
      dashed(ink, x, y, nx, ny, COLOUR_MARK);
    }
    walker(ink, view, x, y, doubt, why);
  }

  if (look->away) {
    // What the distance under the map is measured to.
    for (int pass = 0; pass < 2; pass++) {
      int far = 9 - pass, wide = pass ? 1 : 3;
      GColor colour = pass ? GColorBlack : GColorWhite;
      ink_line(ink, MIDDLE - far, look->focus_y, MIDDLE + far, look->focus_y, wide, colour);
      ink_line(ink, MIDDLE, look->focus_y - far, MIDDLE, look->focus_y + far, wide, colour);
    }
  }
  if (view->turn) needle(ink, 24, look->panel ? 98 : MIDDLE, view->turn);
  if (look->panel) {
    scale_words(ink, view->level, 40, PANEL_TOP - 4);
  } else {
    bool far = look->away && here_known();
    char text[WORDS_ROOM];
    if (far) words_at(ink, g_strong, here_to(text, sizeof text, look->focus_e, look->focus_n), MIDDLE, 244, GColorBlack, 2);
    scale(ink, view->level, far ? 228 : 246);
  }

  time_t now = time(NULL);
  struct tm *t = localtime(&now);
  char clock[8];
  if (clock_is_24h_style()) snprintf(clock, sizeof clock, "%02d:%02d", t->tm_hour, t->tm_min);
  else snprintf(clock, sizeof clock, "%d:%02d", (t->tm_hour + 11) % 12 + 1, t->tm_min);
  words_at(ink, g_clock, clock, MIDDLE, 24, GColorBlack, 2);
  const WalkShown *walk = walk_shown();
  if (walk) {
    int left = MIDDLE - glyphs_width(g_clock, clock) / 2 - 12;
    ink_disc(ink, left, 17, 13, GColorWhite);
    if (!walk->paused) ink_disc(ink, left, 17, 9, walk->old ? GColorDarkGray : COLOUR_MARK);
    else for (int i = -3; i <= 3; i += 6) ink_line(ink, left + i, 13, left + i, 21, 3, walk->old ? GColorDarkGray : GColorBlack);
  }
}
