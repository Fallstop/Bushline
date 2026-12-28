#include "marks.h"
#include "common/scratch.h"
#include "common/tile.h"
#include "relief.h"

#pragma GCC optimize("O2")

// A row of a cell, a bit for each pixel that is of one class of its palette.
static uint32_t match(const CellLook *look, int r, int index) {
  if (look->fours) {
    uint32_t bits = 0;
    for (int x = 0; x < CELL; x++) bits |= (uint32_t)(cell_class(look, x, r) == index) << x;
    return bits;
  }
  if (look->colours <= 2) return look->ones[r] ^ (index ? 0 : 65535);
  // Pairs that are the same become 11. One bit of each is gathered, and then the third bit has its say.
  uint32_t v = look->twos[r] ^ (~(uint32_t)index & 3) * 0x55555555;
  v = (v & v >> 1) & 0x55555555;
  v = (v | v >> 1) & 0x33333333;
  v = (v | v >> 2) & 0x0f0f0f0f;
  v = (v | v >> 4) & 0x00ff00ff;
  return (v | v >> 8) & (look->shift ? look->ones[r] ^ (index & 4 ? 0 : 65535) : 65535);
}

// The map's water, and its contours if need be. False if there is no water.
static bool take_cells(Marks *rows, const MapView *view, bool shaped) {
  bool water = false;
  int left = view->x - MIDDLE, top = view->y - MIDDLE;
  for (int y = -(top & (CELL - 1)); y < SCREEN; y += CELL) {
    for (int x = -(left & (CELL - 1)); x < SCREEN; x += CELL) {
      CellLook look = map_cell(view->level, (left + x) >> CELL_BITS, (top + y) >> CELL_BITS);
      for (int i = 0; i < look.colours; i++) {
        int c = look.fours ? i : (int)(look.palette >> (4 * i) & 15);
        if (c != CLASS_WATER && (shaped || (c != CLASS_CONTOUR && c != CLASS_INDEX))) continue;
        if (c == CLASS_WATER) water = true;
        for (int r = y < 0 ? -y : 0; r < CELL && y + r < SCREEN; r++) {
          uint32_t v = match(&look, r, i);
          Marks *row = rows + (y + r);
          int w = x < 0 ? 0 : x >> 5;
          if (x < 0) v >>= -x;
          int shift = x < 0 ? 0 : x & 31;
          uint32_t *at = (c == CLASS_WATER ? row->water : row->line) + w;
          *at |= v << shift;
          if (shift > 16) at[1] |= v >> (32 - shift);
          if (c == CLASS_INDEX) {
            row->heavy[w] |= v << shift;
            if (shift > 16) row->heavy[w + 1] |= v >> (32 - shift);
          }
        }
      }
    }
  }
  return water;
}

// Of 32 pixels from `x`, those that can be seen.
static uint32_t visible(int x, int from, int to) {
  if (x >= to || x + 32 <= from) return 0;
  return (x < from ? ~0u << (from - x) : ~0u) & (x + 32 > to ? ~0u >> (x + 32 - to) : ~0u);
}

// Where the disc ends the water may go on.
static void flood_outside(Marks *rows) {
  for (int y = 0; y < SCREEN; y++) {
    int from, to;
    ink_span(y, &from, &to);
    for (int w = 0; w < WORDS; w++) rows[y].water[w] |= ~visible(w * 32, from, to);
  }
}

// Lakes and the sea, without the marks of swamps and the lines that cross them: one pixel wider, three
// narrower and two wider again, so that none is under 5 pixels across. A step gives the row before the one
// it takes, and so the six are six rows behind.
static void clean_water(Marks *rows) {
  Bits (*ring)[3] = (void *)g_scratch;
  memset(ring, 255, 6 * sizeof *ring);
  memset(ring + 1, 0, 3 * sizeof *ring);
  for (int y = 0; y < SCREEN + 6; y++) {
    Bits row;
    if (y < SCREEN) memcpy(row, rows[y].water, sizeof row);
    else memset(row, 255, sizeof row);
    for (int step = 0; step < 6; step++) {
      uint32_t flip = step >= 1 && step <= 3 ? ~0u : 0;
      uint32_t *to = ring[step][y % 3];
      uint32_t prev = 0;
      for (int w = 0; w < WORDS; w++) {
        uint32_t v = row[w] ^ flip;
        uint32_t next = w + 1 < WORDS ? row[w + 1] ^ flip : 0;
        to[w] = v | v << 1 | prev >> 31 | v >> 1 | next << 31;
        prev = v;
      }
      for (int w = 0; w < WORDS; w++) row[w] = (ring[step][0][w] | ring[step][1][w] | ring[step][2][w]) ^ flip;
    }
    if (y >= 6) memcpy(rows[y - 6].water, row, sizeof row);
  }
}

bool marks_ground(Marks *rows, const MapView *view, bool shaped) {
  ink_fill((uint8_t *)rows, SCREEN * SCREEN, (GColor) { .argb = 0 });
  bool water = take_cells(rows, view, shaped);
  if (shaped) relief_lines(rows, view);
  if (!water) {
    for (int y = 0; y < SCREEN; y++) {
      int from, to;
      ink_span(y, &from, &to);
      for (int w = 0; w < WORDS; w++) rows[y].line[w] &= visible(w * 32, from, to);
    }
    return false;
  }
  flood_outside(rows);
  clean_water(rows);
  flood_outside(rows);
  // Contours end at the water, whose edge is a line too.
  for (int y = 0; y < SCREEN; y++) {
    Marks *r = rows + y;
    int from, to;
    ink_span(y, &from, &to);
    for (int w = 0; w < WORDS; w++) {
      uint32_t v = r->water[w], land = ~v;
      uint32_t left = v << 1 | (w ? r->water[w - 1] >> 31 : 1);
      uint32_t right = v >> 1 | (w + 1 < WORDS ? r->water[w + 1] << 31 : 0);
      uint32_t shore = v & ~(left & right & (y ? r[-1].water[w] : ~0u) & (y + 1 < SCREEN ? r[1].water[w] : ~0u));
      shore &= visible(w * 32, from, to);
      r->line[w] = (r->line[w] & land) | shore;
      r->heavy[w] = (r->heavy[w] & land) | shore;
    }
  }
  return true;
}
