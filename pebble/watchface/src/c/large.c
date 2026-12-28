#include "large.h"
#include "common/scratch.h"
#include "common/tile.h"
#include "figures.h"
#include "relief.h"

#define UPPER 80   // the middle of the hours, and of the minutes
#define LOWER 180

// While the white ground is made each pixel is its Zone, with these.
enum { ZONES = 7, WATER = 8, LINE = 16, HEAVY = 32, SHORT = 64, LONG = 128 };

#define SPECK 14   // pixels of a line, under which it is none. The most of these three
#define SCRAP 9    // what is left of one, likewise
#define ALONG 14   // of a line near an edge, from which it runs along it and would blur the figure

#define WORDS 9    // a row of the screen, a bit each

int large_apart(const Large *large) { return large->stacked ? 12 : 16; }

static void figures(const Large *large, const char *clock, FigureTake take, void (*done)(void *context), void *context) {
  if (!large->stacked) {
    figures_each(RESOURCE_ID_TALL, clock, MIDDLE, take, done, context);
    return;
  }
  // It is "7:35" or "07:35", and each row has two figures.
  const char *colon = strchr(clock, ':');
  char hours[3] = { colon - clock > 1 ? clock[0] : '0', colon[-1] };
  figures_each(RESOURCE_ID_STACKED, hours, UPPER, take, done, context);
  figures_each(RESOURCE_ID_STACKED, colon + 1, LOWER, take, done, context);
}

// Cuts a piece of a row to what can be seen. False if none of it can.
static bool cut(int *x, int y, int *count) {
  if (y < 0 || y >= SCREEN) return false;
  int from, to, end = *x + *count;
  ink_span(y, &from, &to);
  if (*x < from) *x = from;
  if (end > to) end = to;
  *count = end - *x;
  return *count > 0;
}

// --- The time on the map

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
  uint8_t *pixels = context;
  (void)hole;
  if (!cut(&x, y, &count)) return;
  uint8_t *row = pixels + y * SCREEN;
  if (zone >= ZONE_FIGURE) {
    memset(row + x, GColorBlack.argb, count);
  } else if (zone == ZONE_RIM || zone == ZONE_CLEAR_RIM) {
    for (int end = x + count; x < end; x++) {
      uint8_t c = row[x];
      if (c == GColorBlack.argb || c == GColorBulgarianRose.argb || c == GColorDarkGray.argb) row[x] = lighter(pixels, x, y);
    }
  }
}

// --- The time among contours

typedef struct {
  uint32_t rows[3][WORDS];
} Three;

// Takes a row and gives the one before it, one pixel wider all round, or narrower.
static void change(Three *t, int y, uint32_t row[WORDS], bool wider) {
  uint32_t *to = t->rows[y % 3], flip = wider ? 0 : ~0u;
  for (int w = 0; w < WORDS; w++) {
    // What lies outside the screen is as the pixel beside it.
    uint32_t v = row[w] ^ flip, before = w ? row[w - 1] ^ flip : v << 31, after = w < WORDS - 1 ? row[w + 1] ^ flip : v >> 31;
    to[w] = v | v << 1 | before >> 31 | v >> 1 | after << 31;
  }
  for (int w = 0; w < WORDS; w++) row[w] = (t->rows[0][w] | t->rows[1][w] | t->rows[2][w]) ^ flip;
}

