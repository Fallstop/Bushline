#pragma once
#include "common/ink.h"
#include "common/map.h"

// The frame buffer while a white face is made: a bit for each pixel of a row, for each thing it can be.
// At the end each row becomes its own colours.

#define WORDS 9
typedef uint32_t Bits[WORDS];
typedef struct {
  Bits water, line, heavy;  // heavy ones are lines too, and on water they are its shore
  Bits near, edge, figure;  // beside the figures, inside them along their edges, and all of them
  Bits other;               // for a while
  uint32_t unused[2];
} Marks;
_Static_assert(sizeof(Marks) == SCREEN, "one row");

// Marks the water, and the lines: the shape of the ground, or until that is here (`shaped`) the map's own
// contours. Then the shores, on their water. False if there is none.
bool marks_ground(Marks *rows, const MapView *view, bool shaped);
