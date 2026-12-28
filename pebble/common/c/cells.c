#include "cells.h"
#include "ink.h"
#include "tile.h"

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
static uint8_t s_most, s_count, s_block;  // how many there may be and are, and the one being filled

static bool add_block(void) {
  uint32_t *block = heap_bytes_free() > BLOCK_WORDS * 4 + SPARE ? malloc(BLOCK_WORDS * 4) : NULL;
  if (block) s_blocks[s_count++] = block;
  return block;
}

bool cells_open(int blocks) {
  while (s_count < blocks && add_block()) {}
  s_most = s_count;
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

void cells_spare(void) {
  if (!s_count) return;
  close_gaps();
  while (s_count > s_block + 1) free(s_blocks[--s_count]);
}

static bool room(int words) {
  if (s_used[s_block] + words <= BLOCK_WORDS) return true;
  if (s_block + 1 >= s_count && (s_count >= s_most || !add_block())) return false;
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
  if (kind == TWO_BITS) {
    // Most of them are of this kind.
    uint16_t *eight = (uint16_t *)to;
    for (int i = 0; i < CELL_WORDS; i++) {
      uint32_t v = classes[i];
      eight[i] = place[v & 15] | place[v >> 4 & 15] << 2 | place[v >> 8 & 15] << 4 | place[v >> 12 & 15] << 6
          | place[v >> 16 & 15] << 8 | place[v >> 20 & 15] << 10 | place[v >> 24 & 15] << 12 | place[v >> 28] << 14;
    }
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
    ones[y] = high;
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

// They repeat every two pixels of ground, both ways, so a row has two for each class.
__attribute__((optimize("O2"))) static void mix(CellPaint *p, const CellLook *look, const Theme theme) {
  int count = look->colours;
  p->palette = look->palette;
  p->colours = count;
  if (count > 8) return;
  for (int r = 0; r < 2; r++) {
    uint32_t left[8], right[8];
    for (int k = 0; k < count; k++) {
      const uint8_t *two = theme[look->palette >> 4 * k & 15] + r * 2;
      left[k] = two[0];
      right[k] = two[1] << 8;
    }
    if (count <= 2) {
      p->first[r] = (left[0] | right[0]) * 0x10001;
      p->other[r] = count < 2 ? 0 : p->first[r] ^ (left[1] | right[1]) * 0x10001;
      continue;
    }
    // Two bits of each are side by side, and the third of both comes after them.
    uint16_t *to = p->pairs[r];
    for (int high = 0; high < (count > 4 ? 4 : 1); high++) {
      const uint32_t *l = left + (high & 1) * 4, *right_end = right + (high >> 1) * 4 + 4;
      for (const uint32_t *b = right_end - 4; b < right_end; b++, to += 4) {
        uint32_t v = *b;
        to[0] = l[0] | v;
        to[1] = l[1] | v;
        to[2] = l[2] | v;
        to[3] = l[3] | v;
      }
    }
  }
}

// Four pixels at a time.
__attribute__((optimize("O2"))) void cell_draw(const CellLook *look, CellPaint *paint, const Theme theme, int first, int end, uint8_t *to, int stride) {
  if (paint->palette != look->palette || paint->colours != look->colours) mix(paint, look, theme);
#define ROWS for (int y = first; y < end; y++, to += stride)
#define OUT(i) ((Four *)to)[i]
  if (look->colours == 1) {
    ROWS {
      uint32_t plain = paint->first[y & 1];
      OUT(0) = plain;
      OUT(1) = plain;
      OUT(2) = plain;
      OUT(3) = plain;
    }
  } else if (look->colours == 2) {
    const uint16_t *from = look->ones + first;
    ROWS {
      uint32_t plain = paint->first[y & 1], other = paint->other[y & 1], ones = *from++;
      OUT(0) = plain ^ (g_fours[ones & 15] & other);
      OUT(1) = plain ^ (g_fours[ones >> 4 & 15] & other);
      OUT(2) = plain ^ (g_fours[ones >> 8 & 15] & other);
      OUT(3) = plain ^ (g_fours[ones >> 12] & other);
    }
  } else if (look->colours == 4) {
    const uint32_t *from = look->twos + first;
    ROWS {
      const uint16_t *pairs = paint->pairs[y & 1];
      uint32_t twos = *from++;
      OUT(0) = pairs[twos & 15] | pairs[twos >> 4 & 15] << 16;
      OUT(1) = pairs[twos >> 8 & 15] | pairs[twos >> 12 & 15] << 16;
      OUT(2) = pairs[twos >> 16 & 15] | pairs[twos >> 20 & 15] << 16;
      OUT(3) = pairs[twos >> 24 & 15] | pairs[twos >> 28] << 16;
    }
  } else if (look->colours == 8) {
    ROWS {
      const uint16_t *pairs = paint->pairs[y & 1];
      uint32_t twos = look->twos[y], ones = look->ones[y] << 4;
      for (int i = 0; i < 4; i++, twos >>= 8, ones >>= 4) {
        OUT(i) = pairs[(twos & 15) | (ones & 48)] | pairs[(twos >> 4 & 15) | (ones >> 2 & 48)] << 16;
      }
    }
  } else {
    ROWS {
      for (int x = 0; x < CELL; x++) to[x] = theme[cell_class(look, x, y)][(y & 1) * 2 + (x & 1)];
    }
  }
#undef ROWS
#undef OUT
}
