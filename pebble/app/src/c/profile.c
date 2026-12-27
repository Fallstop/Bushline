#include "profile.h"
#include "common/words.h"
#include "ui.h"

#define FOOT 8          // pixels under the lowest point
#define LEAST_RISE 100  // metres: a flat walk is to look flat
#define APART 50        // pixels between long ticks at the least

int32_t ruler_draw(GContext *ctx, int x, int y, int width, int32_t metres) {
  int32_t least = share(APART, width, metres), step = 100, ten = 100;
  for (int i = 0; step < least; i++) {
    static const uint8_t STEPS[] = { 2, 5, 10 };
    if (i % 3 == 0) ten = step;
    step = ten * STEPS[i % 3];
  }
  ui_rule(ctx, x, y, width + 1, GColorBlack);
  for (int i = 0, at; (at = share(i * step / 5, metres, width)) <= width; i++) {
    graphics_fill_rect(ctx, GRect(x + at, y, i % 5 ? 1 : 2, i % 5 ? 5 : 9), 0, GCornerNone);
  }
  return step;
}

int route_mark(const Route *route, int32_t along) {
  for (int i = 0; i < route->mark_count; i++) {
    if ((int32_t)route->marks[i].from <= along && along <= (int32_t)route->marks[i].to) return route->marks[i].kind;
  }
  return MARK_NONE;
}

typedef struct {
  const Route *route;
  int width, high;  // pixels
  int32_t low, rise;
} Scale;

// The pixels up to the ground at `x`.
static __attribute__((noinline)) int ground(const Scale *s, int x) {
  const Route *route = s->route;
  if (!route->height_count) return FOOT;
  int at = x * (route->height_count - 1), i = at / s->width, over = at % s->width;
  int32_t h = route->heights[i];
  if (over) h += (route->heights[i + 1] - h) * over / s->width;
  return FOOT + (h - s->low) * (s->high - FOOT) / s->rise;
}

static void disc(GContext *ctx, int x, int y, int radius, GColor colour) {
  graphics_context_set_fill_color(ctx, colour);
  graphics_fill_circle(ctx, GPoint(x, y), radius);
}

void profile_draw(GContext *ctx, GRect box, const Route *route, int32_t done) {
  int width = box.size.w, left = box.origin.x, base = box.origin.y + box.size.h, peak = 0;
  int32_t low = INT16_MAX, high = INT16_MIN;
  for (int i = 0; i < route->height_count; i++) {
    int h = route->heights[i];
    if (h < low) low = h;
    if (h > high) high = h, peak = i;
  }
  Scale scale = { route, width, box.size.h, low, high - low < LEAST_RISE ? LEAST_RISE : high - low };
  int here = done < 0 ? -1 : share(done, route->metres, width), last = ground(&scale, 0);
  for (int x = 0; x <= width; x++) {
    int now = ground(&scale, x), top = now > last ? now : last, mark = route_mark(route, share(x, width, route->metres));
    graphics_context_set_fill_color(ctx, x <= here ? GColorPictonBlue : GColorLightGray);
    graphics_fill_rect(ctx, GRect(left + x, base - now, 1, now), 0, GCornerNone);
    graphics_context_set_fill_color(ctx, mark == MARK_CLOSED ? GColorRed : GColorBlack);
    // Where there is no track the line is broken.
    if (mark != MARK_NO_TRACK || x & 4) graphics_fill_rect(ctx, GRect(left + x, base - top - 1, 1, abs(now - last) + 3), 0, GCornerNone);
    last = now;
  }
  for (int i = 0; i < route->stop_count; i++) {
    if (route->stops[i].kind == ROUTE_FINISH) continue;
    int x = share(route->stops[i].along, route->metres, width), up = ground(&scale, x);
    disc(ctx, left + x, base - up, 4, GColorBlack);
    graphics_fill_rect(ctx, GRect(left + x, base - up, 1, up), 0, GCornerNone);
  }
  char text[WORDS_ROOM];
  if (route->height_count) {
    int x = peak * width / (route->height_count - 1) - 35;
    x = x < 0 ? 0 : x > width - 70 ? width - 70 : x;
    ui_line(ctx, g_mono, words_height(text, sizeof text, high), left + x, box.origin.y - 14, 70, GTextAlignmentCenter, GColorBlack);
  }
  int32_t step = ruler_draw(ctx, left, base, width, route->metres);
  for (int32_t at = step; at <= (int32_t)route->metres; at += step) {
    bool far = step >= 1000;
    snprintf(text, sizeof text, "%d%s", (int)(far ? at / 1000 : at), at + step <= (int32_t)route->metres ? "" : far ? " km" : " m");
    // The disc ends soon after the ruler does.
    int x = share(at, route->metres, width), most = width - 16;
    ui_line(ctx, g_mono, text, left + (x < most ? x : most) - 30, base + 13, 60, GTextAlignmentCenter, GColorBlack);
  }
  if (here >= 0) {
    int y = base - ground(&scale, here);
    disc(ctx, left + here, y, 8, GColorWhite);
    disc(ctx, left + here, y, 6, COLOUR_HERE);
  }
}
