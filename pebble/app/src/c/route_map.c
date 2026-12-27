#include "route_map.h"
#include "app.h"
#include "common/labels.h"
#include "profile.h"
#include "ui.h"

#define NAMES 8
#define DOTS_APART 18

static __attribute__((noinline)) GPoint point(const RouteMap *map, int32_t e, int32_t n) {
  int32_t x = (e - map->e) / map->metres, y = (map->n - n) / map->metres;
  // The walker can be the length of the country away.
  if (abs(x) > SCREEN || abs(y) > SCREEN) x = y = -SCREEN;
  return GPoint(map->middle.x + x, map->middle.y + y);
}

void route_map_fit(RouteMap *map, const Route *route, GRect box, int top, int bottom) {
  int16_t left = INT16_MAX, right = INT16_MIN, low = INT16_MAX, high = INT16_MIN;
  for (int i = 0; i < route->point_count; i++) {
    RoutePoint p = route->points[i];
    if (p.x < left) left = p.x;
    if (p.x > right) right = p.x;
    if (p.y < low) low = p.y;
    if (p.y > high) high = p.y;
  }
  int32_t wide = (int32_t)(right - left) << route->shift, tall = (int32_t)(high - low) << route->shift;
  int across = wide / box.size.w + 1, down = tall / box.size.h + 1;
  *map = (RouteMap) {
    .middle = grect_center_point(&box),
    .e = route->e + ((left + right) * (1 << route->shift)) / 2,
    .n = route->n + ((low + high) * (1 << route->shift)) / 2,
    .metres = across > down ? across : down,
    .view = { .level = NO_LEVEL, .top = top, .bottom = bottom },
  };
  for (int level = 0; level < LEVELS; level++) {
    if (map_metres(level) < map->metres) continue;
    MapView *view = &map->view;
    view->level = level;
    view->zoom = map_metres(level) * 256 / map->metres;
    view->x = map_x(level, map->e) + (MIDDLE - map->middle.x) * 256 / view->zoom;
    view->y = map_y(level, map->n) + (MIDDLE - map->middle.y) * 256 / view->zoom;
    break;
  }
}

static GPoint point_along(const RouteMap *map, const Route *route, uint32_t along) {
  RouteSpot spot = route_at(route, along);
  return point(map, spot.e, spot.n);
}

static void line(const Ink *ink, const RouteMap *map, const Route *route, bool halo) {
  GPoint from = { 0 };
  uint32_t drawn = 0;
  for (int i = 0; i < route->point_count; i++) {
    const RoutePoint *p = &route->points[i];
    GPoint to = point(map, route->e + p->x * (1 << route->shift), route->n + p->y * (1 << route->shift));
    if (i) {
      uint32_t length = geo_length((p->x - p[-1].x) * (16 << route->shift), (p->y - p[-1].y) * (16 << route->shift));
      int mark = route_mark(route, share(drawn + length / 2, route->drawn, route->metres));
      drawn += length;
      if (halo) ink_line(ink, from.x, from.y, to.x, to.y, 8, GColorWhite);
      else ink_line(ink, from.x, from.y, to.x, to.y, mark == MARK_NO_TRACK ? 2 : 4, mark == MARK_CLOSED ? GColorRed : COLOUR_ROUTE);
    }
    from = to;
  }
}

static bool meets(GRect a, GRect b) {
  grect_clip(&a, &b);
  return a.size.w > 0 && a.size.h > 0;
}

static bool hides(GRect box, const RouteMap *map, const Route *route) {
  GPoint from = { 0 };
  for (int i = 0; i < route->point_count; i++) {
    const RoutePoint *p = &route->points[i];
    GPoint to = point(map, route->e + p->x * (1 << route->shift), route->n + p->y * (1 << route->shift));
    GPoint half = GPoint((from.x + to.x) / 2, (from.y + to.y) / 2);
    if (grect_contains_point(&box, &to) || (i && grect_contains_point(&box, &half))) return true;
    from = to;
  }
  return false;
}

// By its dot, on a side where it hides neither the route nor another name.
static void name(const Ink *ink, const RouteMap *map, const Route *route, const char *text, GPoint at, GRect *taken, int *count) {
  int width = glyphs_width(g_strong, text);
  for (int side = 0; side < 4; side++) {
    GRect box = GRect(side > 1 ? at.x - width / 2 : side ? at.x - 9 - width : at.x + 9, side < 2 ? at.y - 7 : side == 2 ? at.y - 22 : at.y + 8, width, 14);
    int left, room = ui_chord(box.origin.y < MIDDLE ? box.origin.y : box.origin.y + 14, 4, &left);
    bool free = box.origin.x >= left && box.origin.x + width <= left + room && box.origin.y > ink->top && box.origin.y + 14 < ink->bottom;
    for (int i = 0; i < *count && free; i++) free = !meets(box, taken[i]);
    if (!free || hides(box, map, route)) continue;
    ink_text(ink, g_strong, text, box.origin.x, box.origin.y + 12, GColorBlack, 2, GColorWhite);
    taken[(*count)++] = box;
    return;
  }
}

static void dot(const Ink *ink, GPoint at, int width, GColor colour) {
  ink_disc(ink, at.x, at.y, width + 4, GColorWhite);
  ink_disc(ink, at.x, at.y, width, colour);
}

void route_map_draw(const Ink *ink, const RouteMap *map, const Route *route, bool on_map, GRect keep) {
  GPoint here, from = point_along(map, route, 0), to = point_along(map, route, route->metres);
  GRect taken[NAMES + 3] = { GRect(from.x - 7, from.y - 7, 14, 14), GRect(to.x - 7, to.y - 7, 14, 14), keep };
  int names = 3;
  if (here_known() && !here_stale() && !here_rough()) {
    here = point(map, g_here.fix.e, g_here.fix.n);
    taken[names++] = GRect(here.x - 6, here.y - 6, 12, 12);
  }
  if (on_map) {
    map_draw(ink, &map->view, THEME_DAY);
    line(ink, map, route, true);
  }
  line(ink, map, route, false);
  if (on_map) labels_draw(ink, &map->view, g_plain, g_strong, taken, names);

  // The line is to show between the dots, so where stops are close some have none.
  GPoint was = from;
  for (int i = 0; i < route->stop_count; i++) {
    bool last = i == route->stop_count - 1;
    GPoint at = point_along(map, route, route->stops[i].along);
    if (last ? route->loop : geo_length(at.x - was.x, at.y - was.y) < DOTS_APART) continue;
    dot(ink, at, last ? 11 : 7, GColorBlack);
    was = at;
  }
  dot(ink, from, 11, GColorBlack);
  ink_disc(ink, from.x, from.y, 5, GColorWhite);
  if (names > 3) dot(ink, here, 9, COLOUR_HERE);
  // From the end, which matters most.
  for (int i = route->stop_count - 1; i >= 0 && names < NAMES + 2 && !on_map; i--) {
    const RouteStop *stop = &route->stops[i];
    if (stop->kind != ROUTE_FINISH) name(ink, map, route, stop->name, point_along(map, route, stop->along), taken, &names);
  }
}
