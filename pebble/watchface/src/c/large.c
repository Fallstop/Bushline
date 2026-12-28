#include "large.h"
#include "common/scratch.h"
#include "common/tile.h"
#include "figures.h"
#include "relief.h"

#define UPPER 80   // the middle of the hours, and of the minutes
#define LOWER (SCREEN - UPPER)
#define TALL_HALF 59  // rows of the tall ones and what is round them, from their middle

#define SPECK 14   // pixels of a line, under which it is none. The most of these three
#define SCRAP 9    // what is left of one, likewise
#define ALONG 14   // of a line near an edge, from which it runs along it and would blur the figure

int large_apart(const Large *large) { return large->stacked ? 12 : 16; }

static void figures(const Large *large, const char *clock, FigureTake take, void (*done)(void *context), void *context) {
  if (!large->stacked) {
    figures_each(RESOURCE_ID_TALL, clock, MIDDLE, NULL, take, done, context);
    return;
  }
  // It is "7:35" or "07:35", and each row has two figures.
  const char *colon = strchr(clock, ':');
  char hours[3] = { colon - clock > 1 ? clock[0] : '0', colon[-1] };
  figures_each(RESOURCE_ID_STACKED, hours, UPPER, colon + 1, take, done, context);
}

// --- The time on the map

// Buildings are paler than on the map: a town of dark ones would swallow the figures.
static void topo_theme(Theme theme) {
  memcpy(theme, THEME_DAY, sizeof(Theme));
  memcpy(theme[CLASS_ROCK], THEME_FAINT[CLASS_ROCK], sizeof theme[0]);
}

// The nearest colour that is not one of the map's dark ones.
static uint8_t lighter(const uint8_t *pixels, int x, int y) {
  static const int8_t NEAR[][2] = { { 0, 1 }, { 0, -1 }, { 1, 0 }, { -1, 0 }, { 1, 1 }, { -1, -1 }, { 1, -1 }, { -1, 1 }, { 0, 2 }, { 0, -2 }, { 2, 0 }, { -2, 0 } };
  for (unsigned i = 0; i < ARRAY_LENGTH(NEAR); i++) {
    int from, to, v = y + NEAR[i][0], u = x + NEAR[i][1];
    if (v < 0 || v >= SCREEN) continue;
    ink_span(v, &from, &to);
    if (u < from || u >= to) continue;
    uint8_t c = pixels[v * SCREEN + u];
    if (c != GColorBlack.argb && c != GColorBulgarianRose.argb && c != GColorDarkGray.argb) return c;
  }
  return GColorWhite.argb;
}

// Black, with nothing between it and the map. Only the map's dark lines end a pixel short, or they would grow onto the figures.
static void on_map(void *context, int x, int y, int count, Zone zone, int hole) {
  uint8_t *pixels = context, *row = pixels + y * SCREEN;
  (void)hole;
  if (zone >= ZONE_FIGURE) {
    ink_fill(row + x, count, GColorBlack);
  } else if (zone == ZONE_RIM || zone == ZONE_CLEAR_RIM) {
    for (int end = x + count; x < end; x++) {
      uint8_t c = row[x];
      if (c == GColorBlack.argb || c == GColorBulgarianRose.argb || c == GColorDarkGray.argb) row[x] = lighter(pixels, x, y);
    }
  }
}

// --- The time among contours

#pragma GCC optimize("O2")

