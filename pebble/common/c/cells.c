#include "cells.h"
#include "tile.h"
#include <pebble.h>

// Cells follow one another in blocks, for one piece as large as them all would
// not always be found. A cell starts with a word that names its owner in
// g_cells. One whose owner is elsewhere is dead, and when the blocks are full
// the live ones are moved up over the dead.
#define BLOCKS 16
#define BLOCK_WORDS 512
#define SPARE 4000  // left for a tile and for the system

// The first word: owner, how it is kept, and up to four classes.
#define OWNER 0x1ff
#define KIND(word) ((word) >> 9 & 3)
enum { ONE_BIT, TWO_BITS, THREE_BITS, FOUR_BITS };
static const uint8_t WORDS[] = { 1 + CELL / 2, 1 + CELL, 2 + CELL + CELL / 2, 1 + 2 * CELL };

#define KEPT 0x4000  // block << 9 | word
#define FLAT 0x2000  // its class

Cell g_cells[CELLS][CELLS];
static uint32_t *s_blocks[BLOCKS];
static uint16_t s_used[BLOCKS];
static uint8_t s_count, s_block;  // how many there are, and the one being filled

bool cells_open(int blocks) {
  while (s_count < blocks && heap_bytes_free() > BLOCK_WORDS * 4 + SPARE) {
    uint32_t *block = malloc(BLOCK_WORDS * 4);
    if (!block) break;
    s_blocks[s_count++] = block;
  }
  memset(g_cells, 0, sizeof g_cells);
  s_used[0] = s_block = 0;
  return s_count;
}

void cells_close(void) {
  while (s_count) free(s_blocks[--s_count]);
}

static void close_gaps(void) {
  int to_block = 0, to = 0;
  for (int b = 0; b <= s_block; b++) {
    int words;
    for (int at = 0, used = s_used[b]; at < used; at += words) {
      const uint32_t *cell = s_blocks[b] + at;
      words = WORDS[KIND(*cell)];
      Cell *owner = (Cell *)g_cells + (*cell & OWNER);
      if ((*owner & ~CELL_ROUGH) != (KEPT | b << 9 | at)) continue;
      if (to + words > BLOCK_WORDS) {
        s_used[to_block++] = to;
        to = 0;
      }
      *owner = (*owner & CELL_ROUGH) | KEPT | to_block << 9 | to;
      memmove(s_blocks[to_block] + to, cell, words * 4);
      to += words;
    }
  }
  s_used[to_block] = to;
  s_block = to_block;
}

static bool room(int words) {
  if (s_used[s_block] + words <= BLOCK_WORDS) return true;
  if (s_block + 1 >= s_count) return false;
  s_used[++s_block] = 0;
  return true;
}

bool cell_put(Cell *cell, const uint32_t classes[CELL_WORDS], uint32_t seen, bool rough) {
  uint32_t palette = 0;
  uint8_t place[16];
  int colours = 0;
  for (int c = 0; c < 16; c++) {
    if (!(seen >> c & 1)) continue;
    if (colours < 8) palette |= (uint32_t)c << 4 * colours;
    place[c] = colours++;
  }
  Cell flag = rough ? CELL_ROUGH : 0;
  *cell = 0;
  if (colours == 1) {
    *cell = flag | FLAT | palette;
    return true;
  }
  int kind = colours <= 2 ? ONE_BIT : colours <= 4 ? TWO_BITS : colours <= 8 ? THREE_BITS : FOUR_BITS;
  if (!room(WORDS[kind])) {
    close_gaps();
    if (!room(WORDS[kind])) return false;
  }
  *cell = flag | KEPT | s_block << 9 | s_used[s_block];
  uint32_t *to = s_blocks[s_block] + s_used[s_block];
  s_used[s_block] += WORDS[kind];
  *to++ = (cell - (Cell *)g_cells) | kind << 9 | palette << 16;
  if (kind == FOUR_BITS) {
    memcpy(to, classes, CELL_WORDS * 4);
    return true;
  }
  if (kind == THREE_BITS) *to++ = palette;
  uint16_t *ones = (uint16_t *)(kind == ONE_BIT ? to : to + CELL);
  for (int y = 0; y < CELL; y++) {
    uint32_t low = 0, high = 0;
    for (int x = CELL - 1; x >= 0; x--) {
      int k = place[classes[y * 2 + (x >> 3)] >> (x & 7) * 4 & 15];
      low = low << 2 | (k & 3);
      high = high << 1 | (kind == ONE_BIT ? k : k >> 2);
    }
    if (kind != ONE_BIT) to[y] = low;
    if (kind != TWO_BITS) ones[y] = high;
  }
  return true;
}

uint32_t cell_plain(uint32_t classes[CELL_WORDS]) {
  static const uint8_t PLAIN[16] = {
    CLASS_PAPER, CLASS_PAPER, CLASS_FOREST, CLASS_FOREST, CLASS_SCRUB, CLASS_SCRUB, CLASS_WATER, CLASS_WATER,
    CLASS_CONTOUR, CLASS_CONTOUR, CLASS_ROAD, CLASS_TRACK, CLASS_INK, CLASS_ROCK, CLASS_ICE, CLASS_PAPER,
  };
  uint32_t seen = 0;
  for (int i = 0; i < CELL_WORDS; i++) {
    uint32_t plain = 0;
    for (int x = 28; x >= 0; x -= 4) {
      int c = PLAIN[classes[i] >> x & 15];
      plain = plain << 4 | c;
      seen |= 1 << c;
    }
    classes[i] = plain;
  }
  return seen;
}

CellLook cell_look(Cell cell) {
  static const uint32_t NONE[CELL];
  // Paper with a dot in the middle, where there is nothing.
  static const uint16_t DOT[CELL] = { [CELL / 2] = 1 << (CELL / 2) };
  CellLook look = { .twos = NONE, .ones = (const uint16_t *)NONE, .palette = cell & 15, .colours = 1 };
  cell &= ~CELL_ROUGH;
  if (!cell || cell == CELL_FULL) {
    look.ones = DOT;
    look.palette = CLASS_PAPER | CLASS_ROCK << 4;
    look.colours = 2;
  } else if (cell & KEPT) {
    const uint32_t *from = s_blocks[cell >> 9 & 15] + (cell & OWNER);
    int kind = KIND(*from);
    look.palette = *from++ >> 16;
    look.colours = 2 << kind;
    if (kind == FOUR_BITS) {
      look.fours = from;
      look.colours = 16;
    } else if (kind == ONE_BIT) {
      look.ones = (const uint16_t *)from;
    } else {
      if (kind == THREE_BITS) {
        look.palette = *from++;
        look.ones = (const uint16_t *)(from + CELL);
        look.shift = 2;
      }
      look.twos = from;
    }
  }
  return look;
}