// Lakes and the sea, without the marks of swamps and the lines that cross them. None is under 5 pixels
// across, and so each has a shore that is not a SPECK.
__attribute__((optimize("O2"))) static void clean_water(const Ink *ink) {
  static const bool WIDER[] = { true, false, false, false, true, true };
  enum { STEPS = ARRAY_LENGTH(WIDER) };
  Three *steps = (Three *)g_scratch;
  _Static_assert(sizeof(Three) * STEPS <= sizeof g_scratch, "room for the rows");
  // What cannot be seen counts as water, for there it may go on.
  for (int i = 0; i < STEPS; i++) memset(&steps[i], WIDER[i] ? 255 : 0, sizeof steps[i]);
  for (int y = 0; y < SCREEN + STEPS; y++) {
    uint32_t row[WORDS];
    int from, to;
    memset(row, 255, sizeof row);
    if (y < SCREEN) {
      ink_span(y, &from, &to);
      const uint8_t *in = ink->pixels + y * SCREEN;
      for (int x = from; x < to; x++) {
        if (!(in[x] & WATER)) row[x >> 5] &= ~(1u << (x & 31));
      }
    }
    for (int i = 0; i < STEPS; i++) change(&steps[i], y, row, WIDER[i]);
    if (y < STEPS) continue;
    ink_span(y - STEPS, &from, &to);
    uint8_t *out = ink->pixels + (y - STEPS) * SCREEN;
    for (int x = from; x < to; x++) out[x] = row[x >> 5] >> (x & 31) & 1 ? out[x] | WATER : out[x] & ~WATER;
  }
}

static bool dry(const uint8_t *row, int x, int y) {
  int from, to;
  if (y < 0 || y >= SCREEN) return false;
  ink_span(y, &from, &to);
  return x >= from && x < to && !(row[x] & WATER);
}

// Contours end at the water, whose edge is a line too.
static void shore(const Ink *ink) {
  for (int y = 0; y < SCREEN; y++) {
    int from, to;
    ink_span(y, &from, &to);
    uint8_t *row = ink->pixels + y * SCREEN;
    for (int x = from; x < to; x++) {
      if (!(row[x] & WATER)) continue;
      row[x] &= ~(LINE | HEAVY);
      if (dry(row, x - 1, y) || dry(row, x + 1, y) || dry(row - SCREEN, x, y - 1) || dry(row + SCREEN, x, y + 1)) row[x] |= LINE;
    }
  }
}

// Marks each pixel of a line as of a LONG piece, of `most` pixels or more, or a SHORT one. `sides` says for each zone
// which lines go together, and 0 for those to leave.
__attribute__((optimize("O2"))) static void measure(const Ink *ink, const uint8_t sides[8], int most) {
  uint8_t *pixels = ink->pixels;
  int32_t found[SPECK];
  for (int y = 0; y < SCREEN; y++) {
    int from, to;
    ink_span(y, &from, &to);
    for (int start = y * SCREEN + from, end = y * SCREEN + to; start < end; start++) {
      uint8_t p = pixels[start];
      int side = sides[p & ZONES], count = 1;
      if (!(p & LINE) || p & (SHORT | LONG) || !side) continue;
      bool is_long = false;
      found[0] = start;
      pixels[start] |= SHORT;
      for (int i = 0; i < count && !is_long; i++) {
        int column = found[i] % SCREEN;
        for (int k = 0; k < 9 && !is_long; k++) {
          int at = found[i] + (k / 3 - 1) * SCREEN + k % 3 - 1;
          if (at < 0 || at >= SCREEN * SCREEN || (unsigned)(column + k % 3 - 1) >= SCREEN) continue;
          uint8_t q = pixels[at];
          if (!(q & LINE) || sides[q & ZONES] != side) continue;
          if (q & LONG) is_long = true;
          if (q & (SHORT | LONG)) continue;
          pixels[at] |= SHORT;
          found[count++] = at;
          if (count == most) is_long = true;
        }
      }
      if (!is_long) continue;
      for (int i = 0; i < count; i++) pixels[found[i]] ^= SHORT | LONG;
    }
  }
}

// Takes away the lines with `mark`, and all marks.
static void drop(const Ink *ink, uint8_t mark) {
  for (int y = 0; y < SCREEN; y++) {
    int from, to;
    ink_span(y, &from, &to);
    uint8_t *row = ink->pixels + y * SCREEN;
    for (int x = from; x < to; x++) row[x] &= row[x] & mark ? ~(LINE | HEAVY | SHORT | LONG) : ~(SHORT | LONG);
  }
}

typedef struct {
  uint8_t *pixels;
  int figure;            // which of them it is at
  int16_t water[5][2];   // in each hole of each: pixels of water, less those of land
} Stamp;