// Takes the pieces with fewer than `most` pixels out of one of the marks, which starts `offset` bytes into a row.
// Each is looked for once, from a pixel with none before it or over it, and put back if it is large enough.
static void sift(Marks *rows, int offset, int most) {
  int found[SPECK + 2];  // up to three more at once
  uint8_t *base = (uint8_t *)rows + offset;
  for (int y = 0; y < SCREEN; y++) {
    uint32_t *row = (uint32_t *)(base + y * SCREEN);
    for (int w = 0; w < WORDS; w++) {
      uint32_t start = row[w];
      if (!start) continue;
      start &= ~(start << 1);
      if (w) start &= ~(row[w - 1] >> 31);
      if (y) {
        const uint32_t *above = (const uint32_t *)(base + (y - 1) * SCREEN);
        start &= ~(above[w] | above[w] << 1 | above[w] >> 1);
        if (w) start &= ~(above[w - 1] >> 31);
        if (w < WORDS - 1) start &= ~(above[w + 1] << 31);
      }
      // The piece of one start can hold others.
      while (start &= row[w]) {
        // A pixel is numbered as the bit it is.
        found[0] = y * SCREEN * 8 + w * 32 + __builtin_ctz(start);
        row[w] &= ~(start & -start);
        start &= start - 1;
        int count = 1;
        for (int i = 0; i < count && count < most; i++) {
          bool first = found[i] % (SCREEN * 8) == 0;
          int from = found[i] - 1 + first, byte = from >> 3, bits = (first ? 3 : 7) << (from & 7);
          for (int near = byte - SCREEN; near <= byte + SCREEN && count < most; near += SCREEN) {
            if ((unsigned)near >= SCREEN * SCREEN) continue;
            // The three that touch it in one row are in these two bytes.
            uint16_t *two = (uint16_t *)(base + near);
            unsigned more = *two & bits;
            *two ^= more;
            for (; more; more &= more - 1) found[count++] = near * 8 + __builtin_ctz(more);
          }
        }
        if (count < most) continue;
        for (int i = 0; i < count; i++) base[found[i] >> 3] |= 1 << (found[i] & 7);
      }
    }
  }
}
#define SIFT(rows, which, most) sift(rows, offsetof(Marks, which), most)

// Up to 31 pixels of a row.
static inline void put(uint32_t *row, int x, int count, bool on) {
  uint32_t bits = (1u << count) - 1, over = (uint64_t)bits << (x & 31) >> 32;
  row += x >> 5;
  bits <<= x & 31;
  if (on) row[0] |= bits;
  else row[0] &= ~bits;
  if (over && on) row[1] |= over;
  else if (over) row[1] &= ~over;
}

// A piece of a row of a hole, until all of the hole is known.
typedef struct {
  uint16_t x;
  uint16_t y;
  uint8_t count, hole;
} Piece;
#define PIECES ((int)((sizeof g_scratch - FIGURE_BYTES) / sizeof(Piece)))

typedef struct {
  Marks *rows;
  bool wet;           // there is water to look for in the holes
  int water[2];       // in each hole of a figure: pixels of water, less those of land
  int count;
  Piece *pieces;      // of these holes
} Stamp;

// A hole is all water or all land.
static void fill_holes(void *context) {
  Stamp *s = context;
  for (const Piece *p = s->pieces; p < s->pieces + s->count; p++) put(s->rows[p->y].water, p->x, p->count, s->water[p->hole] > 0);
  s->count = s->water[0] = s->water[1] = 0;
}

static void on_white(void *context, int x, int y, int count, Zone zone, int hole) {
  Stamp *s = context;
  Marks *row = s->rows + y;
  put(zone >= ZONE_FIGURE ? row->figure : row->near, x, count, true);
  if (zone == ZONE_EDGE) put(row->edge, x, count, true);
  bool clear = zone >= ZONE_CLEAR && zone < ZONE_FIGURE;
  // Nothing of a line in the colon and round it.
  if (clear || zone == ZONE_DOT) put(row->line, x, count, false);
  if (!clear || hole < 0) return;
  // Nor in the holes, where there is no shore either.
  put(row->heavy, x, count, false);
  if (!s->wet || s->count == PIECES) return;
  s->pieces[s->count++] = (Piece) { x, y, count, hole };
  for (int end = x + count; x < end; x++) s->water[hole] += row->water[x >> 5] >> (x & 31) & 1 ? 1 : -1;
}

