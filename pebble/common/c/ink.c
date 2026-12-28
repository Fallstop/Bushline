#include "ink.h"
#include "geo.h"
#include <stdlib.h>
#pragma GCC optimize("O2")

static uint8_t s_inset[SCREEN];

#define FOUR(b) ((b & 1 ? 0xffu : 0) | (b & 2 ? 0xff00u : 0) | (b & 4 ? 0xff0000u : 0) | (b & 8 ? 0xff000000u : 0))
const uint32_t g_fours[16] = {
  FOUR(0), FOUR(1), FOUR(2), FOUR(3), FOUR(4), FOUR(5), FOUR(6), FOUR(7),
  FOUR(8), FOUR(9), FOUR(10), FOUR(11), FOUR(12), FOUR(13), FOUR(14), FOUR(15),
};

void ink_fill(uint8_t *to, int count, GColor colour) {
  uint32_t four = colour.argb * 0x01010101u;
  Four *at = (Four *)to;
  for (; count >= 16; count -= 16, at += 4) {
    at[0] = four;
    at[1] = four;
    at[2] = four;
    at[3] = four;
  }
  for (; count >= 4; count -= 4) *at++ = four;
  to = (uint8_t *)at;
  if (count & 2) *to++ = four, *to++ = four;
  if (count & 1) *to = four;
}

void ink_span(int y, int *from, int *to) {
  *from = s_inset[y];
  *to = SCREEN - s_inset[y];
}

Ink ink_begin(GContext *ctx, int top, int bottom) {
  GBitmap *held = graphics_capture_frame_buffer(ctx);
  if (!s_inset[0]) {
    for (int y = 0; y < SCREEN; y++) s_inset[y] = gbitmap_get_data_row_info(held, y).min_x;
  }
  return (Ink) { .pixels = gbitmap_get_data_row_info(held, 0).data, .top = top, .bottom = bottom, .held = held };
}

void ink_end(GContext *ctx, Ink *ink) {
  graphics_release_frame_buffer(ctx, ink->held);
  ink->pixels = NULL;
}

static inline void run(const Ink *ink, int y, int from, int to, GColor colour) {
  if (y < ink->top || y >= ink->bottom) return;
  if (from < 0) from = 0;
  if (to > SCREEN) to = SCREEN;
  if (from < to) ink_fill(ink->pixels + y * SCREEN + from, to - from, colour);
}

void ink_disc(const Ink *ink, int x, int y, int width, GColor colour) {
  // In half pixels, so that even widths are round too.
  int off = width & 1 ? 0 : 1;
  for (int dy = -width / 2; dy <= width / 2; dy++) {
    int h = 2 * dy + off, left = width * width - h * h;
    if (left <= 0) continue;
    int half = 0;
    while ((2 * half + off + 2) * (2 * half + off + 2) + h * h < width * width) half++;
    run(ink, y + dy + off, x - half, x + half + off + 1, colour);
  }
}

// Cuts a line to a box a little larger than the screen. False if none of it is inside.
static bool cut(int32_t *x0, int32_t *y0, int32_t *x1, int32_t *y1, int margin) {
  int32_t low = -margin, high = SCREEN + margin;
  int32_t *a[2] = { x0, y0 }, *b[2] = { x1, y1 };
  for (int axis = 0; axis < 2; axis++) {
    int32_t *p = a[axis], *q = b[axis], *po = a[1 - axis], *qo = b[1 - axis];
    if ((*p < low && *q < low) || (*p > high && *q > high)) return false;
    for (int end = 0; end < 2; end++) {
      int32_t *near = end ? q : p, *far = end ? p : q, *near_o = end ? qo : po, *far_o = end ? po : qo;
      int32_t edge = *near < low ? low : *near > high ? high : *near;
      if (edge == *near) continue;
      *near_o += share(abs(edge - *near), abs(*far - *near), *far_o - *near_o);
      *near = edge;
    }
  }
  return true;
}

void ink_line(const Ink *ink, int32_t x0, int32_t y0, int32_t x1, int32_t y1, int width, GColor colour) {
  if (!cut(&x0, &y0, &x1, &y1, width)) return;
  int32_t dx = x1 - x0, dy = y1 - y0;
  if (width > 2) {
    ink_disc(ink, x0, y0, width, colour);
    ink_disc(ink, x1, y1, width, colour);
  }
  bool steep = abs(dy) > abs(dx);
  int32_t along = steep ? abs(dy) : abs(dx);
  if (!along) {
    if (width <= 2) run(ink, y0, x0, x0 + width, colour);
    return;
  }
  // The stroke is as wide across as `width`, so it is wider along a row or column.
  int32_t thick = (int32_t)(((uint32_t)width * geo_length(dx, dy) << 8) / along);
  int32_t step = ((steep ? dx : dy) << 16) / along, at = ((steep ? x0 : y0) << 16) + (1 << 15);
  int way = (steep ? dy : dx) < 0 ? -1 : 1, first = steep ? y0 : x0;
  for (int i = 0; i <= along; i++, at += step) {
    int from = (at - (thick << 7) + (1 << 15)) >> 16, to = from + ((thick + 128) >> 8);
    int p = first + i * way;
    if (steep) {
      run(ink, p, from, to, colour);
    } else if (p >= 0 && p < SCREEN) {
      if (from < ink->top) from = ink->top;
      if (to > ink->bottom) to = ink->bottom;
      for (uint8_t *d = ink->pixels + from * SCREEN + p; from < to; from++, d += SCREEN) *d = colour.argb;
    }
  }
}

void ink_triangle(const Ink *ink, GPoint a, GPoint b, GPoint c, GColor colour) {
  GPoint p[3] = { a, b, c };
  int low = a.y, high = a.y;
  for (int i = 1; i < 3; i++) {
    if (p[i].y < low) low = p[i].y;
    if (p[i].y > high) high = p[i].y;
  }
  for (int y = low; y <= high; y++) {
    int from = SCREEN, to = -1;
    for (int i = 0; i < 3; i++) {
      GPoint u = p[i], v = p[(i + 1) % 3];
      if ((y < u.y && y < v.y) || (y > u.y && y > v.y)) continue;
      int x = u.y == v.y ? u.x : u.x + (v.x - u.x) * (y - u.y) / (v.y - u.y);
      int other = u.y == v.y ? v.x : x;
      if (x < from) from = x;
      if (other < from) from = other;
      if (x > to) to = x;
      if (other > to) to = other;
    }
    run(ink, y, from, to + 1, colour);
  }
}
