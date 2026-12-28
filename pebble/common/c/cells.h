#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "theme.h"

// The picture of the ground, in cells of 16 by 16 pixels. Few cells have more
// than a handful of the 16 classes, so each is kept at as many bits a pixel as
// it needs, which takes half the memory of four bits for all.

#define CELL_BITS 4
#define CELL (1 << CELL_BITS)
#define CELLS 18
#define SIDE (CELLS * CELL)
#define CELL_WORDS (CELL * CELL / 8)  // of its classes at four bits each

// Where a cell is kept, or its class if it has only one. 0 when there is nothing of it.
typedef uint16_t Cell;
#define CELL_ROUGH 0x8000  // enlarged from a coarser level, or of an older map
#define CELL_FULL 0x2010   // there was no room for it

// By where it lies on the ground, wrapped round.
extern Cell g_cells[CELLS][CELLS];

// Takes as many of `blocks` pieces of 2 KB as there are, leaving some memory for others. False if there is none.
bool cells_open(int blocks);
void cells_close(void);
// Gives back what is not in use now. It is taken again when it is wanted, if it is still there.
void cells_spare(void);

// Keeps a cell in place of the one that was there. `classes` has eight pixels a word, the first in the
// lowest bits, and `seen` a bit for each class among them. False if there is no room.
bool cell_put(Cell *cell, const uint32_t classes[CELL_WORDS], uint32_t seen, bool rough);
// Leaves out what a map can do without: shading, and the weight of index contours. Gives the new `seen`.
uint32_t cell_plain(uint32_t classes[CELL_WORDS]);

// How to read one: `fours`, or else twos[y] and ones[y] together say which colour of the palette.
typedef struct {
  const uint32_t *fours;  // two words a row, of four bits a pixel, which are the classes themselves
  const uint32_t *twos;   // a word a row, of two bits a pixel
  const uint16_t *ones;   // half a word a row, of a bit a pixel
  uint32_t palette;       // classes, four bits each
  uint8_t shift;          // of the bit from `ones`
  uint8_t colours;
} CellLook;
CellLook cell_look(Cell cell);

static inline int cell_class(const CellLook *look, int x, int y) {
  if (look->fours) return look->fours[y * 2 + (x >> 3)] >> (x & 7) * 4 & 15;
  return look->palette >> 4 * ((look->twos[y] >> 2 * x & 3) | (look->ones[y] >> x & 1) << look->shift) & 15;
}

// The colours of the cell drawn last, for the next one often has the same. Starts as 0.
typedef struct {
  uint32_t palette;
  int colours;
  uint32_t first[2], other[2];  // by row, of one class or two: four pixels of the first, and what turns them into the second
  uint16_t pairs[2][64];        // of up to eight: two pixels, by the bits that say what they are
} CellPaint;
// Draws rows `first` to `end`, that not included. One paint is for one theme.
void cell_draw(const CellLook *look, CellPaint *paint, const Theme theme, int first, int end, uint8_t *to, int stride);