static void colour(Marks *rows) {
  // By a bit for each of four pixels: black, or white and blue where there is a 1.
  uint32_t dark[16], sea[16];
  for (int i = 0; i < 16; i++) {
    dark[i] = ~(g_fours[i] & (GColorWhite.argb ^ GColorBlack.argb) * 0x01010101u);
    sea[i] = ~(g_fours[i] & (GColorWhite.argb ^ GColorPictonBlue.argb) * 0x01010101u);
  }
  // From the last row to the first, for a heavy line is a pixel wider to the right and down.
  for (int y = SCREEN - 1; y >= 0; y--) {
    Marks *row = rows + y;
    Bits black, blue;
    uint32_t before = 0;
    for (int w = 0; w < WORDS; w++) {
      uint32_t heavy = row->heavy[w] & row->line[w] & ~row->water[w];
      uint32_t wider = heavy << 1 | before >> 31 | (y ? row[-1].heavy[w] & row[-1].line[w] & ~row[-1].water[w] : 0);
      before = heavy;
      blue[w] = row->water[w] & ~row->figure[w];
      // Near a figure all lines are thin, and so the same on both sides of its edge.
      black[w] = (row->line[w] ^ row->figure[w]) | (wider & ~(row->water[w] | row->near[w] | row->figure[w]));
    }
    uint32_t *out = (uint32_t *)row;
    for (int w = 0; w < WORDS; w++) {
      uint32_t a = black[w], b = blue[w];
      for (int i = w < WORDS - 1 ? 8 : (SCREEN & 31) / 4; i; i--, a >>= 4, b >>= 4) *out++ = dark[a & 15] & sea[b & 15];
    }
  }
}

#define EACH_WORD for (Marks *row = rows; row < rows + SCREEN; row++) for (int w = 0; w < WORDS; w++)

static void draw_white(const Ink *ink, const MapView *view, const Large *large, const char *clock) {
  Marks *rows = (Marks *)ink->pixels;
  Stamp stamp = { .rows = rows, .pieces = (Piece *)((uint8_t *)g_scratch + FIGURE_BYTES) };
  stamp.wet = marks_ground(rows, view, relief_has(view, large_apart(large)));
  SIFT(rows, line, SPECK);
  figures(large, clock, on_white, fill_holes, &stamp);
  // What crosses an edge goes on in white on the other side. What runs along one is left out.
  EACH_WORD {
    row->other[w] = row->near[w] & ~row->figure[w] & row->line[w];
    row->edge[w] &= row->line[w];
  }
  SIFT(rows, other, ALONG);
  SIFT(rows, edge, ALONG);
  // But where there is water its shore stays, however short.
#define SHORE (row->heavy[w] & row->water[w] & ~row->figure[w])
  EACH_WORD row->line[w] = (row->line[w] & ~(row->other[w] | row->edge[w])) | SHORE;
  SIFT(rows, line, SCRAP);
  EACH_WORD row->line[w] |= SHORE;
#undef SHORE
  colour(rows);
}

// Black figures, and under them only the rows of the map that they are in or were.
static void draw_topo(const Ink *ink, const MapView *view, const Large *large, const char *clock, const char *before) {
  Ink part = *ink;
  const char *minutes = strchr(clock, ':') + 1;
  bool lower = before && large->stacked && !strncmp(clock, before, minutes - clock);
  if (lower) part.top = MIDDLE;
  if (before && !large->stacked) part.top = MIDDLE - TALL_HALF, part.bottom = MIDDLE + TALL_HALF;
  Theme ground;
  topo_theme(ground);
  map_draw(&part, view, ground);
  if (lower) figures_each(RESOURCE_ID_STACKED, minutes, LOWER, NULL, on_map, NULL, ink->pixels);
  else figures(large, clock, on_map, NULL, ink->pixels);
}

void large_draw(const Ink *ink, const MapView *view, const Large *large, const char *clock, const char *before) {
  if (large->white) draw_white(ink, view, large, clock);
  else draw_topo(ink, view, large, clock, before);
}
