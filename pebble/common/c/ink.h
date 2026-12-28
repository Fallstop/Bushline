#pragma once
#include <pebble.h>

// Drawing straight into the frame buffer: the map and all that lies on it.
// Everything is cut off at the disc and at the rows given to ink_begin.

#define SCREEN 260
#define MIDDLE (SCREEN / 2)

typedef struct {
  uint8_t *pixels;  // SCREEN bytes a row
  int top, bottom;  // rows to draw, bottom not included
  GBitmap *held;
} Ink;

// Four pixels, wherever they start: two such at once cannot be written there.
typedef uint32_t Four __attribute__((aligned(1), may_alias));
// Two bytes of what is read or written as words elsewhere. As a plain uint16_t gcc takes them for other memory.
typedef uint16_t Pair __attribute__((aligned(1), may_alias));
// By four bits, 0xff for each pixel whose bit is set. The first is the lowest.
extern const uint32_t g_fours[16];
// The system's memset takes four instructions a byte.
void ink_fill(uint8_t *to, int count, GColor colour);

// The first and one past the last pixel of a row that can be seen.
void ink_span(int y, int *from, int *to);

Ink ink_begin(GContext *ctx, int top, int bottom);
void ink_end(GContext *ctx, Ink *ink);

// Ends are round. Coordinates may be anywhere within 1 << 28.
void ink_line(const Ink *ink, int32_t x0, int32_t y0, int32_t x1, int32_t y1, int width, GColor colour);
void ink_disc(const Ink *ink, int x, int y, int width, GColor colour);
// A triangle, corners in any order.
void ink_triangle(const Ink *ink, GPoint a, GPoint b, GPoint c, GColor colour);

// A bitmap font made by tools/glyphs.py, held in memory.
typedef struct Glyphs Glyphs;

Glyphs *glyphs_load(uint32_t resource);
int glyphs_width(const Glyphs *g, const char *text);
int glyphs_height(const Glyphs *g);  // of a capital
// `y` is the line the letters stand on. The halo is `reach` pixels wide, 0 for none.
void ink_text(const Ink *ink, const Glyphs *g, const char *text, int x, int y, GColor colour, int reach, GColor halo);