static void next_figure(void *context) { ((Stamp *)context)->figure++; }

static void on_white(void *context, int x, int y, int count, Zone zone, int hole) {
  Stamp *s = context;
  if (!cut(&x, y, &count)) return;
  uint8_t *p = s->pixels + y * SCREEN + x;
  for (; count--; p++) {
    if (zone >= ZONE_CLEAR && zone < ZONE_FIGURE && hole >= 0) s->water[s->figure][hole] += *p & WATER ? 1 : -1;
    // Where two figures are close each keeps its own.
    if (zone > (*p & ZONES)) *p = (*p & ~ZONES) | zone;
  }
}

// Nothing of a line in the holes, which are all water or all land, nor in the colon and round it.
static void clear(void *context, int x, int y, int count, Zone zone, int hole) {
  Stamp *s = context;
  if ((zone < ZONE_CLEAR || zone >= ZONE_FIGURE) && zone != ZONE_DOT) return;
  if (!cut(&x, y, &count)) return;
  uint8_t *p = s->pixels + y * SCREEN + x;
  for (; count--; p++) {
    *p &= ~(LINE | HEAVY);
    if (hole >= 0) *p = s->water[s->figure][hole] > 0 ? *p | WATER : *p & ~WATER;
  }
}

// From the last pixel to the first, for a heavy line is a pixel wider to the right and down.
__attribute__((optimize("O2"))) static void colour(const Ink *ink) {
  for (int y = SCREEN - 1; y >= 0; y--) {
    int from, to;
    ink_span(y, &from, &to);
    uint8_t *row = ink->pixels + y * SCREEN;
    for (int x = to - 1; x >= from; x--) {
      uint8_t p = row[x], zone = p & ZONES;
      bool line = p & LINE;
      // Near a figure all lines are thin, and so the same on both sides of its edge.
      if (zone == ZONE_FAR && !(p & WATER)) line |= (x > from && row[x - 1] & HEAVY) || (y && row[x - SCREEN] & HEAVY);
      bool white = zone >= ZONE_FIGURE ? line : !line;
      row[x] = !white ? GColorBlack.argb : zone < ZONE_FIGURE && p & WATER ? GColorPictonBlue.argb : GColorWhite.argb;
    }
  }
}

static void draw_white(const Ink *ink, const MapView *view, const Large *large, const char *clock) {
  static const uint8_t ALL[8] = { 1, 1, 1, 1, 1, 1, 1, 1 };
  static const uint8_t BY_EDGE[8] = { [ZONE_NEAR] = 1, [ZONE_RIM] = 1, [ZONE_EDGE] = 2 };
  bool shaped = relief_has(view, large_apart(large));
  Theme marks = { 0 };
  memset(marks[CLASS_WATER], WATER, 4);
  if (!shaped) {
    // Until the shape of the ground is here the map's own contours do.
    memset(marks[CLASS_CONTOUR], LINE, 4);
    memset(marks[CLASS_INDEX], LINE | HEAVY, 4);
  }
  memset(ink->pixels, 0, SCREEN * SCREEN);
  map_draw(ink, view, marks);
  clean_water(ink);
  if (shaped) relief_lines(ink, view, LINE, HEAVY);
  shore(ink);
  measure(ink, ALL, SPECK);
  drop(ink, SHORT);

  Stamp stamp = { .pixels = ink->pixels };
  figures(large, clock, on_white, next_figure, &stamp);
  stamp.figure = 0;
  figures(large, clock, clear, next_figure, &stamp);
  // What crosses an edge goes on in white on the other side. What runs along one is left out.
  measure(ink, BY_EDGE, ALONG);
  drop(ink, LONG);
  measure(ink, ALL, SCRAP);
  drop(ink, SHORT);
  colour(ink);
}

void large_draw(const Ink *ink, const MapView *view, const Large *large, const char *clock) {
  if (large->white) {
    draw_white(ink, view, large, clock);
  } else {
    map_draw(ink, view, THEME_DAY);
    figures(large, clock, on_map, NULL, ink->pixels);
  }
}
